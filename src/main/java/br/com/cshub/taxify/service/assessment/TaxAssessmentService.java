package br.com.cshub.taxify.service.assessment;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.domain.assessment.FiscalPeriodClosing;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.dto.assessment.IbsCbsSummaryDTO;
import br.com.cshub.taxify.dto.assessment.PeriodClosingDTO;
import br.com.cshub.taxify.dto.assessment.TaxAssessmentDTO;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.FiscalPeriodClosingRepository;
import br.com.cshub.taxify.service.CompanyTaxRegimeService;
import br.com.cshub.taxify.validation.CompanyValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Apuração do período: loads the notes' item values of the period and the 12 months before
 * ({@link AssessmentFigureSource}: the monthly summary, or the notes themselves, for one company or the whole firm at
 * once), classifies them by CFOP and hands them to {@link TaxAssessmentCalculator}. A closed month is answered from the
 * snapshot taken when it was closed (FiscalPeriodClosingService).
 */
@Service
public class TaxAssessmentService {

    private static final Logger log = LoggerFactory.getLogger(TaxAssessmentService.class);

    private final CompanyValidation companyValidation;
    private final CompanyRepository companyRepository;
    private final AssessmentFigureSource figureSource;
    private final FiscalPeriodClosingRepository closingRepository;
    private final TenantAccessService tenantAccessService;
    private final MessageService messageService;
    private final CompanyTaxRegimeService taxRegimeService;
    private final ObjectMapper objectMapper;
    private final TaxAssessmentCache cache;
    private final TransactionTemplate readOnlyTransaction;

    public TaxAssessmentService(CompanyValidation companyValidation, CompanyRepository companyRepository,
                                AssessmentFigureSource figureSource, FiscalPeriodClosingRepository closingRepository,
                                TenantAccessService tenantAccessService, MessageService messageService,
                                CompanyTaxRegimeService taxRegimeService, ObjectMapper objectMapper, TaxAssessmentCache cache,
                                PlatformTransactionManager transactionManager) {
        this.cache = cache;
        this.readOnlyTransaction = new TransactionTemplate(transactionManager);
        this.readOnlyTransaction.setReadOnly(true);
        this.companyValidation = companyValidation;
        this.companyRepository = companyRepository;
        this.figureSource = figureSource;
        this.closingRepository = closingRepository;
        this.tenantAccessService = tenantAccessService;
        this.messageService = messageService;
        this.taxRegimeService = taxRegimeService;
        this.objectMapper = objectMapper;
    }

    /** One company, with its 13-month history. */
    public TaxAssessmentDTO assess(UUID companyId, String month) {
        Company company = readOnly(() -> companyValidation.checkExist(companyId));
        return assessAll(List.of(company), parseMonth(month), true).getFirst();
    }

    /** Every active company of the current user's firm (only their portfolio for non-admins), without history. */
    public List<TaxAssessmentDTO> assessFirm(String month) {
        UUID firmId = tenantAccessService.getCurrentAccountingFirmId()
                .orElseThrow(() -> new BadRequestException("error.assessment.firm.required", messageService.getMessage("error.assessment.firm.required")));
        YearMonth period = parseMonth(month);
        List<Company> companies = readOnly(() -> tenantAccessService.filterAccessible(
                companyRepository.findByAccountingFirm_IdAndDeletedIsFalseOrderByNameAsc(firmId).stream()
                        .filter(company -> !Boolean.FALSE.equals(company.getActive()))
                        .toList(),
                Company::getId));
        return companies.isEmpty() ? List.of() : assessAll(companies, period, false);
    }

    /**
     * Some companies of the caller's already-checked list (the month closing board: the page it shows), without history, from
     * the cache when it has them. The caller is responsible for the access to the companies.
     */
    public List<TaxAssessmentDTO> assessCompanies(List<Company> companies, YearMonth month) {
        return companies.isEmpty() ? List.of() : assessAll(companies, month, false);
    }

    /**
     * The same assessment rules run under another regime, for the 12 months ending at {@code month}
     * (the regimes simulation of the reports). Closings are ignored - it's a what-if.
     *
     * @return regime -> the 12 monthly assessments, oldest first
     */
    public Map<br.com.cshub.taxify.enumerated.TaxRegime, List<TaxAssessmentDTO>> simulate(Company company, YearMonth month,
                                                                                          List<br.com.cshub.taxify.enumerated.TaxRegime> regimes) {
        AssessmentFigures figures = figureSource.load(new AssessmentFigures.Request(List.of(company.getId()),
                month.minusMonths(23), month, withoutOpeningDate(List.of(company)), true));
        Map<YearMonth, TaxAssessmentCalculator.MonthRevenue> revenue = figures.revenue().getOrDefault(company.getId(), Map.of());
        YearMonth activityStart = company.getOpeningDate() != null ? YearMonth.from(company.getOpeningDate())
                : figures.firstSales().get(company.getId());
        CompanyTaxRegimeService.RegimeAt current = readOnly(() -> taxRegimeService.regimesAt(List.of(company), month)).get(company.getId());
        Map<br.com.cshub.taxify.enumerated.TaxRegime, List<TaxAssessmentDTO>> result = new java.util.LinkedHashMap<>();
        for (br.com.cshub.taxify.enumerated.TaxRegime regime : regimes) {
            CompanyTaxRegimeService.RegimeAt simulated = new CompanyTaxRegimeService.RegimeAt(regime,
                    current == null ? null : current.activity(), current == null ? null : current.serviceAnnex(), regime.name());
            List<TaxAssessmentDTO> months = new java.util.ArrayList<>();
            for (YearMonth m = month.minusMonths(11); !m.isAfter(month); m = m.plusMonths(1)) {
                months.add(TaxAssessmentCalculator.assess(new TaxAssessmentCalculator.Input(company, m, simulated, revenue, 1,
                        activityStart, false)));
            }
            result.put(regime, months);
        }
        return result;
    }

    /** The month recalculated from the notes, ignoring any closing - what a closing freezes. */
    TaxAssessmentDTO calculate(Company company, YearMonth month) {
        return calculateAll(List.of(company), month, true).getFirst();
    }

    String toJson(TaxAssessmentDTO assessment) {
        return objectMapper.writeValueAsString(assessment);
    }

    /** "2026-10"; blank = the previous month (the one usually being closed). */
    YearMonth parseMonth(String month) {
        if (month == null || month.isBlank()) {
            return YearMonth.now().minusMonths(1);
        }
        try {
            return YearMonth.parse(month.strip());
        } catch (DateTimeParseException e) {
            throw new BadRequestException("error.assessment.month.invalid", messageService.getMessage("error.assessment.month.invalid"));
        }
    }

    // ------------------------------------------------------------------ internals

    private List<TaxAssessmentDTO> assessAll(List<Company> companies, YearMonth month, boolean withHistory) {
        List<UUID> ids = companies.stream().map(Company::getId).toList();
        Map<UUID, FiscalPeriodClosing> closings = new HashMap<>();
        for (FiscalPeriodClosing closing : readOnly(() -> closingRepository.findByCompany_IdInAndPeriodAndDeletedIsFalse(ids, month.atDay(1)))) {
            closings.put(closing.getCompany().getId(), closing);
        }
        Map<UUID, Long> pending = figureSource.pendingReviews(ids, month);

        // closed months come from their snapshot; only the others are recalculated
        Map<UUID, TaxAssessmentDTO> frozen = new HashMap<>();
        for (FiscalPeriodClosing closing : closings.values()) {
            if (closing.isClosed() && closing.getSnapshot() != null) {
                TaxAssessmentDTO snapshot = fromJson(closing.getSnapshot());
                if (snapshot != null) {
                    frozen.put(closing.getCompany().getId(), snapshot);
                }
            }
        }
        List<Company> toCalculate = companies.stream().filter(company -> !frozen.containsKey(company.getId())).toList();
        Map<UUID, TaxAssessmentDTO> calculated = withHistory ? new HashMap<>() : cached(toCalculate, month);
        List<Company> missing = toCalculate.stream().filter(company -> !calculated.containsKey(company.getId())).toList();
        if (!missing.isEmpty()) {
            // versions read before the queries: a note arriving meanwhile keeps the result out of the cache
            Map<UUID, Long> versions = new HashMap<>();
            missing.forEach(company -> versions.put(company.getId(), cache.version(company.getId())));
            for (TaxAssessmentDTO dto : calculateAll(missing, month, withHistory)) {
                UUID id = UUID.fromString(dto.companyId());
                calculated.put(id, dto);
                if (!withHistory) {
                    cache.put(id, month, dto, versions.get(id));
                }
            }
        }

        return companies.stream().map(company -> {
            UUID id = company.getId();
            TaxAssessmentDTO base = frozen.containsKey(id) ? frozen.get(id) : calculated.get(id);
            return base.withClosing(toClosingDto(closings.get(id), pending.getOrDefault(id, 0L)), withHistory);
        }).toList();
    }

    /** The firm-wide rows (no history) already calculated for the month - see {@link TaxAssessmentCache}. */
    private Map<UUID, TaxAssessmentDTO> cached(List<Company> companies, YearMonth month) {
        Map<UUID, TaxAssessmentDTO> found = new HashMap<>();
        for (Company company : companies) {
            cache.get(company.getId(), month).ifPresent(dto -> found.put(company.getId(), dto));
        }
        return found;
    }

    private List<TaxAssessmentDTO> calculateAll(List<Company> companies, YearMonth month, boolean withHistory) {
        List<UUID> ids = companies.stream().map(Company::getId).toList();
        AssessmentFigures figures = figureSource.load(new AssessmentFigures.Request(ids, month.minusMonths(12), month,
                withoutOpeningDate(companies), false));
        return readOnly(() -> {
            Map<UUID, CompanyTaxRegimeService.RegimeAt> regimes = taxRegimeService.regimesAt(companies, month);
            return companies.stream()
                    .map(company -> TaxAssessmentCalculator.assess(new TaxAssessmentCalculator.Input(
                            company, month,
                            regimes.get(company.getId()),
                            figures.revenue().getOrDefault(company.getId(), Map.of()),
                            figures.outboundInvoices().getOrDefault(company.getId(), 0L),
                            company.getOpeningDate() != null ? YearMonth.from(company.getOpeningDate()) : figures.firstSales().get(company.getId()),
                            withHistory, figures.nfceMonths().getOrDefault(company.getId(), Set.of())))
                            .withIbsCbs(toIbsCbs(figures.ibsCbs().get(company.getId()))))
                    .toList();
        });
    }

    /**
     * A read in a transaction of its own (or the caller's). The figures are loaded <b>between</b> these reads, never
     * inside one: on a request (open-in-view, no transaction around the service) each step uses the request's session
     * one after the other - one connection per request even when the summary is refreshed first.
     */
    private <T> T readOnly(Supplier<T> read) {
        return readOnlyTransaction.execute(status -> read.get());
    }

    /**
     * The companies without an opening date: only for them the month of the first sale note starts the activity of the
     * RBT12 (the opening date wins when there is one, so the others never need the scan of their whole history).
     */
    private static List<UUID> withoutOpeningDate(Collection<Company> companies) {
        return companies.stream().filter(company -> company.getOpeningDate() == null).map(Company::getId).toList();
    }

    /** The informative IBS/CBS block of a company that has notes with the group in the month ({@code null} = none). */
    private static IbsCbsSummaryDTO toIbsCbs(AssessmentFigures.IbsCbsSums sums) {
        if (sums == null || (sums.outbound() == null && sums.inbound() == null)) {
            return null;
        }
        BigDecimal debitIbs = amount(sums.outbound(), AssessmentFigures.DirectionSums::ibs);
        BigDecimal debitCbs = amount(sums.outbound(), AssessmentFigures.DirectionSums::cbs);
        BigDecimal creditIbs = amount(sums.inbound(), AssessmentFigures.DirectionSums::ibs);
        BigDecimal creditCbs = amount(sums.inbound(), AssessmentFigures.DirectionSums::cbs);
        return new IbsCbsSummaryDTO(debitIbs, debitCbs, creditIbs, creditCbs,
                debitIbs.subtract(creditIbs), debitCbs.subtract(creditCbs),
                count(sums.outbound()), count(sums.inbound()), IBS_CBS_NOTE);
    }

    private static final String IBS_CBS_NOTE = "Informativo: valores destacados nas notas. Em 2026 (ano de teste) o IBS/CBS"
            + " é apenas informado, sem recolhimento; a CBS passa a ser devida em 2027.";

    private static BigDecimal amount(AssessmentFigures.DirectionSums sums, Function<AssessmentFigures.DirectionSums, BigDecimal> value) {
        if (sums == null || value.apply(sums) == null) {
            return BigDecimal.ZERO.setScale(2);
        }
        return value.apply(sums).setScale(2, RoundingMode.HALF_UP);
    }

    private static long count(AssessmentFigures.DirectionSums sums) {
        return sums == null ? 0 : sums.documents();
    }

    static PeriodClosingDTO toClosingDto(FiscalPeriodClosing closing, long pendingReviews) {
        if (closing == null) {
            return PeriodClosingDTO.open(pendingReviews);
        }
        return new PeriodClosingDTO(closing.getStatus().name(), closing.getClosedAt(), closing.getClosedBy(),
                closing.isGuideIssued(), closing.getGuideAmount(), closing.getGuideDueDate(), closing.getNotes(), pendingReviews);
    }

    private TaxAssessmentDTO fromJson(String json) {
        try {
            return objectMapper.readValue(json, TaxAssessmentDTO.class);
        } catch (JacksonException e) {
            // an unreadable snapshot (older format) falls back to recalculating
            log.warn("Unreadable closing snapshot - recalculating the month", e);
            return null;
        }
    }
}
