package br.com.cshub.taxify.service;

import br.com.cshub.taxify.common.DocumentNumbers;
import br.com.cshub.taxify.config.SefazCteProperties;
import br.com.cshub.taxify.domain.capture.cte.CteDistClassifier;
import br.com.cshub.taxify.domain.capture.cte.CteNsu;
import br.com.cshub.taxify.domain.capture.cte.CteRunCounters;
import br.com.cshub.taxify.domain.capture.cte.SefazCteDistControl;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.domain.pendency.CaptureRun;
import br.com.cshub.taxify.dto.sieg.XmlDownloadResultDTO;
import br.com.cshub.taxify.enumerated.CaptureFailureCode;
import br.com.cshub.taxify.enumerated.CaptureStage;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlEnvelope;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlEnvelopeReader;
import br.com.cshub.taxify.integration.sefaz.A1Certificate;
import br.com.cshub.taxify.integration.sefaz.SefazCteDistClient;
import br.com.cshub.taxify.integration.sefaz.SefazCteDistResponse;
import br.com.cshub.taxify.integration.sefaz.SefazProperties;
import br.com.cshub.taxify.repository.CaptureRunRepository;
import br.com.cshub.taxify.repository.SefazCteDistControlRepository;
import br.com.cshub.taxify.service.capture.CaptureFailureClassifier;
import br.com.cshub.taxify.service.capture.CaptureStageRecorder;
import org.hibernate.exception.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Captures one company's CT-e from the SEFAZ distribution (CTeDistribuicaoDFe, spec 2026-11-29-cte-pela-sefaz): from its
 * own NSU ({@code sefaz_cte_dist_control}, CTD-RN-04), with the A1 of its CNPJ root, while this run holds the company's
 * reservation (CTD-RN-17). The call to SEFAZ is outside any transaction; each batch is then stored in one short
 * transaction with the NSU advance, conditional on the NSU read and on the reservation (CTD-RN-11). Only full CT-e of
 * model 57 in which the company takes part and the events of model 57 are stored, by the common persistence with the
 * origin {@code SEFAZ_DFE}/{@code CURSOR} (CTD-RN-10, 12); everything else is counted and dropped in memory.
 *
 * <p>Logs carry only the company id, counters, cStat and duration (CTD-RN-24); {@code capture_runs.detail} stays null.
 * Nothing here feeds a fiscal routine (CTD-RN-22).
 */
@Service
public class SefazCteDistService {

    private static final Logger log = LoggerFactory.getLogger(SefazCteDistService.class);

    /** What a call of {@link #capture} came to. */
    public enum Result {
        /** {@code TAXIFY_SEFAZ_CTE_ENABLED=false}: nothing asked (CTD-RN-02). */
        DISABLED,
        /** Another run holds the company, or SEFAZ's wait is still on: nothing asked (CTD-RN-07, 17). */
        NOT_RESERVED,
        /** "Capturar agora" for a company outside CTD-RN-01 (UF not covered, no certificate of the root): skipped. */
        NOT_ELIGIBLE,
        /** The database failed before the run (certificate, row or reservation): INTERNAL_ERROR, nothing asked. */
        FAILED,
        /** The run happened (it may have failed: see the status). */
        RAN
    }

    public record Outcome(Result result, SefazCteDistControl.Status status, CteRunCounters counters, CaptureFailureCode failure) {

        static Outcome skipped(Result result) {
            return new Outcome(result, null, CteRunCounters.NONE, null);
        }
    }

    /** CTD-RN-11: the advance touched no row - another instance moved the NSU, or the reservation was lost. */
    static final class LeaseLost extends RuntimeException {
        LeaseLost() {
            super("lease lost", null, false, false);
        }
    }

    private final SefazCteDistControlRepository controlRepository;
    private final SefazCertificatePreconditions preconditions;
    private final SefazCteDistClient client;
    private final SefazCteProperties properties;
    private final SefazProperties sefazProperties;
    private final CompanyCertificateService certificateService;
    private final FiscalXmlIntegrationService ingestion;
    private final CaptureRunRepository captureRunRepository;
    private final TransactionTemplate transactions;
    private final FiscalXmlEnvelopeReader envelopeReader = new FiscalXmlEnvelopeReader();
    private final Clock clock;
    private CaptureStageRecorder stageRecorder = CaptureStageRecorder.noop();

    public SefazCteDistService(SefazCteDistControlRepository controlRepository, CompanyCertificateService certificateService,
                               SefazCteDistClient client, SefazCteProperties properties, SefazProperties sefazProperties,
                               FiscalXmlIntegrationService ingestion, CaptureRunRepository captureRunRepository,
                               PlatformTransactionManager transactionManager, Clock clock) {
        this.controlRepository = controlRepository;
        this.certificateService = certificateService;
        this.sefazProperties = sefazProperties;
        this.preconditions = new SefazCertificatePreconditions(certificateService);
        this.client = client;
        this.properties = properties;
        this.ingestion = ingestion;
        this.captureRunRepository = captureRunRepository;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    @Autowired(required = false)
    public void setStageRecorder(CaptureStageRecorder stageRecorder) {
        if (stageRecorder != null) {
            this.stageRecorder = stageRecorder;
        }
    }

    /**
     * CTD-RN-18: the CT-e step of "Capturar agora", after the NF-e: the same reservation and wait, up to
     * {@code TAXIFY_SEFAZ_CTE_MANUAL_MAX_BATCHES} batches; skipped when the channel is off or the company is outside
     * CTD-RN-01 (the plan is checked by the caller, as for the NF-e; a blocked firm cannot write).
     */
    public Outcome captureNow(Company company) {
        if (!properties.isEnabled()) {
            return Outcome.skipped(Result.DISABLED);
        }
        try {
            if (!sefazProperties.coversUf(company.getUf()) || certificateService.resolve(company).isEmpty()) {
                return Outcome.skipped(Result.NOT_ELIGIBLE);
            }
        } catch (RuntimeException e) {
            return failedBeforeRun(company.getId(), e);
        }
        return capture(company, properties.getManualMaxBatches());
    }

    /** The NF-e of the button is already stored: a database failure here is the CT-e stage's, never a 500. */
    private Outcome failedBeforeRun(UUID companyId, RuntimeException e) {
        log.warn("sefaz.cte.not.started company={} error={}", companyId, e.getClass().getSimpleName());
        stageRecorder.failure(companyId, CaptureStage.SEFAZ_CTE_DIST, CaptureFailureCode.INTERNAL_ERROR, null);
        return new Outcome(Result.FAILED, SefazCteDistControl.Status.ERRO, CteRunCounters.NONE, CaptureFailureCode.INTERNAL_ERROR);
    }

    /**
     * One run of the company: reserves it (or returns without asking anything), reads up to {@code maxBatches} batches
     * and gives the reservation back with the result. Never throws for a SEFAZ or storage failure.
     */
    public Outcome capture(Company company, int maxBatches) {
        if (!properties.isEnabled()) {
            return Outcome.skipped(Result.DISABLED);
        }
        UUID companyId = company.getId();
        String owner;
        try {
            owner = tryReserve(companyId);
        } catch (RuntimeException e) {
            return failedBeforeRun(companyId, e);
        }
        if (owner == null) {
            return Outcome.skipped(Result.NOT_RESERVED);
        }
        return capture(company, maxBatches, owner);
    }

    /**
     * SNA-RN-04: reserves the company for a run started elsewhere (the capture panel's button), its row created first
     * when missing. @return the owner to hand to {@link #capture(Company, int, String)}, or null when another run holds
     * the company or SEFAZ's wait is on (CTD-RN-07, 17)
     */
    public String tryReserve(UUID companyId) {
        Instant now = clock.instant();
        String owner = "cte-" + UUID.randomUUID();
        controlRepository.ensure(companyId, now);
        return controlRepository.reserve(companyId, owner, now, leaseUntil(now)) == 1 ? owner : null;
    }

    /** Gives a reservation back that no run used (the run itself gives it back in {@code finish}). Idempotent. */
    public void release(UUID companyId, String owner) {
        if (owner == null) {
            return;
        }
        try {
            controlRepository.release(companyId, owner);
        } catch (RuntimeException e) {
            // lease_until expires it anyway
            log.warn("sefaz.cte.release.failed company={} error={}", companyId, e.getClass().getSimpleName());
        }
    }

    /**
     * The run of a company already reserved by {@code owner} ({@link #tryReserve}): up to {@code maxBatches} batches,
     * the reservation given back at the end (with the result, or on its own when the channel was switched off).
     */
    public Outcome capture(Company company, int maxBatches, String owner) {
        UUID companyId = company.getId();
        if (!properties.isEnabled()) {
            release(companyId, owner);
            return Outcome.skipped(Result.DISABLED);
        }
        LocalDateTime startedAt = jvmNow();
        long started = System.nanoTime();
        Run run = new Run();
        try {
            runBatches(company, owner, Math.max(1, maxBatches), run);
        } catch (RuntimeException e) {
            log.warn("sefaz.cte.failed company={} error={}", companyId, e.getClass().getSimpleName());
            run.fail(CaptureFailureCode.INTERNAL_ERROR, null);
        }
        SefazCteDistControl.Status status = run.status();
        Instant end = clock.instant();
        try {
            // CTD-RN-16: a run that did not get up to date is due again now - behind the companies not served yet
            controlRepository.finish(companyId, owner, status, run.counters, run.nextQueryAt == null ? end : run.nextQueryAt, end);
        } catch (RuntimeException e) {
            log.warn("sefaz.cte.finish.failed company={} error={}", companyId, e.getClass().getSimpleName());
        }
        recordRun(company, startedAt, status, run.counters);
        recordStage(companyId, run);
        CteRunCounters c = run.counters;
        log.info("sefaz.cte.company.done company={} status={} new={} known={} events={} unsupported={} notParticipant={}"
                        + " parseErrors={} nsuJumped={} lostLease={} cStat={} failure={} ms={}", companyId, status,
                c.newDocuments(), c.knownDocuments(), c.events(), c.unsupported(), c.notParticipant(), c.parseErrors(),
                c.nsuJumped(), c.lostLease(), run.lastCStat, run.failure, (System.nanoTime() - started) / 1_000_000);
        return new Outcome(Result.RAN, status, c, run.failure);
    }

    private void runBatches(Company company, String owner, int maxBatches, Run run) {
        SefazCertificatePreconditions.Outcome ready = preconditions.check(company, jvmNow());
        if (!ready.ready()) {
            // CTD-RN-09: the same codes as the NF-e, without calling SEFAZ
            run.fail(ready.code(), null);
            return;
        }
        CteNsu nsu = controlRepository.find(company.getId()).map(SefazCteDistControl::ultNsu).orElse(CteNsu.ZERO);
        for (int batch = 0; batch < maxBatches; batch++) {
            if (batch > 0) {
                pause();
            }
            SefazCteDistResponse response;
            try {
                response = client.fetch(ready.certificate(), company.getUf(), ready.cnpj(), nsu);
            } catch (GeneralSecurityException e) {
                run.fail(CaptureFailureCode.CERT_INVALID, null);
                return;
            } catch (IOException e) {
                run.fail(CaptureFailureClassifier.sefazIo(e), null);
                return;
            }
            run.lastCStat = response.cStat();
            if (SefazCteDistResponse.CONSUMO_INDEVIDO.equals(response.cStat())) {
                consumoIndevido(company, owner, nsu, response, run);
                return;
            }
            if (!SefazCteDistResponse.NOTHING_FOUND.equals(response.cStat()) && !SefazCteDistResponse.FOUND.equals(response.cStat())) {
                run.fail(CaptureFailureCode.SEFAZ_REJECTED, CaptureFailureClassifier.providerStatus(response.cStat()));
                return;
            }
            CteNsu next = nsu.advancedTo(response.ultNsu());
            if (!store(company, owner, nsu, next, response, run)) {
                return;
            }
            boolean moved = next.isAfter(nsu);
            nsu = next;
            if (response.caughtUp() || !moved) {
                // NT 2015.002 2.5/2.11: never ask the same NSU again in the loop - a 138 without a later ultNSU waits too
                run.nextQueryAt = waitUntil();
                return;
            }
        }
    }

    /**
     * CTD-RN-08: stop at once and wait; when SEFAZ says it already delivered up to a later NSU, the NSU goes there
     * (never back). The warning is the code only - no {@code xMotivo}.
     */
    private void consumoIndevido(Company company, String owner, CteNsu nsu, SefazCteDistResponse response, Run run) {
        run.warning = CaptureFailureCode.SEFAZ_CONSUMO_INDEVIDO;
        run.nextQueryAt = waitUntil();
        CteNsu next = nsu.advancedTo(response.ultNsu());
        if (!next.isAfter(nsu)) {
            return;
        }
        try {
            transactions.executeWithoutResult(status -> advance(company.getId(), owner, nsu, next, response.maxNsu()));
            run.counters = run.counters.withNsuJumped();
        } catch (LeaseLost e) {
            run.counters = run.counters.withLostLease();
            log.info("sefaz.cte.batch.reverted company={} reason=LEASE_LOST", company.getId());
        }
    }

    /**
     * CTD-RN-10, 11: the batch's documents classified in memory, the kept ones stored and the NSU advanced in one
     * transaction. @return false when the batch was rolled back (the run of the company ends, without an error)
     */
    private boolean store(Company company, String owner, CteNsu read, CteNsu next, SefazCteDistResponse response, Run run) {
        Batch batch = classify(company, response.documents());
        try {
            CteRunCounters stored = transactions.execute(status -> {
                CteRunCounters counters = CteRunCounters.NONE;
                if (!batch.kept().isEmpty()) {
                    XmlDownloadResultDTO result = ingestion.ingestCaptured(company, batch.kept(), DocumentSourceKey.SEFAZ_DFE,
                            RetrievalMode.CURSOR);
                    counters = new CteRunCounters(result.totalPersistedNew(), result.totalDuplicatedSkipped(),
                            result.totalEventsRecorded(), 0, 0, result.totalParseErrors(), false, 0);
                }
                advance(company.getId(), owner, read, next, response.maxNsu());
                return counters;
            });
            run.counters = run.counters.plus(batch.discarded()).plus(stored);
            return true;
        } catch (LeaseLost e) {
            run.counters = run.counters.withLostLease();
            log.info("sefaz.cte.batch.reverted company={} reason=LEASE_LOST", company.getId());
            return false;
        } catch (RuntimeException e) {
            if (!alreadyKnown(e)) {
                throw e;
            }
            // CTD-RN-12: the same key stored meanwhile by another source - rolled back, the next run finds it as known
            log.info("sefaz.cte.batch.reverted company={} reason=ALREADY_KNOWN", company.getId());
            return false;
        }
    }

    /** The unique key of the company's document, translated by Spring or straight from Hibernate's flush. */
    static boolean alreadyKnown(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            if (cause instanceof DataIntegrityViolationException || cause instanceof ConstraintViolationException) {
                return true;
            }
        }
        return false;
    }

    private void advance(UUID companyId, String owner, CteNsu read, CteNsu next, CteNsu maxNsu) {
        Instant now = clock.instant();
        if (controlRepository.advance(companyId, owner, read, next, maxNsu, now, leaseUntil(now)) != 1) {
            throw new LeaseLost();
        }
    }

    private record Batch(List<byte[]> kept, CteRunCounters discarded) {
    }

    private Batch classify(Company company, List<SefazCteDistResponse.Document> documents) {
        String own = company.getDocument() == null ? null : DocumentNumbers.onlyDigits(company.getDocument().getNumber());
        List<byte[]> kept = new ArrayList<>();
        int unsupported = 0;
        int notParticipant = 0;
        int parseErrors = 0;
        for (SefazCteDistResponse.Document document : documents) {
            CteDistClassifier.Decision decision;
            if (document.xml() == null) {
                decision = CteDistClassifier.Decision.PARSE_ERROR;
            } else {
                FiscalXmlEnvelope envelope = envelopeReader.read(document.xml());
                decision = CteDistClassifier.classify(envelope.kind(), envelope.failure(), envelope.rootElement(),
                        envelope.accessKey(), envelope.participants(), own);
            }
            switch (decision) {
                case STORE_CTE, STORE_EVENT -> kept.add(document.xml());
                case UNSUPPORTED -> unsupported++;
                case NOT_PARTICIPANT -> notParticipant++;
                case PARSE_ERROR -> parseErrors++;
            }
        }
        return new Batch(kept, new CteRunCounters(0, 0, 0, unsupported, notParticipant, parseErrors, false, 0));
    }

    /** CTD-RN-20 (a): the run's history, {@code detail} null. Never fails the capture. */
    private void recordRun(Company company, LocalDateTime startedAt, SefazCteDistControl.Status status, CteRunCounters counters) {
        try {
            CaptureRun captureRun = new CaptureRun();
            captureRun.setCompany(company);
            captureRun.setService(CaptureRun.SEFAZ_CTE_DIST);
            captureRun.setStartedAt(startedAt);
            captureRun.setFinishedAt(jvmNow());
            captureRun.setStatus(status.name());
            captureRun.setNewDocuments(counters.newDocuments());
            captureRun.setDetail(null);
            captureRun.setDeleted(false);
            captureRunRepository.save(captureRun);
        } catch (RuntimeException e) {
            log.warn("sefaz.cte.run.record.failed company={} error={}", company.getId(), e.getClass().getSimpleName());
        }
    }

    /** CTD-RN-20 (b): the code of the run in {@code capture_stage_status} (own transaction, never fails the capture). */
    private void recordStage(UUID companyId, Run run) {
        if (run.failure != null) {
            stageRecorder.failure(companyId, CaptureStage.SEFAZ_CTE_DIST, run.failure, run.providerStatus);
        } else {
            stageRecorder.success(companyId, CaptureStage.SEFAZ_CTE_DIST, run.warning, null);
        }
    }

    private Instant leaseUntil(Instant from) {
        return from.plus(Duration.ofMinutes(properties.getLeaseMinutes()));
    }

    private Instant waitUntil() {
        return clock.instant().plus(Duration.ofMinutes(properties.effectiveWaitMinutes()));
    }

    /** "Now" in the JVM's zone: {@code company_certificates.valid_until} and {@code capture_runs} are stored in it. */
    private LocalDateTime jvmNow() {
        return LocalDateTime.now(clock.withZone(ZoneId.systemDefault()));
    }

    private void pause() {
        if (properties.getPauseMillis() <= 0) {
            return;
        }
        try {
            Thread.sleep(properties.getPauseMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** What one run found. */
    private static final class Run {
        CteRunCounters counters = CteRunCounters.NONE;
        CaptureFailureCode failure;
        String providerStatus;
        CaptureFailureCode warning;
        Instant nextQueryAt;
        String lastCStat;

        void fail(CaptureFailureCode code, String status) {
            failure = code == null ? CaptureFailureCode.INTERNAL_ERROR : code;
            providerStatus = status;
        }

        SefazCteDistControl.Status status() {
            if (failure != null) {
                return SefazCteDistControl.Status.ERRO;
            }
            return counters.moved() ? SefazCteDistControl.Status.OK : SefazCteDistControl.Status.SEM_MOVIMENTO;
        }
    }
}
