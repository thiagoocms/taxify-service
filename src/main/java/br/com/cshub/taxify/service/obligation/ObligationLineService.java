package br.com.cshub.taxify.service.obligation;

import br.com.cshub.taxify.common.InListChunks;
import br.com.cshub.taxify.config.MonthClosingProperties;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.company.StateRegistration;
import br.com.cshub.taxify.domain.fronteira.EfiscoExtract;
import br.com.cshub.taxify.domain.obligation.BusinessCalendar;
import br.com.cshub.taxify.domain.obligation.CalendarHoliday;
import br.com.cshub.taxify.domain.obligation.CompanyObligation;
import br.com.cshub.taxify.domain.obligation.CompanyObligationSetting;
import br.com.cshub.taxify.domain.obligation.DueDateCalculator;
import br.com.cshub.taxify.domain.obligation.ObligationApplicability;
import br.com.cshub.taxify.domain.obligation.ObligationStatusResolver;
import br.com.cshub.taxify.domain.obligation.ObligationType;
import br.com.cshub.taxify.enumerated.DueRule;
import br.com.cshub.taxify.enumerated.ObligationSettingMode;
import br.com.cshub.taxify.enumerated.ObligationStatus;
import br.com.cshub.taxify.enumerated.ObligationTypeStatus;
import br.com.cshub.taxify.enumerated.Periodicity;
import br.com.cshub.taxify.enumerated.TaxRegime;
import br.com.cshub.taxify.repository.CalendarHolidayRepository;
import br.com.cshub.taxify.repository.CompanyObligationRepository;
import br.com.cshub.taxify.repository.CompanyObligationSettingRepository;
import br.com.cshub.taxify.repository.EfiscoExtractRepository;
import br.com.cshub.taxify.repository.ObligationTypeRepository;
import br.com.cshub.taxify.service.CompanyTaxRegimeService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The obligations of some companies in a competence, calculated at the reading (FM-RN-06): which catalog entries apply
 * (FM-RN-02/03), their deadline (FM-RN-04/05) and their situation today (FM-RN-07), with the user's marking if any. The
 * rules are the pure classes of {@code domain.obligation}; this only loads what they read, in a fixed number of queries
 * whatever the number of companies - the catalog, the regimes, the settings, the markings, the e-Fisco extracts and the
 * holidays - and joins them.
 */
@Service
public class ObligationLineService {

    /**
     * One obligation of one company. {@code marking} and {@code dueDate} may be null; {@code extract} only for FROM_SOURCE.
     * {@code dueDate} is what is shown (the marking's snapshot when marked); {@code ruleDueDate} is the one of the rule in force,
     * which a new marking stores as its snapshot.
     */
    public record Line(UUID companyId, ObligationType type, YearMonth competence, LocalDate dueDate, LocalDate ruleDueDate,
                       ObligationStatus status, CompanyObligation marking, EfiscoExtract extract) {
    }

    /**
     * @param lines          per company, by deadline then code
     * @param typesInForce   the confirmed catalog entries in force in the competence, by code (applicable or not)
     * @param holidaysLoaded every year the deadlines fall in has holidays registered (FM-RN-05)
     * @param holidayYears   the years the deadlines fall in
     */
    public record Result(Map<UUID, List<Line>> lines, Map<String, ObligationType> typesInForce, boolean holidaysLoaded,
                         Set<Integer> holidayYears) {
    }

    private static final int HOLIDAY_MONTHS_AHEAD = 14;

    private final ObligationTypeRepository typeRepository;
    private final CompanyObligationRepository obligationRepository;
    private final CompanyObligationSettingRepository settingRepository;
    private final EfiscoExtractRepository extractRepository;
    private final CalendarHolidayRepository holidayRepository;
    private final CompanyTaxRegimeService regimeService;
    private final MonthClosingProperties properties;
    private final Clock clock;

    public ObligationLineService(ObligationTypeRepository typeRepository, CompanyObligationRepository obligationRepository,
                                 CompanyObligationSettingRepository settingRepository, EfiscoExtractRepository extractRepository,
                                 CalendarHolidayRepository holidayRepository, CompanyTaxRegimeService regimeService,
                                 MonthClosingProperties properties, Clock clock) {
        this.typeRepository = typeRepository;
        this.obligationRepository = obligationRepository;
        this.settingRepository = settingRepository;
        this.extractRepository = extractRepository;
        this.holidayRepository = holidayRepository;
        this.regimeService = regimeService;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Result linesOf(Collection<Company> companies, YearMonth competence) {
        Map<String, ObligationType> inForce = typesInForce(competence);
        List<ObligationType> existing = inForce.values().stream()
                .filter(type -> DueDateCalculator.existsIn(type.terms(), competence)).toList();
        List<CalendarHoliday> holidays = holidays(competence);
        Set<Integer> years = existing.isEmpty() ? Set.of(competence.plusMonths(1).getYear()) : dueYears(existing, competence);
        boolean loaded = years.stream().allMatch(year -> holidays.stream().anyMatch(holiday -> holiday.getDate().getYear() == year));
        Map<UUID, List<Line>> lines = new LinkedHashMap<>();
        companies.forEach(company -> lines.put(company.getId(), new ArrayList<>()));
        if (!existing.isEmpty() && !companies.isEmpty()) {
            fill(lines, companies, existing, competence, holidays);
        }
        lines.values().forEach(list -> list.sort(BY_DEADLINE));
        return new Result(lines, inForce, loaded, years);
    }

    // ------------------------------------------------------------------ internals

    private void fill(Map<UUID, List<Line>> lines, Collection<Company> companies, List<ObligationType> types, YearMonth competence,
                      List<CalendarHoliday> holidays) {
        List<UUID> ids = companies.stream().map(Company::getId).toList();
        LocalDate today = LocalDate.now(clock);
        Map<UUID, CompanyTaxRegimeService.RegimeAt> regimes = regimeService.regimesAt(companies, competence);
        Map<UUID, List<CompanyObligationSetting>> settings = InListChunks.query(ids, settingRepository::findOfCompanies).stream()
                .collect(Collectors.groupingBy(CompanyObligationSetting::getCompanyId));
        Map<String, CompanyObligation> markings = markings(ids, competence);
        Map<UUID, EfiscoExtract> extracts = types.stream().anyMatch(type -> type.getDueRule() == DueRule.FROM_SOURCE)
                ? extracts(ids, competence) : Map.of();
        Map<String, BusinessCalendar> calendars = new HashMap<>();
        int dueSoonDays = properties.effectiveDueSoonBusinessDays();

        for (Company company : companies) {
            TaxRegime regime = regimes.get(company.getId()) == null ? null : regimes.get(company.getId()).regime();
            ObligationApplicability.CompanyFacts facts = facts(company);
            BusinessCalendar calendar = calendars.computeIfAbsent(calendarKey(company), key -> calendarOf(holidays, company));
            for (ObligationType type : types) {
                ObligationSettingMode setting = settingIn(settings.get(company.getId()), type.getCode(), competence);
                CompanyObligation marking = markings.get(markingKey(company.getId(), type.getCode()));
                // a line the user already marked never disappears (FM-RN-03/06): a setting or a new catalog version does not undo it
                if (marking == null && !ObligationApplicability.applies(type.filters(), facts, regime, setting)) {
                    continue;
                }
                EfiscoExtract extract = type.getDueRule() == DueRule.FROM_SOURCE ? extracts.get(company.getId()) : null;
                // a marked line shows the deadline seen when it was marked (FM-RN-06 snapshot); an unmarked one, the rule in force
                LocalDate ruleDueDate = DueDateCalculator.dueDate(type.terms(), competence, calendar,
                        extract == null ? null : extract.getDueDate()).orElse(null);
                LocalDate dueDate = marking != null && marking.getDueDate() != null ? marking.getDueDate() : ruleDueDate;
                ObligationStatus status = ObligationStatusResolver.resolve(marking == null ? null : marking.getStatus(), dueDate,
                        today, calendar, dueSoonDays, extract != null && paidAtSource(extract));
                lines.get(company.getId()).add(new Line(company.getId(), type, competence, dueDate, ruleDueDate, status, marking, extract));
            }
        }
    }

    /** The confirmed catalog entries in force in the competence, by code. */
    private Map<String, ObligationType> typesInForce(YearMonth competence) {
        Map<String, ObligationType> byCode = new LinkedHashMap<>();
        for (ObligationType type : typeRepository.findByStatusAndDeletedIsFalseOrderByCodeAscVersionDesc(ObligationTypeStatus.CONFIRMED)) {
            if (type.isInForceIn(competence)) {
                byCode.putIfAbsent(type.getCode(), type);
            }
        }
        return byCode;
    }

    private Map<String, CompanyObligation> markings(List<UUID> ids, YearMonth competence) {
        Map<String, CompanyObligation> byKey = new HashMap<>();
        for (CompanyObligation marking : InListChunks.query(ids, chunk -> obligationRepository.findOfCompanies(chunk, competence.atDay(1)))) {
            byKey.put(markingKey(marking.getCompanyId(), marking.getObligationCode()), marking);
        }
        return byKey;
    }

    private Map<UUID, EfiscoExtract> extracts(List<UUID> ids, YearMonth competence) {
        Map<UUID, EfiscoExtract> byCompany = new HashMap<>();
        InListChunks.query(ids, chunk -> extractRepository.findByCompany_IdInAndPeriodAndDeletedIsFalse(chunk, competence.toString()))
                .forEach(extract -> byCompany.put(extract.getCompany().getId(), extract));
        return byCompany;
    }

    /** One query: from the first day of the competence to {@value #HOLIDAY_MONTHS_AHEAD} months ahead (and a bit before, for "today"). */
    private List<CalendarHoliday> holidays(YearMonth competence) {
        LocalDate today = LocalDate.now(clock);
        LocalDate from = competence.atDay(1).isBefore(today) ? competence.atDay(1) : today;
        LocalDate to = competence.plusMonths(HOLIDAY_MONTHS_AHEAD).atEndOfMonth();
        return holidayRepository.findByDateBetweenAndDeletedIsFalseOrderByDateAsc(from.withDayOfYear(1),
                to.withDayOfYear(to.lengthOfYear()));
    }

    private static BusinessCalendar calendarOf(List<CalendarHoliday> holidays, Company company) {
        return BusinessCalendar.of(holidays.stream().filter(holiday -> holiday.appliesTo(company.getUf(), company.getAddressCityCode()))
                .map(CalendarHoliday::getDate).toList());
    }

    private static String calendarKey(Company company) {
        return (company.getUf() == null ? "" : company.getUf().strip().toUpperCase()) + "|"
                + (company.getAddressCityCode() == null ? "" : company.getAddressCityCode().strip());
    }

    private static Set<Integer> dueYears(List<ObligationType> types, YearMonth competence) {
        Set<Integer> years = new HashSet<>();
        for (ObligationType type : types) {
            int offset = type.getDueMonthOffset();
            YearMonth reference = type.terms().periodicity() == Periodicity.ANNUAL
                    ? YearMonth.of(competence.getYear() - 1, 12) : competence;
            years.add(reference.plusMonths(offset).getYear());
        }
        return years;
    }

    private static ObligationApplicability.CompanyFacts facts(Company company) {
        Set<String> ufs = company.getStateRegistrations().stream()
                .filter(registration -> !"ISENTO".equals(registration.getNumber())).map(StateRegistration::getUf).collect(Collectors.toSet());
        return new ObligationApplicability.CompanyFacts(company.getUf(), company.getAddressCityCode(), ufs);
    }

    /** The setting in force: the latest one that started on or before the competence. */
    private static ObligationSettingMode settingIn(List<CompanyObligationSetting> settings, String code, YearMonth competence) {
        if (settings == null) {
            return null;
        }
        return settings.stream()
                .filter(setting -> setting.getObligationCode().equals(code) && !setting.getFromCompetence().isAfter(competence))
                .max(Comparator.comparing(CompanyObligationSetting::getFromCompetence)).map(CompanyObligationSetting::getMode).orElse(null);
    }

    /** FM-RN-07: the extract shows more than nothing to pay and all of it paid. */
    static boolean paidAtSource(EfiscoExtract extract) {
        BigDecimal due = extract.getIcmsARecolher();
        BigDecimal paid = extract.getIcmsPago();
        return due != null && paid != null && due.signum() > 0 && paid.compareTo(due) >= 0;
    }

    private static String markingKey(UUID companyId, String code) {
        return companyId + "|" + code;
    }

    private static final Comparator<Line> BY_DEADLINE = Comparator
            .comparing((Line line) -> line.dueDate(), Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(line -> line.type().getCode());
}
