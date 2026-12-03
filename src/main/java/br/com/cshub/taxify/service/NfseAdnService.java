package br.com.cshub.taxify.service;

import org.springframework.beans.factory.annotation.Autowired;
import br.com.cshub.taxify.domain.certificate.CompanyCertificate;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.pendency.CaptureRun;
import br.com.cshub.taxify.domain.xml.NfseAdnControl;
import br.com.cshub.taxify.enumerated.CaptureFailureCode;
import br.com.cshub.taxify.enumerated.CaptureStage;
import br.com.cshub.taxify.service.capture.CaptureFailureClassifier;
import br.com.cshub.taxify.service.capture.CaptureStageRecorder;
import br.com.cshub.taxify.domain.xml.NfseAdnControl.Status;
import br.com.cshub.taxify.integration.nfse.AdnClient;
import br.com.cshub.taxify.integration.nfse.AdnProperties;
import br.com.cshub.taxify.integration.nfse.AdnResponse;
import br.com.cshub.taxify.integration.sefaz.A1Certificate;
import br.com.cshub.taxify.repository.CaptureRunRepository;
import br.com.cshub.taxify.repository.CaptureLeaseRepository;
import br.com.cshub.taxify.repository.NfseAdnControlRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Captures one company's NFS-e from the Ambiente Nacional (ADN), from the last NSU read on: provided
 * and taken notes go to {@link ServiceInvoiceService#store} (source ADN - one row per note whatever
 * the source), cancellation events mark the note canceled. The NSU is saved after each batch.
 *
 * <p>SNA-RN-06: every run holds the company's reservation ({@code lease_owner}/{@code lease_until} of
 * {@code nfse_adn_control}, {@link CaptureLeaseRepository}) - the scheduler, "Capturar" of the company screen and the
 * capture panel's button - renewed after each stored batch; once lost, the run stops after the batch already saved.
 */
@Service
public class NfseAdnService {

    private static final Logger log = LoggerFactory.getLogger(NfseAdnService.class);
    public static final String SOURCE = "ADN";
    /** A full batch has 50 documents - fewer means the company is caught up. */
    static final int FULL_BATCH = 50;
    /** e101101 cancelamento, e105102 cancelamento por substituição. */
    private static final Set<String> CANCELLATIONS = Set.of("101101", "105102");
    private static final Pattern KEY_IN_EVENT = Pattern.compile("<(?:\\w+:)?chNFSe>\\s*(\\d{50})\\s*<");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final NfseAdnControlRepository controlRepository;
    private final CompanyCertificateService certificateService;
    private final ServiceInvoiceService serviceInvoiceService;
    private final AdnClient client;
    private final AdnProperties properties;
    private final CaptureRunRepository captureRunRepository;
    private CaptureStageRecorder stageRecorder = CaptureStageRecorder.noop();
    /** Null only in unit tests built without it: every run goes through, as before SNA-RN-06. */
    private CaptureLeaseRepository leaseRepository;
    private Clock clock = Clock.systemUTC();

    /** What {@link #attempt} came to. */
    public enum Result {
        /** The ADN's wait (429 or caught up, {@code next_query_at}) is not over: nothing asked, nothing reserved. */
        WAITING,
        /** Another run (scheduler, button or another instance) holds the company: nothing asked. */
        NOT_RESERVED,
        /** The run happened (it may have failed: see the control's status). */
        RAN
    }

    public record Attempt(Result result, NfseAdnControl control) {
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

    public NfseAdnService(NfseAdnControlRepository controlRepository, CompanyCertificateService certificateService,
                          ServiceInvoiceService serviceInvoiceService, AdnClient client, AdnProperties properties,
                          CaptureRunRepository captureRunRepository) {
        this.controlRepository = controlRepository;
        this.certificateService = certificateService;
        this.serviceInvoiceService = serviceInvoiceService;
        this.client = client;
        this.properties = properties;
        this.captureRunRepository = captureRunRepository;
    }

    /** The company's capture as the screen shows it (null fields = never ran). */
    public br.com.cshub.taxify.dto.company.NfseAdnStatusDTO status(Company company, boolean inPlan) {
        NfseAdnControl control = controlRepository.findByCompany_Id(company.getId()).orElse(null);
        if (control == null) {
            return new br.com.cshub.taxify.dto.company.NfseAdnStatusDTO(inPlan, null, null, null, null, null, null);
        }
        return new br.com.cshub.taxify.dto.company.NfseAdnStatusDTO(inPlan, control.getLastRunAt(),
                control.getLastStatus() == null ? null : control.getLastStatus().name(), control.getLastDetail(),
                control.getLastNewNotes(), control.getNextQueryAt(), control.getUltNsu());
    }

    /** @return the control after the run - unchanged while the waiting time isn't over or another run holds the company */
    public NfseAdnControl capture(Company company) {
        return attempt(company).control();
    }

    /** One run of the company with its own reservation (scheduler, "Capturar"): the wait first, then the lease. */
    public Attempt attempt(Company company) {
        NfseAdnControl current = findOrNew(company);
        if (waiting(current)) {
            return new Attempt(Result.WAITING, current);
        }
        String owner = tryReserve(company.getId());
        if (owner == null) {
            log.info("nfse.adn.not.reserved company={}", company.getId());
            return new Attempt(Result.NOT_RESERVED, current);
        }
        return new Attempt(Result.RAN, capture(company, owner));
    }

    /**
     * SNA-RN-04, 06: reserves the company (its row created first when missing). @return the owner to hand to
     * {@link #capture(Company, String)}, or null when another run holds it
     */
    public String tryReserve(UUID companyId) {
        String owner = "adn-" + UUID.randomUUID();
        if (leaseRepository == null) {
            return owner;
        }
        Instant now = clock.instant();
        leaseRepository.ensure(CaptureLeaseRepository.Table.ADN, companyId, now);
        return leaseRepository.reserve(CaptureLeaseRepository.Table.ADN, companyId, owner, now, leaseUntil(now)) ? owner : null;
    }

    /** Gives the reservation back (idempotent: only while {@code owner} still holds it). */
    public void release(UUID companyId, String owner) {
        if (leaseRepository == null || owner == null) {
            return;
        }
        try {
            leaseRepository.release(CaptureLeaseRepository.Table.ADN, companyId, owner);
        } catch (RuntimeException e) {
            // lease_until expires it anyway
            log.warn("nfse.adn.release.failed company={} error={}", companyId, e.getClass().getSimpleName());
        }
    }

    /**
     * The run of a company already reserved by {@code owner} ({@link #tryReserve}); the reservation is given back at the
     * end, whatever happens. The ADN's wait is still checked here (it may have started after the reservation).
     */
    public NfseAdnControl capture(Company company, String owner) {
        try {
            return run(company, owner);
        } finally {
            release(company.getId(), owner);
        }
    }

    private NfseAdnControl findOrNew(Company company) {
        return controlRepository.findByCompany_Id(company.getId()).orElseGet(() -> {
            NfseAdnControl created = new NfseAdnControl();
            created.setCompany(company);
            created.setDeleted(false);
            return created;
        });
    }

    private static boolean waiting(NfseAdnControl control) {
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
        return leaseRepository.renew(CaptureLeaseRepository.Table.ADN, companyId, owner, leaseUntil(clock.instant()));
    }

    private NfseAdnControl run(Company company, String owner) {
        NfseAdnControl control = findOrNew(company);
        LocalDateTime startedAt = LocalDateTime.now();
        if (waiting(control)) {
            return control;
        }
        Run run = new Run();
        try {
            runBatches(company, control, run, owner);
        } catch (IOException e) {
            log.warn("ADN capture failed for company {}", company.getId(), e);
            run.fail("Falha de conexão com o Ambiente Nacional: " + e.getMessage(), CaptureFailureClassifier.adnIo(e), null);
        } catch (RuntimeException e) {
            log.warn("ADN capture failed for company {}", company.getId(), e);
            run.fail("Erro inesperado: " + e.getMessage(), CaptureFailureCode.INTERNAL_ERROR, null);
        }
        if (run.leaseLost) {
            // another run holds the company now: its state is the one that counts (the batches read are saved)
            log.info("nfse.adn.lease.lost company={} newNotes={}", company.getId(), run.newNotes);
            return control;
        }
        control.setLastRunAt(LocalDateTime.now());
        control.setLastNewNotes(run.newNotes);
        control.setLastStatus(run.status());
        control.setLastDetail(truncate(run.detail()));
        NfseAdnControl saved = controlRepository.save(control);
        recordRun(company, startedAt, control);
        // CP-RN-10/11: the safe code in capture_stage_status (own transaction, never fails the capture)
        if (run.error != null) {
            stageRecorder.failure(company.getId(), CaptureStage.NFSE_ADN, run.code, run.providerStatus);
        } else {
            stageRecorder.success(company.getId(), CaptureStage.NFSE_ADN);
        }
        log.info("ADN capture for company {}: {} - {} new notes, {} canceled", company.getId(), control.getLastStatus(),
                run.newNotes, run.canceled);
        return saved;
    }

    private void runBatches(Company company, NfseAdnControl control, Run run, String owner) throws IOException {
        String cnpj = CompanyCertificateService.cnpjOf(company);
        if (cnpj == null) {
            run.fail("A empresa não tem CNPJ.", CaptureFailureCode.COMPANY_WITHOUT_CNPJ, null);
            return;
        }
        Optional<CompanyCertificate> stored = certificateService.resolve(company);
        if (stored.isEmpty()) {
            run.fail("Sem certificado A1.", CaptureFailureCode.CERT_MISSING, null);
            return;
        }
        if (stored.get().getValidUntil().isBefore(LocalDateTime.now())) {
            run.fail("Certificado vencido em " + stored.get().getValidUntil().format(DATE) + ".", CaptureFailureCode.CERT_EXPIRED, null);
            return;
        }
        A1Certificate certificate;
        try {
            certificate = certificateService.open(stored.get());
        } catch (IOException | GeneralSecurityException | IllegalStateException e) {
            run.fail("Não foi possível abrir o certificado: " + e.getMessage(), CaptureFailureClassifier.certificate(e), null);
            return;
        }

        for (int batch = 0; batch < properties.getMaxBatchesPerCompany(); batch++) {
            AdnResponse response;
            try {
                response = client.fetch(certificate, cnpj, control.getUltNsu());
            } catch (GeneralSecurityException e) {
                run.fail("Certificado recusado na conexão: " + e.getMessage(), CaptureFailureCode.CERT_INVALID, null);
                return;
            }
            if (response.throttled()) {
                control.setNextQueryAt(LocalDateTime.now().plusMinutes(properties.getWaitMinutesWhenCaughtUp()));
                run.note = "O Ambiente Nacional pediu para esperar (HTTP 429) - nova consulta em "
                        + properties.getWaitMinutesWhenCaughtUp() + " minutos.";
                return;
            }
            if (response.failed()) {
                run.fail(response.errors().isEmpty() ? "HTTP " + response.httpStatus() : String.join("; ", response.errors()),
                        CaptureFailureCode.ADN_REJECTED, response.httpStatus() > 0 ? String.valueOf(response.httpStatus()) : null);
                return;
            }
            if (response.nothingNew()) {
                control.setNextQueryAt(LocalDateTime.now().plusMinutes(properties.getWaitMinutesWhenCaughtUp()));
                return;
            }
            store(company, response, run);
            long previous = control.getUltNsu();
            control.setUltNsu(Math.max(previous, response.lastNsu(previous)));
            controlRepository.save(control);
            if (!renew(company.getId(), owner)) {
                run.leaseLost = true;
                return;
            }
            if (response.documents().size() < FULL_BATCH || control.getUltNsu() == previous) {
                control.setNextQueryAt(LocalDateTime.now().plusMinutes(properties.getWaitMinutesWhenCaughtUp()));
                return;
            }
            pause();
        }
    }

    private void store(Company company, AdnResponse response, Run run) {
        for (AdnResponse.Document document : response.documents()) {
            if (document.isEvent()) {
                if (isCancellation(document)) {
                    String key = document.accessKey() != null && document.accessKey().matches("\\d{50}")
                            ? document.accessKey() : keyIn(document.xml());
                    if (key != null && serviceInvoiceService.markCanceled(company, key)) {
                        run.canceled++;
                    }
                }
                continue;
            }
            if (serviceInvoiceService.store(company, document.xml(), SOURCE) == ServiceInvoiceService.Stored.NEW) {
                run.newNotes++;
            }
        }
    }

    static boolean isCancellation(AdnResponse.Document document) {
        String type = document.eventType() == null ? "" : document.eventType();
        if (CANCELLATIONS.stream().anyMatch(type::contains)) {
            return true;
        }
        String xml = new String(document.xml(), StandardCharsets.UTF_8);
        return xml.contains("e101101") || xml.contains("e105102");
    }

    static String keyIn(byte[] xml) {
        Matcher matcher = KEY_IN_EVENT.matcher(new String(xml, StandardCharsets.UTF_8));
        return matcher.find() ? matcher.group(1) : null;
    }

    private void recordRun(Company company, LocalDateTime startedAt, NfseAdnControl control) {
        try {
            CaptureRun captureRun = new CaptureRun();
            captureRun.setCompany(company);
            captureRun.setService(CaptureRun.NFSE_ADN);
            captureRun.setStartedAt(startedAt);
            captureRun.setFinishedAt(control.getLastRunAt());
            captureRun.setStatus(control.getLastStatus().name());
            captureRun.setNewDocuments(control.getLastNewNotes());
            captureRun.setDetail(control.getLastDetail());
            captureRun.setDeleted(false);
            captureRunRepository.save(captureRun);
        } catch (RuntimeException e) {
            log.warn("Could not record the ADN capture run of company {}", company.getId(), e);
        }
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

    private static final class Run {
        int newNotes;
        int canceled;
        boolean leaseLost;
        String error;
        String note;
        /** The safe code of the error (CP-RN-11) - the text above stays only in last_detail, as before. */
        CaptureFailureCode code;
        String providerStatus;

        void fail(String message, CaptureFailureCode failureCode, String status) {
            error = message;
            code = failureCode == null ? CaptureFailureCode.INTERNAL_ERROR : failureCode;
            providerStatus = status;
        }

        Status status() {
            if (error != null) {
                return Status.ERRO;
            }
            return newNotes + canceled > 0 ? Status.OK : Status.SEM_MOVIMENTO;
        }

        String detail() {
            if (error != null) {
                return error;
            }
            StringBuilder detail = new StringBuilder();
            if (note != null) {
                detail.append(note);
            }
            if (canceled > 0) {
                detail.append(detail.isEmpty() ? "" : " ").append(canceled).append(" NFS-e cancelada(s).");
            }
            return detail.isEmpty() ? null : detail.toString();
        }
    }
}
