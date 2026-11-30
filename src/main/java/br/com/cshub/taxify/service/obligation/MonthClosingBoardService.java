package br.com.cshub.taxify.service.obligation;

import br.com.cshub.taxify.common.CurrentFirmService;
import br.com.cshub.taxify.common.DocumentNumbers;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.dto.assessment.TaxAssessmentDTO;
import br.com.cshub.taxify.dto.obligation.MonthClosingDTOs;
import br.com.cshub.taxify.enumerated.ObligationStatus;
import br.com.cshub.taxify.enumerated.TaxRegime;
import br.com.cshub.taxify.mapper.MonthClosingMapper;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.service.CompanyTaxRegimeService;
import br.com.cshub.taxify.service.assessment.TaxAssessmentService;
import br.com.cshub.taxify.validation.MonthClosingValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The month closing board (FM-RN-06/07, section 4.4): the companies of the user's portfolio with the obligations of the
 * competence, the deadline and the situation of each, and the counters of the whole filtered list. The obligations are
 * calculated at the reading ({@link ObligationLineService}); the order is "overdue first, then the nearest open deadline,
 * then the name", which needs every company calculated, so paging happens after it - and only the page's companies go to
 * the assessment (estimated taxes, alerts). A fixed number of queries whatever the number of companies.
 */
@Service
public class MonthClosingBoardService {

    private static final Logger log = LoggerFactory.getLogger(MonthClosingBoardService.class);

    static final int DEFAULT_SIZE = 20;
    static final int MAX_SIZE = 100;
    private static final Set<ObligationStatus> OPEN = Set.of(ObligationStatus.OVERDUE, ObligationStatus.DUE_SOON,
            ObligationStatus.PENDING, ObligationStatus.NO_DEADLINE);

    /** The filters of the request; an empty set does not filter. */
    public record Filter(Set<ObligationStatus> statuses, Set<String> obligationCodes, Set<TaxRegime> regimes, String search) {
    }

    private final MonthClosingAccess access;
    private final MonthClosingValidation validation;
    private final CurrentFirmService currentFirmService;
    private final TenantAccessService tenantAccessService;
    private final CompanyRepository companyRepository;
    private final CompanyTaxRegimeService regimeService;
    private final ObligationLineService lineService;
    private final TaxAssessmentService assessmentService;
    private final MonthClosingMapper mapper;

    public MonthClosingBoardService(MonthClosingAccess access, MonthClosingValidation validation,
                                    CurrentFirmService currentFirmService, TenantAccessService tenantAccessService,
                                    CompanyRepository companyRepository, CompanyTaxRegimeService regimeService,
                                    ObligationLineService lineService, TaxAssessmentService assessmentService,
                                    MonthClosingMapper mapper) {
        this.access = access;
        this.validation = validation;
        this.currentFirmService = currentFirmService;
        this.tenantAccessService = tenantAccessService;
        this.companyRepository = companyRepository;
        this.regimeService = regimeService;
        this.lineService = lineService;
        this.assessmentService = assessmentService;
        this.mapper = mapper;
    }

    public MonthClosingDTOs.Board board(String competenceText, Filter filter, Integer page, Integer size) {
        access.requireEnabled();
        long started = System.nanoTime();
        YearMonth competence = validation.competenceOrPrevious(competenceText);
        UUID firmId = currentFirmService.requireId();
        List<Company> companies = portfolio(firmId, filter.search());
        Map<UUID, CompanyTaxRegimeService.RegimeAt> regimes = regimeService.regimesAt(companies, competence);
        List<Company> byRegime = companies.stream().filter(company -> regimeMatches(regimes.get(company.getId()), filter.regimes())).toList();

        ObligationLineService.Result result = lineService.linesOf(byRegime, competence);
        List<Entry> entries = byRegime.stream().map(company -> entry(company, result, filter)).filter(entry -> keep(entry, filter)).toList();
        List<Entry> sorted = entries.stream().sorted(ORDER).toList();

        int pageSize = size == null || size < 1 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
        int pageNumber = page == null || page < 0 ? 0 : page;
        int from = (int) Math.min((long) pageNumber * pageSize, sorted.size());
        List<Entry> pageEntries = sorted.subList(from, Math.min(from + pageSize, sorted.size()));
        Map<UUID, TaxAssessmentDTO> assessments = assessmentService
                .assessCompanies(pageEntries.stream().map(Entry::company).toList(), competence).stream()
                .collect(Collectors.toMap(dto -> UUID.fromString(dto.companyId()), dto -> dto, (a, b) -> a));

        List<MonthClosingDTOs.BoardRow> rows = pageEntries.stream().map(entry -> row(entry, assessments.get(entry.company().getId()))).toList();
        MonthClosingDTOs.Board board = new MonthClosingDTOs.Board(competence.toString(), result.holidaysLoaded(), summary(sorted), pageNumber,
                pageSize, sorted.size(), rows);
        log.info("month-closing.board firm={} competence={} companies={} ms={}", firmId, competence, sorted.size(),
                (System.nanoTime() - started) / 1_000_000);
        return board;
    }

    // ------------------------------------------------------------------ internals

    /** A company with the lines that pass the filters. */
    private record Entry(Company company, List<ObligationLineService.Line> lines) {

        boolean hasOverdue() {
            return lines.stream().anyMatch(line -> line.status() == ObligationStatus.OVERDUE);
        }

        LocalDate nextDue() {
            return lines.stream().filter(line -> OPEN.contains(line.status()) && line.dueDate() != null)
                    .map(ObligationLineService.Line::dueDate).min(Comparator.naturalOrder()).orElse(null);
        }
    }

    private static final Comparator<Entry> ORDER = Comparator
            .comparing((Entry entry) -> entry.hasOverdue() ? 0 : 1)
            .thenComparing(Entry::nextDue, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(entry -> entry.company().getName() == null ? "" : entry.company().getName().toLowerCase(Locale.ROOT));

    /** Active companies of the firm the user can see, filtered by the search text (name or CNPJ digits). */
    private List<Company> portfolio(UUID firmId, String search) {
        List<Company> all = tenantAccessService.filterAccessible(
                companyRepository.findByAccountingFirm_IdAndDeletedIsFalseOrderByNameAsc(firmId).stream()
                        .filter(company -> !Boolean.FALSE.equals(company.getActive())).toList(),
                Company::getId);
        if (search == null || search.isBlank()) {
            return all;
        }
        String term = search.strip().toLowerCase(Locale.ROOT);
        String digits = DocumentNumbers.onlyDigits(term);
        return all.stream().filter(company -> (company.getName() != null && company.getName().toLowerCase(Locale.ROOT).contains(term))
                || (!digits.isEmpty() && company.getDocument() != null
                && DocumentNumbers.onlyDigits(company.getDocument().getNumber()).contains(digits))).toList();
    }

    private static boolean regimeMatches(CompanyTaxRegimeService.RegimeAt regime, Set<TaxRegime> wanted) {
        return wanted.isEmpty() || (regime != null && wanted.contains(regime.regime()));
    }

    private Entry entry(Company company, ObligationLineService.Result result, Filter filter) {
        List<ObligationLineService.Line> lines = result.lines().getOrDefault(company.getId(), List.of()).stream()
                .filter(line -> filter.obligationCodes().isEmpty() || filter.obligationCodes().contains(line.type().getCode()))
                .filter(line -> filter.statuses().isEmpty() || filter.statuses().contains(line.status()))
                .toList();
        return new Entry(company, lines);
    }

    /** With a status or code filter only the companies that have a matching obligation stay. */
    private static boolean keep(Entry entry, Filter filter) {
        return !entry.lines().isEmpty() || (filter.statuses().isEmpty() && filter.obligationCodes().isEmpty());
    }

    private MonthClosingDTOs.BoardRow row(Entry entry, TaxAssessmentDTO assessment) {
        Company company = entry.company();
        return new MonthClosingDTOs.BoardRow(company.getId(), company.getName(),
                company.getDocument() == null ? null : DocumentNumbers.onlyDigits(company.getDocument().getNumber()),
                assessment == null ? company.getTaxRegimeType() : assessment.taxRegime(),
                assessment == null ? List.of() : assessment.alerts().stream().map(alert -> alert.code()).toList(),
                assessment == null || assessment.closing() == null ? null : assessment.closing().status(),
                assessment == null ? null : MonthClosingDTOs.money(assessment.totalTaxes()),
                entry.lines().stream().map(mapper::toLine).toList());
    }

    private static MonthClosingDTOs.Summary summary(Collection<Entry> entries) {
        Map<ObligationStatus, Integer> counts = new EnumMap<>(ObligationStatus.class);
        entries.forEach(entry -> entry.lines().forEach(line -> counts.merge(line.status(), 1, Integer::sum)));
        return new MonthClosingDTOs.Summary(entries.size(), count(counts, ObligationStatus.OVERDUE),
                count(counts, ObligationStatus.DUE_SOON), count(counts, ObligationStatus.PENDING), count(counts, ObligationStatus.DONE),
                count(counts, ObligationStatus.NOT_APPLICABLE), count(counts, ObligationStatus.NO_DEADLINE),
                count(counts, ObligationStatus.PAID_AT_SOURCE));
    }

    private static int count(Map<ObligationStatus, Integer> counts, ObligationStatus status) {
        return counts.getOrDefault(status, 0);
    }
}
