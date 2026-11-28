package br.com.cshub.taxify.service.assessment;

import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.dto.assessment.AssessmentAlertDTO;
import br.com.cshub.taxify.dto.assessment.TaxAssessmentDTO;
import br.com.cshub.taxify.enumerated.TaxRegime;
import br.com.cshub.taxify.service.CompanyTaxRegimeService;
import br.com.cshub.taxify.service.assessment.TaxAssessmentCalculator.MonthRevenue;
import br.com.cshub.taxify.service.assessment.RevenueCfops.Kind;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** NSU-RN-37 (P-NSU-13 b): the alert of an RBT12 that may lack the NFC-e of before the capture. It changes no number. */
class Rbt12MissingNfceAlertTest {

    private static final YearMonth NOV = YearMonth.of(2026, 11);

    private static TaxAssessmentDTO assess(TaxRegime regime, Set<YearMonth> nfceMonths, YearMonth activityStart) {
        Company company = new Company(UUID.randomUUID());
        company.setName("Varejo Ficticio");
        company.setTaxRegimeType(regime);
        Map<YearMonth, MonthRevenue> revenue = new HashMap<>();
        for (YearMonth m = NOV.minusMonths(12); !m.isAfter(NOV); m = m.plusMonths(1)) {
            revenue.put(m, MonthRevenue.EMPTY.plus(Kind.RESALE, new BigDecimal("10000.00")));
        }
        return TaxAssessmentCalculator.assess(new TaxAssessmentCalculator.Input(company, NOV,
                new CompanyTaxRegimeService.RegimeAt(regime, null, null, null), revenue, 10, activityStart, false, nfceMonths));
    }

    private static boolean alerted(TaxAssessmentDTO assessment) {
        return assessment.alerts().stream().map(AssessmentAlertDTO::code).anyMatch("RBT12_MISSING_NFCE"::equals);
    }

    @Test
    void aMonthWithNfceAndAPreviousMonthWithoutAnyIsAlerted() {
        // the NSU brings October and November only: the 12 months before November miss NFC-e from Nov/2025 to Sep/2026
        TaxAssessmentDTO assessment = assess(TaxRegime.SIMPLES_NACIONAL, Set.of(YearMonth.of(2026, 10), NOV), YearMonth.of(2020, 1));
        assertThat(alerted(assessment)).isTrue();
        TaxAssessmentDTO without = assess(TaxRegime.SIMPLES_NACIONAL, Set.of(), YearMonth.of(2020, 1));
        assertThat(assessment.totalTaxes()).isEqualByComparingTo(without.totalTaxes());
    }

    @Test
    void twelveMonthsOfNfceOrNoNfceInTheMonthIsNotAlerted() {
        Set<YearMonth> all = new HashSet<>();
        for (YearMonth m = NOV.minusMonths(12); !m.isAfter(NOV); m = m.plusMonths(1)) {
            all.add(m);
        }
        assertThat(alerted(assess(TaxRegime.SIMPLES_NACIONAL, all, YearMonth.of(2020, 1)))).isFalse();
        assertThat(alerted(assess(TaxRegime.SIMPLES_NACIONAL, Set.of(YearMonth.of(2026, 10)), YearMonth.of(2020, 1)))).isFalse();
    }

    @Test
    void withoutAnOpeningDateTheTwelveMonthsCountEvenWithARecentFirstNote() {
        // the first note in the Taxify (October) is no start of activity: without opening_date the window is 12 months
        assertThat(alerted(assess(TaxRegime.SIMPLES_NACIONAL, Set.of(YearMonth.of(2026, 10), NOV), YearMonth.of(2026, 10)))).isTrue();
    }

    @Test
    void theMonthsBeforeTheOpeningDateDoNotCount() {
        Company company = new Company(UUID.randomUUID());
        company.setName("Varejo Novo Ficticio");
        company.setTaxRegimeType(TaxRegime.SIMPLES_NACIONAL);
        company.setOpeningDate(LocalDate.of(2026, 10, 5));
        TaxAssessmentDTO assessment = TaxAssessmentCalculator.assess(new TaxAssessmentCalculator.Input(company, NOV,
                new CompanyTaxRegimeService.RegimeAt(TaxRegime.SIMPLES_NACIONAL, null, null, null), new HashMap<>(), 10,
                YearMonth.of(2026, 10), false, Set.of(YearMonth.of(2026, 10), NOV)));
        assertThat(alerted(assessment)).isFalse();
    }

    @Test
    void onlyTheSimplesNacionalUsesTheRbt12() {
        assertThat(alerted(assess(TaxRegime.LUCRO_PRESUMIDO, Set.of(NOV), YearMonth.of(2020, 1)))).isFalse();
    }
}
