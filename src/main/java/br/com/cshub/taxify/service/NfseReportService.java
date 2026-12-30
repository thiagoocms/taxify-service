package br.com.cshub.taxify.service;

import br.com.cshub.taxify.common.IssuePeriod;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.RequestIds;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.TooManyRequestsException;
import br.com.cshub.taxify.exception.UnprocessableEntityException;
import br.com.cshub.taxify.repository.NfseReportRow;
import br.com.cshub.taxify.repository.NfseRepository;
import br.com.cshub.taxify.service.report.NfseReport;
import br.com.cshub.taxify.service.report.NfseReportPdf;
import br.com.cshub.taxify.service.report.NfseReportProperties;
import br.com.cshub.taxify.validation.CompanyValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;

/**
 * The NFS-e report of one company and period in PDF (spec 2026-12-30, NR-RN-01 to 15): validates the period, counts before
 * reading, reads the notes in one projection query and hands them to the pure {@link NfseReport}/{@link NfseReportPdf}.
 * Read only (works for a read-only firm); at most {@code max-concurrent} reports at once per instance, no waiting.
 */
@Service
public class NfseReportService {

    private static final Logger log = LoggerFactory.getLogger(NfseReportService.class);
    static final long MAX_DAYS = 366;

    private final NfseRepository repository;
    private final CompanyValidation companyValidation;
    private final MessageService messageService;
    private final NfseReportProperties properties;
    private final Clock clock;
    private final Semaphore slots;
    private final TransactionTemplate readOnly;

    public NfseReportService(NfseRepository repository, CompanyValidation companyValidation, MessageService messageService,
                             NfseReportProperties properties, Clock clock,
                             PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.companyValidation = companyValidation;
        this.messageService = messageService;
        this.properties = properties;
        this.clock = clock;
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
        this.slots = new Semaphore(Math.max(0, properties.getMaxConcurrent()));
    }

    /** NR-RN-15: the file name has the period only - no CNPJ. */
    public record GeneratedReport(String fileName, byte[] content) {
    }

    /** Slots in use right now - for the tests and the runbook. */
    public int slotsInUse() {
        return Math.max(0, properties.getMaxConcurrent()) - slots.availablePermits();
    }

    /** For tests that hold generations "in progress": takes a slot the way a running report would. */
    boolean tryHoldSlot() {
        return slots.tryAcquire();
    }

    void releaseSlot() {
        slots.release();
    }

    public GeneratedReport generate(String companyId, LocalDate from, LocalDate to) {
        long started = System.currentTimeMillis();
        UUID id = RequestIds.parse(companyId, messageService);
        checkPeriod(from, to);
        if (!slots.tryAcquire()) {
            log.info("nfse.report refused company={} reason=BUSY count=0", id);
            throw new TooManyRequestsException("error.nfse.report.busy", messageService.getMessage("error.nfse.report.busy"));
        }
        try {
            return build(id, from, to, started);
        } finally {
            slots.release();
        }
    }

    /** What the transaction reads: the company's identity for the header and the notes of the period. */
    private record Loaded(String companyName, String companyDocument, List<NfseReportRow> rows) {
    }

    private GeneratedReport build(UUID companyId, LocalDate from, LocalDate to, long started) {
        Loaded loaded = readOnly.execute(status -> load(companyId, from, to));
        NfseReport report = NfseReport.of(from, to, loaded.rows());
        byte[] pdf = NfseReportPdf.render(report, loaded.companyName(), loaded.companyDocument(), LocalDateTime.now(clock));
        log.info("nfse.report generated company={} days={} notes={} ms={} bytes={}", companyId,
                ChronoUnit.DAYS.between(from, to) + 1, loaded.rows().size(), System.currentTimeMillis() - started, pdf.length);
        return new GeneratedReport(report.fileName(), pdf);
    }

    /** Access (404 for another firm or outside the portfolio), then the count and the one projection query (NR-RN-13). */
    private Loaded load(UUID companyId, LocalDate from, LocalDate to) {
        Company company = companyValidation.checkExist(companyId);
        LocalDateTime start = IssuePeriod.start(from);
        LocalDateTime end = IssuePeriod.endExclusive(to);
        long count = repository.countForReport(company.getId(), start, end);
        if (count > properties.getMaxNotes()) {
            log.info("nfse.report refused company={} reason=TOO_LARGE count={}", company.getId(), count);
            Map<String, Object> extras = new LinkedHashMap<>();
            extras.put("count", count);
            extras.put("max", properties.getMaxNotes());
            throw new UnprocessableEntityException("error.nfse.report.too.large", messageService.getMessage(
                    "error.nfse.report.too.large", String.valueOf(count), String.valueOf(properties.getMaxNotes())), extras);
        }
        return new Loaded(company.getName(), company.getDocument() == null ? null : company.getDocument().getNumber(),
                repository.findForReport(company.getId(), start, end));
    }

    /** NR-RN-02: both dates, the end not before the start, at most 366 days (both days counted). */
    private void checkPeriod(LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            throw new BadRequestException("error.nfse.report.period.required", messageService.getMessage("error.nfse.report.period.required"));
        }
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) + 1 > MAX_DAYS) {
            throw new BadRequestException("error.nfse.report.period.invalid", messageService.getMessage("error.nfse.report.period.invalid"));
        }
    }
}
