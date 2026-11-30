package br.com.cshub.taxify.service;

import br.com.cshub.taxify.common.DocumentNumbers;
import br.com.cshub.taxify.common.IssuePeriod;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.CaptureCounts;
import br.com.cshub.taxify.domain.fiscaldocument.CapturePeriodCount;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.dto.sieg.XmlDownloadResultDTO;
import br.com.cshub.taxify.enumerated.CaptureSide;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSide;
import br.com.cshub.taxify.integration.fiscalxml.PeriodDocumentType;
import br.com.cshub.taxify.integration.fiscalxml.PeriodDocumentsResult;
import br.com.cshub.taxify.integration.sieg.SiegClient;
import br.com.cshub.taxify.integration.sieg.SiegDocumentCounts;
import br.com.cshub.taxify.integration.sieg.SiegDownloadXmlsRequest;
import br.com.cshub.taxify.repository.FiscalDocumentRepository;
import br.com.cshub.taxify.service.capture.CaptureCountsService;
import br.com.cshub.taxify.validation.CompanyValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * The CT-e and the NFC-e of a company from SIEG in the period mode (stages SIEG_CTE and SIEG_NFCE), with the same design
 * as the NF-e sides: the current month's window, one page of 50 after what SIEG itself already delivered of the type and
 * side ({@code fiscal_document_sources} SIEG + PERIOD), the count of {@code contar-xmls} deciding whether to ask at all,
 * a short end re-read from the first page (B1) and the difference SIEG never closes kept on the month's row of
 * {@code capture_period_counts} (type CTE/NFCE). Stored by the same path as the NSU, the SEFAZ and the uploads
 * ({@link FiscalXmlIntegrationService#ingestCaptured}): one row per company and access key, the origin SIEG/PERIOD added.
 *
 * <p>Calls: none when the count says 0 or nothing beyond what SIEG delivered. The count is, in order, the one the NF-e
 * side of this attempt already got (contar-xmls answers every type at once), one of today on the type's row (the NF-e
 * side or the previous-month check recorded it), and only then one contar-xmls of its own. Every SIEG request (and the
 * wait of a retry after a 429/5xx, {@link SiegClient}) runs outside any transaction; each page is stored in its own.
 *
 * <p>SIEG's TipoXml ("1: NF-e / 2: CT-e / 3: NFS-e / 4: NFC-e / 5: CF-e"). The side is the filter: ISSUED = CNPJemit,
 * RECEIVED = CNPJdest. The CT-e's taker and sender are not filters of baixar-xmls (P-CX-03): they come from the NSU
 * and the SEFAZ distribution of the CT-e. Counts, ids and codes only reach the log.
 */
@Service
public class SiegPeriodDocumentService {

    private static final Logger log = LoggerFactory.getLogger(SiegPeriodDocumentService.class);
    static final int TIPO_XML_CTE = 2;
    static final int TIPO_XML_NFCE = 4;
    private static final int PAGE_SIZE = 50;
    /** Bounds a re-read from the first page (1000 documents); a bigger month is completed by the next turns. */
    static final int MAX_RECONCILE_PAGES = 20;
    /** Bounds one sweep of the recent events, as the NF-e's. */
    private static final int EVENT_SWEEP_MAX_PAGES = 20;

    private final SiegClient siegClient;
    private final FiscalXmlIntegrationService integrationService;
    private final FiscalDocumentRepository documentRepository;
    private final CaptureCountsService countsService;
    private final CompanyValidation companyValidation;
    private final FirmIntegrationService firmIntegrationService;
    private final PlatformTransactionManager transactions;
    /** America/Recife (ClockConfig). */
    private final Clock clock;
    /** company:type:side:yyyy-MM of the re-reads interrupted by a failure, with the day - not retried before tomorrow. */
    private final Map<String, LocalDate> interrupted = new ConcurrentHashMap<>();

    public SiegPeriodDocumentService(SiegClient siegClient, FiscalXmlIntegrationService integrationService,
                                     FiscalDocumentRepository documentRepository, CaptureCountsService countsService,
                                     CompanyValidation companyValidation, FirmIntegrationService firmIntegrationService,
                                     PlatformTransactionManager transactions, Clock clock) {
        this.siegClient = siegClient;
        this.integrationService = integrationService;
        this.documentRepository = documentRepository;
        this.countsService = countsService;
        this.companyValidation = companyValidation;
        this.firmIntegrationService = firmIntegrationService;
        this.transactions = transactions;
        this.clock = clock;
    }

    /** What one call needs, read once in a short read-only transaction. */
    private record Target(Company company, String cnpj, String apiKey, int delivered, Integer countOfToday, int knownGap,
                          boolean checkedToday) {
    }

    /**
     * One side and window [from, to] (at most a month) of {@code type}. {@code knownCount}: SIEG's count of the type for
     * the same filter that this attempt already has (null = unknown).
     */
    public PeriodDocumentsResult sync(UUID companyId, PeriodDocumentType type, FiscalXmlSide side, LocalDate from, LocalDate to,
                                      Integer knownCount) {
        YearMonth month = YearMonth.from(from);
        boolean closedMonth = month.isBefore(YearMonth.from(LocalDate.now(clock)));
        Target target = inTransaction(true, () -> target(companyId, type, side, from, to));
        if (closedMonth && knownCount == null && target.checkedToday()) {
            // a past month is checked at most once a day
            return PeriodDocumentsResult.NOTHING;
        }

        Integer count = knownCount != null ? knownCount : target.countOfToday();
        boolean freshCount = knownCount != null;
        boolean countFailed = false;
        if (count == null) {
            SiegDocumentCounts counts = count(target, type, side, from, to);
            if (counts == null) {
                countFailed = true;
            } else {
                countsService.recordOtherTypeCounts(target.company(), side.captureSide(), month, counts.nfce(), counts.cte(),
                        counts.nfseReported());
                count = type == PeriodDocumentType.CTE ? counts.cteOrZero() : counts.nfceOrZero();
                freshCount = true;
            }
        }

        int delivered = target.delivered();
        if (count != null && (count == 0 || delivered + target.knownGap() >= count)) {
            log.info("SIEG period {} of company {} ({}, {}): SIEG counts {}, {} delivered, {} known missing - no download", type,
                    companyId, side, month, count, delivered, target.knownGap());
            Integer total = count;
            boolean fresh = freshCount;
            inTransaction(false, () -> record(companyId, type, side, from, to, fresh ? total : null, delivered, null));
            return PeriodDocumentsResult.NOTHING;
        }

        List<byte[]> xmls = siegClient.downloadXmls(request(type, side, target.cnpj(), from, to, delivered), target.apiKey());
        XmlDownloadResultDTO page = store(companyId, xmls);
        int persistedNew = page.totalPersistedNew();
        int parseErrors = page.totalParseErrors();
        int deliveredAfter = delivered(companyId, type, side, from, to);
        Integer gap = null;
        if (count != null && xmls.size() < PAGE_SIZE && deliveredAfter + target.knownGap() < count) {
            if (delivered == 0) {
                gap = count - deliveredAfter; // a complete pass from the first page ended short
            } else if (count - deliveredAfter > target.knownGap()) {
                Reconciled reconciled = reconcile(target, type, side, from, to, count, deliveredAfter);
                persistedNew += reconciled.persistedNew();
                parseErrors += reconciled.parseErrors();
                deliveredAfter = reconciled.delivered();
                gap = reconciled.complete() ? Math.max(0, count - deliveredAfter) : null;
            }
        }
        Integer total = freshCount ? count : null;
        int imported = deliveredAfter;
        Integer gapToRecord = gap;
        inTransaction(false, () -> record(companyId, type, side, from, to, total, imported, gapToRecord));
        log.info("SIEG period {} of company {} ({}, {}): SIEG counts {}, {} delivered before - {} new, {} unreadable", type,
                companyId, side, month, count == null ? "?" : String.valueOf(count), delivered, persistedNew, parseErrors);
        return new PeriodDocumentsResult(persistedNew, parseErrors, countFailed, true);
    }

    /**
     * The daily sweep: the side's {@code type} documents issued in [from, to] read again with their events (a
     * cancellation after the import). A side without such a document in the database is not asked (A2) - the local
     * query starts one day earlier, SIEG's days being UTC.
     *
     * @return new events stored
     */
    public int refreshEvents(UUID companyId, PeriodDocumentType type, FiscalXmlSide side, LocalDate from, LocalDate to) {
        Target target = inTransaction(true, () -> {
            Company company = companyValidation.checkExist(companyId);
            boolean issued = side.ownIssue();
            LocalDateTime start = IssuePeriod.start(from.minusDays(1));
            LocalDateTime end = IssuePeriod.endExclusive(to);
            boolean any = type == PeriodDocumentType.CTE ? documentRepository.existsCteIssuedBetween(companyId, issued, start, end)
                    : documentRepository.existsNfceIssuedBetween(companyId, issued, start, end);
            return any ? new Target(company, cnpjOf(company), apiKeyOf(company), 0, null, 0, false) : null;
        });
        if (target == null) {
            return 0;
        }
        int events = 0;
        for (int index = 0; index < EVENT_SWEEP_MAX_PAGES; index++) {
            List<byte[]> xmls = siegClient.downloadXmls(request(type, side, target.cnpj(), from, to, index * PAGE_SIZE),
                    target.apiKey());
            XmlDownloadResultDTO page = store(companyId, xmls);
            events += page.totalEventsRecorded();
            if (page.totalXmlsCounted() < PAGE_SIZE) {
                break;
            }
        }
        return events;
    }

    /** What a re-read from the first page brought; {@code complete}: it reached its end (not interrupted). */
    private record Reconciled(int persistedNew, int parseErrors, int delivered, boolean complete) {
    }

    /**
     * B1: SIEG's last page came with fewer documents delivered than SIEG counts after a page that was not the first one -
     * SIEG's order changed after the earlier pages. The window is read again from the first page, page by page, each one
     * stored in its own transaction. A failure keeps what came and is not retried before tomorrow.
     */
    private Reconciled reconcile(Target target, PeriodDocumentType type, FiscalXmlSide side, LocalDate from, LocalDate to,
                                 int count, int delivered) {
        UUID companyId = target.company().getId();
        String key = companyId + ":" + type + ":" + side + ":" + YearMonth.from(from);
        LocalDate today = LocalDate.now(clock);
        if (today.equals(interrupted.get(key))) {
            return new Reconciled(0, 0, delivered, false);
        }
        int pages = Math.min(MAX_RECONCILE_PAGES, (count + PAGE_SIZE - 1) / PAGE_SIZE);
        int persistedNew = 0;
        int parseErrors = 0;
        int now = delivered;
        for (int index = 0; index < pages && now < count; index++) {
            List<byte[]> xmls;
            try {
                xmls = siegClient.downloadXmls(request(type, side, target.cnpj(), from, to, index * PAGE_SIZE), target.apiKey());
            } catch (RuntimeException e) {
                log.warn("SIEG period {} of company {} ({}): re-read stopped at page {} - kept what came, tried again tomorrow: {}",
                        type, companyId, side, index, e.getClass().getSimpleName());
                interrupted.put(key, today);
                return new Reconciled(persistedNew, parseErrors, delivered(companyId, type, side, from, to), false);
            }
            XmlDownloadResultDTO page = store(companyId, xmls);
            persistedNew += page.totalPersistedNew();
            parseErrors += page.totalParseErrors();
            now = delivered(companyId, type, side, from, to);
            if (xmls.size() < PAGE_SIZE) {
                break;
            }
        }
        interrupted.remove(key);
        log.info("SIEG period {} of company {} ({}): re-read from the first page, {} of {} delivered, {} new", type, companyId,
                side, now, count, persistedNew);
        return new Reconciled(persistedNew, parseErrors, now, true);
    }

    private Target target(UUID companyId, PeriodDocumentType type, FiscalXmlSide side, LocalDate from, LocalDate to) {
        Company company = companyValidation.checkExist(companyId);
        String cnpj = cnpjOf(company);
        String apiKey = apiKeyOf(company);
        CaptureCounts counts = countsService.sieg(company, type.documentType());
        CapturePeriodCount row = counts.row(side.captureSide(), YearMonth.from(from)).orElse(null);
        LocalDate today = LocalDate.now(clock);
        Integer countOfToday = row != null && row.getProviderTotal() != null && row.getProviderCountedAt() != null
                && row.getProviderCountedAt().toLocalDate().equals(today) ? row.getProviderTotal() : null;
        boolean checkedToday = row != null && row.getImportedCountedAt() != null
                && row.getImportedCountedAt().toLocalDate().equals(today);
        return new Target(company, cnpj, apiKey, delivered(companyId, type, side, from, to), countOfToday,
                counts.knownGap(side.captureSide(), YearMonth.from(from)), checkedToday);
    }

    /** SIEG's count for the side's filter (every type at once); null = the count failed - the page is asked anyway. */
    private SiegDocumentCounts count(Target target, PeriodDocumentType type, FiscalXmlSide side, LocalDate from, LocalDate to) {
        try {
            SiegDownloadXmlsRequest request = new SiegDownloadXmlsRequest(xmlType(type), PAGE_SIZE, 0, startOfDayUtc(from),
                    endOfDayUtc(to), side == FiscalXmlSide.ISSUED ? target.cnpj() : null,
                    side == FiscalXmlSide.RECEIVED ? target.cnpj() : null, null);
            return siegClient.countXmls(request, target.apiKey());
        } catch (RuntimeException e) {
            log.warn("Could not count SIEG {} for company {} ({}) - downloading anyway: {}", type, target.company().getId(), side,
                    e.getClass().getSimpleName());
            return null;
        }
    }

    /** One page of the side's {@code type} documents, with their events (cancelamento). */
    private static SiegDownloadXmlsRequest request(PeriodDocumentType type, FiscalXmlSide side, String cnpj, LocalDate from,
                                                   LocalDate to, int skip) {
        return new SiegDownloadXmlsRequest(xmlType(type), PAGE_SIZE, Math.max(0, skip), startOfDayUtc(from), endOfDayUtc(to),
                side == FiscalXmlSide.ISSUED ? cnpj : null, side == FiscalXmlSide.RECEIVED ? cnpj : null, true);
    }

    static int xmlType(PeriodDocumentType type) {
        return type == PeriodDocumentType.CTE ? TIPO_XML_CTE : TIPO_XML_NFCE;
    }

    /** A page of SIEG's answer, in its own transaction (the company read again in it), origin SIEG in the period mode. */
    private XmlDownloadResultDTO store(UUID companyId, List<byte[]> xmls) {
        if (xmls.isEmpty()) {
            return new XmlDownloadResultDTO(0, 0, 0, 0, 0, List.of(), List.of(), 0);
        }
        return inTransaction(false, () -> integrationService.ingestCaptured(companyValidation.checkExist(companyId), xmls,
                DocumentSourceKey.SIEG, RetrievalMode.PERIOD));
    }

    /** What SIEG delivered of the type and side in the window, in the period mode (the skip and the "importado"). */
    private int delivered(UUID companyId, PeriodDocumentType type, FiscalXmlSide side, LocalDate from, LocalDate to) {
        LocalDateTime start = IssuePeriod.siegStart(from);
        LocalDateTime end = IssuePeriod.siegEndExclusive(to);
        return inTransaction(true, () -> (int) (type == PeriodDocumentType.CTE
                ? documentRepository.countCteDeliveredBy(companyId, side.ownIssue(), start, end, DocumentSourceKey.SIEG,
                RetrievalMode.PERIOD)
                : documentRepository.countNfceDeliveredBy(companyId, side.ownIssue(), start, end, DocumentSourceKey.SIEG,
                RetrievalMode.PERIOD)));
    }

    /**
     * The month's row of the type and side: the window asked, SIEG's total when counted now ({@code total}, null =
     * unchanged), what SIEG delivered and the difference a complete pass left ({@code gap}, null = unchanged).
     */
    private Void record(UUID companyId, PeriodDocumentType type, FiscalXmlSide side, LocalDate from, LocalDate to, Integer total,
                        int imported, Integer gap) {
        Company company = companyValidation.checkExist(companyId);
        CaptureCounts counts = countsService.sieg(company, type.documentType());
        LocalDateTime now = LocalDateTime.now(clock);
        YearMonth month = YearMonth.from(from);
        CaptureSide captureSide = side.captureSide();
        if (!month.isBefore(YearMonth.from(now))) {
            counts.closePreviousMonth(from, now);
        }
        CapturePeriodCount row = counts.rowFor(captureSide, month);
        row.askedWindow(from, to);
        if (total != null) {
            row.recordProviderCount(total, now);
        }
        row.recordImported(imported, now);
        if (gap != null) {
            counts.recordKnownGap(captureSide, month, gap, now);
        }
        countsService.save(counts);
        return null;
    }

    private String apiKeyOf(Company company) {
        return firmIntegrationService.getApiKey(company.getAccountingFirm().getId(), IntegrationType.SIEG);
    }

    private static String cnpjOf(Company company) {
        return DocumentNumbers.onlyDigits(company.getDocument().getNumber());
    }

    private <T> T inTransaction(boolean readOnly, Supplier<T> work) {
        if (transactions == null) {
            return work.get();
        }
        TransactionTemplate template = new TransactionTemplate(transactions);
        template.setReadOnly(readOnly);
        return template.execute(status -> work.get());
    }

    private static Instant startOfDayUtc(LocalDate date) {
        return date.atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    private static Instant endOfDayUtc(LocalDate date) {
        return date.atTime(LocalTime.MAX).atZone(ZoneOffset.UTC).toInstant();
    }
}
