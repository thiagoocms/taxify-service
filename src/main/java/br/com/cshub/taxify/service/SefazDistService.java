package br.com.cshub.taxify.service;

import org.springframework.beans.factory.annotation.Autowired;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.xml.SefazDistControl;
import br.com.cshub.taxify.domain.xml.SefazDistControl.Status;
import br.com.cshub.taxify.dto.sieg.XmlDownloadResultDTO;
import br.com.cshub.taxify.integration.sefaz.A1Certificate;
import br.com.cshub.taxify.integration.sefaz.SefazDistClient;
import br.com.cshub.taxify.integration.sefaz.SefazDistResponse;
import br.com.cshub.taxify.integration.sefaz.SefazProperties;
import br.com.cshub.taxify.repository.CaptureLeaseRepository;
import br.com.cshub.taxify.repository.SefazDistControlRepository;
import br.com.cshub.taxify.repository.CaptureRunRepository;
import br.com.cshub.taxify.domain.pendency.CaptureRun;
import br.com.cshub.taxify.enumerated.CaptureFailureCode;
import br.com.cshub.taxify.enumerated.CaptureStage;
import br.com.cshub.taxify.service.capture.CaptureFailureClassifier;
import br.com.cshub.taxify.service.capture.CaptureStageRecorder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Captures one company's documents from the SEFAZ distribution (NFeDistribuicaoDFe), from
 * the last NSU read on. Full notes and events go through the regular persistence
 * ({@link FiscalXmlIntegrationService#importFromSefaz}); summaries (resNFe - entries without
 * "Ciência da Operação") are kept as notes waiting for their XML, and {@link SefazManifestService}
 * sends the ciência and fetches them by key afterwards. The NSU is saved after each batch is
 * stored, so a crash only means re-reading that batch (known notes are skipped).
 *
 * <p>SEFAZ rules followed: once caught up ({@code ultNSU == maxNSU} or cStat 137) or told
 * to stop (656), the company isn't asked again for an hour; documents only stay available
 * for 90 days, hence the hourly schedule.
 *
 * <p>SNA-RN-06: every run holds the company's reservation ({@code lease_owner}/{@code lease_until} of
 * {@code sefaz_dist_control}, {@link CaptureLeaseRepository}) - the scheduler, "Capturar agora" and the capture
 * panel's button - so two instances never ask SEFAZ for the same company at once. The reservation is renewed after
 * each stored batch; once lost, the run stops after the batch already saved.
 */
@Service
public class SefazDistService {

    private static final Logger log = LoggerFactory.getLogger(SefazDistService.class);
    /** SEFAZ asks for one hour; a few minutes more so the next query never lands early. */
    static final long WAIT_MINUTES = 65;
    /** cStat 589: the NSU asked is above the highest NSU in SEFAZ's base. */
    static final String NSU_ABOVE_MAXIMUM = "589";
    private static final String RESTART_NSU = "000000000000000";

    private final SefazDistControlRepository controlRepository;
    private final SefazCertificatePreconditions preconditions;
    private final FiscalXmlIntegrationService integrationService;
    private final SefazDistClient client;
    private final SefazProperties properties;
    private final SefazManifestService manifestService;
    private final CaptureRunRepository captureRunRepository;
    private CaptureStageRecorder stageRecorder = CaptureStageRecorder.noop();
    /** Null only in unit tests built without it: every run goes through, as before SNA-RN-06. */
    private CaptureLeaseRepository leaseRepository;
    private Clock clock = Clock.systemUTC();

    /** What {@link #attempt} came to. */
    public enum Result {
        /** SEFAZ's waiting hour is not over: nothing asked, nothing reserved. */
        WAITING,
        /** Another run (scheduler, button or another instance) holds the company: nothing asked. */
        NOT_RESERVED,
        /** The run happened (it may have failed: see the control's status). */
        RAN
    }

    public record Attempt(Result result, SefazDistControl control) {
    }

    @Autowired(required = false)
    public void setStageRecorder(CaptureStageRecorder stageRecorder) {
        if (stageRecorder != null) {
            this.stageRecorder = stageRecorder;
        }
    }

    @Autowired(required = false)
    public void setLeaseRepository(CaptureLeaseRepository leaseRepository) {
        this.leaseRepository = leaseRepository;
    }

    @Autowired(required = false)
    public void setClock(Clock clock) {
        if (clock != null) {
            this.clock = clock;
        }
    }

    public SefazDistService(SefazDistControlRepository controlRepository, CompanyCertificateService certificateService,
                            FiscalXmlIntegrationService integrationService, SefazDistClient client, SefazProperties properties,
                            SefazManifestService manifestService, CaptureRunRepository captureRunRepository) {
        this.manifestService = manifestService;
        this.captureRunRepository = captureRunRepository;
        this.controlRepository = controlRepository;
        this.preconditions = new SefazCertificatePreconditions(certificateService);
        this.integrationService = integrationService;
        this.client = client;
        this.properties = properties;
    }

    /**
     * @return the control after the run - unchanged when SEFAZ's waiting hour isn't over yet or another run holds the
     * company
     */
    public SefazDistControl capture(Company company) {
        return attempt(company).control();
    }

    /** One run of the company with its own reservation (scheduler, "Capturar agora"): the wait first, then the lease. */
    public Attempt attempt(Company company) {
        SefazDistControl current = findOrNew(company);
        if (waiting(current)) {
            return new Attempt(Result.WAITING, current);
        }
        String owner = tryReserve(company.getId());
        if (owner == null) {
            log.info("sefaz.dist.not.reserved company={}", company.getId());
            return new Attempt(Result.NOT_RESERVED, current);
        }
        return new Attempt(Result.RAN, capture(company, owner));
    }

    /**
     * SNA-RN-04, 06: reserves the company (its row created first when missing). @return the owner to hand to
     * {@link #capture(Company, String)}, or null when another run holds it
     */
    public String tryReserve(UUID companyId) {
        String owner = "nfe-" + UUID.randomUUID();
        if (leaseRepository == null) {
            return owner;
        }
        Instant now = clock.instant();
        leaseRepository.ensure(CaptureLeaseRepository.Table.SEFAZ_NFE, companyId, now);
        return leaseRepository.reserve(CaptureLeaseRepository.Table.SEFAZ_NFE, companyId, owner, now, leaseUntil(now))
                ? owner : null;
    }

    /** Gives the reservation back (idempotent: only while {@code owner} still holds it). */
    public void release(UUID companyId, String owner) {
        if (leaseRepository == null || owner == null) {
            return;
        }
        try {
            leaseRepository.release(CaptureLeaseRepository.Table.SEFAZ_NFE, companyId, owner);
        } catch (RuntimeException e) {
            // lease_until expires it anyway
            log.warn("sefaz.dist.release.failed company={} error={}", companyId, e.getClass().getSimpleName());
        }
    }

    /**
     * The run of a company already reserved by {@code owner} ({@link #tryReserve}); the reservation is given back at the
     * end, whatever happens. SEFAZ's wait is still checked here (it may have started between the reservation and now).
     */
    public SefazDistControl capture(Company company, String owner) {
        try {
            return run(company, owner);
        } finally {
            release(company.getId(), owner);
        }
    }

    private SefazDistControl findOrNew(Company company) {
        return controlRepository.findByCompany_Id(company.getId()).orElseGet(() -> {
            SefazDistControl created = new SefazDistControl();
            created.setCompany(company);
            created.setDeleted(false);
            return created;
        });
    }

    private static boolean waiting(SefazDistControl control) {
        return control.getNextQueryAt() != null && control.getNextQueryAt().isAfter(LocalDateTime.now());
    }

    private Instant leaseUntil(Instant from) {
        return from.plus(Duration.ofMinutes(Math.max(1, properties.getLeaseMinutes())));
    }

    /** After a stored batch: false = the reservation was lost, the run stops here. */
    private boolean renew(UUID companyId, String owner) {
        if (leaseRepository == null) {
            return true;
        }
        return leaseRepository.renew(CaptureLeaseRepository.Table.SEFAZ_NFE, companyId, owner, leaseUntil(clock.instant()));
    }

    private SefazDistControl run(Company company, String owner) {
        SefazDistControl control = findOrNew(company);
        if (waiting(control)) {
            return control;
        }

        Run run = new Run();
        LocalDateTime startedAt = LocalDateTime.now();
        try {
            A1Certificate certificate = runBatches(company, control, run, owner);
            if (certificate != null) {
                SefazManifestService.Outcome outcome = manifestService.manifestAndFetch(company, certificate,
                        CompanyCertificateService.cnpjOf(company), !run.blocked);
                run.ciencias += outcome.cienciasSent();
                run.cienciaErrors += outcome.cienciaErrors();
                run.newNotes += outcome.fetched();
                if (outcome.blocked()) {
                    control.setNextQueryAt(LocalDateTime.now().plusMinutes(WAIT_MINUTES));
                }
                if (outcome.error() != null && run.error == null) {
                    run.error(outcome.error(), outcome.errorCode() == null ? CaptureFailureCode.SEFAZ_CONNECTION
                            : outcome.errorCode(), null);
                }
            }
        } catch (IOException e) {
            log.warn("SEFAZ distribution failed for company {}", company.getId(), e);
            run.error("Falha de conexão com a SEFAZ: " + e.getMessage(), CaptureFailureClassifier.sefazIo(e), null);
        } catch (RuntimeException e) {
            log.warn("SEFAZ distribution failed for company {}", company.getId(), e);
            run.error("Erro inesperado: " + e.getMessage(), CaptureFailureCode.INTERNAL_ERROR, null);
        }

        if (run.leaseLost) {
            // another run holds the company now: its state is the one that counts (the batches read are saved)
            log.info("sefaz.dist.lease.lost company={} newNotes={}", company.getId(), run.newNotes);
            return control;
        }
        control.setLastRunAt(LocalDateTime.now());
        control.setLastNewNotes(run.newNotes);
        control.setLastSummaries(run.summaries);
        control.setLastStatus(run.status());
        control.setLastDetail(truncate(run.detail()));
        log.info("SEFAZ distribution for company {}: {} - {} new notes, {} events, {} summaries, {} ciencias{}", company.getId(),
                control.getLastStatus(), run.newNotes, run.events, run.summaries, run.ciencias,
                run.error == null ? "" : " (" + run.error + ")");
        SefazDistControl saved = controlRepository.save(control);
        recordRun(company, startedAt, control);
        recordStage(company, run);
        return saved;
    }

    /** CP-RN-10/11: the run's safe code in capture_stage_status (own transaction, never fails the capture). */
    private void recordStage(Company company, Run run) {
        if (run.error != null) {
            stageRecorder.failure(company.getId(), CaptureStage.SEFAZ_DIST, run.code, run.providerStatus);
        } else {
            stageRecorder.success(company.getId(), CaptureStage.SEFAZ_DIST, run.warning, null);
        }
    }

    /** History of the runs - the integrations' health on the pendencies screen. Never fails the capture. */
    private void recordRun(Company company, LocalDateTime startedAt, SefazDistControl control) {
        try {
            CaptureRun captureRun = new CaptureRun();
            captureRun.setCompany(company);
            captureRun.setService(CaptureRun.SEFAZ_DIST);
            captureRun.setStartedAt(startedAt);
            captureRun.setFinishedAt(control.getLastRunAt());
            captureRun.setStatus(control.getLastStatus().name());
            captureRun.setNewDocuments(control.getLastNewNotes());
            captureRun.setDetail(control.getLastDetail());
            captureRun.setDeleted(false);
            captureRunRepository.save(captureRun);
        } catch (RuntimeException e) {
            log.warn("Could not record the SEFAZ capture run of company {}", company.getId(), e);
        }
    }

    /** @return the opened certificate when the distribution could be asked (the ciência step uses it too) */
    private A1Certificate runBatches(Company company, SefazDistControl control, Run run, String owner) throws IOException {
        SefazCertificatePreconditions.Outcome ready = preconditions.check(company, LocalDateTime.now());
        if (!ready.ready()) {
            run.error(ready.message(), ready.code(), null);
            return null;
        }
        A1Certificate certificate = ready.certificate();
        String cnpj = ready.cnpj();

        boolean restarted = false;
        for (int batch = 0; batch < properties.getMaxBatchesPerCompany(); batch++) {
            SefazDistResponse response;
            try {
                response = client.fetch(certificate, company.getUf(), cnpj, control.getUltNsu());
            } catch (GeneralSecurityException e) {
                run.error("Certificado recusado na conexão: " + e.getMessage(), CaptureFailureCode.CERT_INVALID, null);
                return null;
            }
            if (NSU_ABOVE_MAXIMUM.equals(response.cStat()) && !restarted) {
                // 589: the saved NSU is above SEFAZ's last one - start over (known keys are skipped) and ask again now
                restarted = true;
                restartNsu(company, control, response, run);
                batch--; // the retry does not use up a batch
                continue;
            }
            if ("656".equals(response.cStat())) {
                run.blocked = true;
                run.warning = CaptureFailureCode.SEFAZ_CONSUMO_INDEVIDO;
                control.setNextQueryAt(LocalDateTime.now().plusMinutes(WAIT_MINUTES));
                String motivo = response.xMotivo() == null ? "" : " " + response.xMotivo();
                // "Deve ser utilizado o ultNSU nas solicitações subsequentes": SEFAZ already delivered up
                // to that NSU for this CNPJ (another system read it) - continue from there after the pause.
                if (isAhead(response.ultNsu(), control.getUltNsu())) {
                    log.info("SEFAZ 656 for company {}: NSU moved from {} to {} as SEFAZ informed", company.getId(),
                            control.getUltNsu(), response.ultNsu());
                    run.note("SEFAZ pediu pausa de 1h (656" + motivo + "). NSU ajustado de " + control.getUltNsu()
                            + " para " + response.ultNsu() + " conforme a SEFAZ - documentos anteriores a ele não vêm"
                            + " por aqui (use o SIEG ou a importação manual).");
                    control.setUltNsu(response.ultNsu());
                    if (response.maxNsu() != null && !response.maxNsu().isBlank()) {
                        control.setMaxNsu(response.maxNsu());
                    }
                } else {
                    run.note("SEFAZ pediu pausa de 1h (656" + motivo + ").");
                }
                return certificate;
            }
            if (!"137".equals(response.cStat()) && !"138".equals(response.cStat())) {
                run.error(response.cStat() + " " + response.xMotivo(), CaptureFailureCode.SEFAZ_REJECTED, response.cStat());
                return null;
            }
            store(company, response, run);
            if (response.ultNsu() != null && !response.ultNsu().isBlank()) {
                control.setUltNsu(response.ultNsu());
            }
            control.setMaxNsu(response.maxNsu());
            controlRepository.save(control);
            if (!renew(company.getId(), owner)) {
                run.leaseLost = true;
                return null;
            }
            if (response.caughtUp()) {
                control.setNextQueryAt(LocalDateTime.now().plusMinutes(WAIT_MINUTES));
                return certificate;
            }
            pause();
        }
        return certificate;
    }

    private void restartNsu(Company company, SefazDistControl control, SefazDistResponse response, Run run) {
        String previous = control.getUltNsu();
        log.info("SEFAZ {} for company {}: NSU restarted from {} to {}", NSU_ABOVE_MAXIMUM, company.getId(), previous,
                RESTART_NSU);
        run.note("SEFAZ informou NSU acima do máximo (" + NSU_ABOVE_MAXIMUM + "): NSU reiniciado de " + previous
                + " para 0.");
        control.setUltNsu(RESTART_NSU);
        if (response.maxNsu() != null && !response.maxNsu().isBlank()) {
            control.setMaxNsu(response.maxNsu());
        }
        controlRepository.save(control);
    }

    private void store(Company company, SefazDistResponse response, Run run) {
        List<byte[]> full = response.documents().stream()
                .filter(document -> document.isFullNote() || document.isFullEvent())
                .map(SefazDistResponse.Document::xml)
                .toList();
        run.summaries += manifestService.recordSummaries(company, response.documents());
        if (!full.isEmpty()) {
            XmlDownloadResultDTO result = integrationService.importFromSefaz(company.getId(), full);
            run.newNotes += result.totalPersistedNew();
            run.events += result.totalEventsRecorded();
        }
    }

    /** Whether NSU {@code candidate} (15 digits) is after {@code current}. */
    static boolean isAhead(String candidate, String current) {
        if (candidate == null || !candidate.strip().matches("\\d{1,15}")) {
            return false;
        }
        long now = current == null || !current.strip().matches("\\d{1,15}") ? 0 : Long.parseLong(current.strip());
        return Long.parseLong(candidate.strip()) > now;
    }

    private void pause() {
        try {
            Thread.sleep(properties.getPauseBetweenBatchesMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String truncate(String value) {
        return value == null || value.length() <= 500 ? value : value.substring(0, 500);
    }

    /** What one run found, for the control row. */
    private static final class Run {
        int newNotes;
        int events;
        int summaries;
        int ciencias;
        int cienciaErrors;
        boolean blocked;
        boolean leaseLost;
        String error;
        String note;
        /** The safe code of the error (CP-RN-11) - the text above stays only in last_detail, as before. */
        CaptureFailureCode code;
        String providerStatus;
        CaptureFailureCode warning;

        void error(String message, CaptureFailureCode failureCode, String status) {
            error = message;
            code = failureCode == null ? CaptureFailureCode.INTERNAL_ERROR : failureCode;
            providerStatus = status;
        }

        void note(String message) {
            note = message;
        }

        Status status() {
            if (error != null) {
                return Status.ERRO;
            }
            return newNotes + events + summaries + ciencias > 0 ? Status.OK : Status.SEM_MOVIMENTO;
        }

        String detail() {
            StringBuilder detail = new StringBuilder();
            if (error != null) {
                detail.append(error);
            } else if (note != null) {
                detail.append(note);
            }
            if (summaries > 0) {
                append(detail, summaries + " entrada(s) nova(s) só com resumo.");
            }
            if (ciencias > 0) {
                append(detail, "Ciência da Operação enviada para " + ciencias + " nota(s) - o XML completo vem na próxima consulta.");
            }
            if (cienciaErrors > 0) {
                append(detail, cienciaErrors + " ciência(s) recusada(s) pela SEFAZ.");
            }
            return detail.isEmpty() ? null : detail.toString();
        }

        private static void append(StringBuilder detail, String text) {
            if (!detail.isEmpty()) {
                detail.append(' ');
            }
            detail.append(text);
        }
    }
}
