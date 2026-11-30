package br.com.cshub.taxify.domain.obligation;

import br.com.cshub.taxify.domain.obligation.ObligationApplicability.CompanyFacts;
import br.com.cshub.taxify.domain.obligation.ObligationApplicability.Filters;
import br.com.cshub.taxify.enumerated.ObligationMode;
import br.com.cshub.taxify.enumerated.ObligationSettingMode;
import br.com.cshub.taxify.enumerated.TaxRegime;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** FM-RN-02 and FM-RN-03: CA-02, CA-03, CA-04 and CT-20. */
class ObligationApplicabilityTest {

    private static final Filters PGDAS = new Filters(Set.of(TaxRegime.SIMPLES_NACIONAL), null, null, null, ObligationMode.AUTO);
    private static final Filters DESTDA = new Filters(Set.of(TaxRegime.SIMPLES_NACIONAL), null, null, "PE", ObligationMode.AUTO);
    private static final Filters OPT_IN = new Filters(Set.of(), null, null, null, ObligationMode.OPT_IN);
    private static final CompanyFacts WITH_IE_IN_PE = new CompanyFacts("PE", "2611606", Set.of("PE"));
    private static final CompanyFacts WITHOUT_IE = new CompanyFacts("PE", "2611606", Set.of());

    @Test
    void ca02_theRegimeOfTheCompetenceDecides() {
        assertThat(ObligationApplicability.applies(PGDAS, WITH_IE_IN_PE, TaxRegime.SIMPLES_NACIONAL, null)).isTrue();
        assertThat(ObligationApplicability.applies(PGDAS, WITH_IE_IN_PE, TaxRegime.LUCRO_PRESUMIDO, null)).isFalse();
    }

    @Test
    void ca03_theStateRegistrationInTheUfIsRequired() {
        assertThat(ObligationApplicability.applies(DESTDA, WITHOUT_IE, TaxRegime.SIMPLES_NACIONAL, null)).isFalse();
        assertThat(ObligationApplicability.applies(DESTDA, WITH_IE_IN_PE, TaxRegime.SIMPLES_NACIONAL, null)).isTrue();
        assertThat(ObligationApplicability.applies(DESTDA, new CompanyFacts("PE", null, Set.of("SP")), TaxRegime.SIMPLES_NACIONAL, null))
                .isFalse();
    }

    @Test
    void ca04_optInOnlyEntersWithAnAlwaysSetting_andNeverKeepsAnAutoOut() {
        assertThat(ObligationApplicability.applies(OPT_IN, WITH_IE_IN_PE, TaxRegime.LUCRO_PRESUMIDO, null)).isFalse();
        assertThat(ObligationApplicability.applies(OPT_IN, WITH_IE_IN_PE, TaxRegime.LUCRO_PRESUMIDO, ObligationSettingMode.ALWAYS)).isTrue();
        assertThat(ObligationApplicability.applies(PGDAS, WITH_IE_IN_PE, TaxRegime.SIMPLES_NACIONAL, ObligationSettingMode.NEVER)).isFalse();
    }

    @Test
    void alwaysEntersEvenOutsideTheFilters() {
        assertThat(ObligationApplicability.applies(DESTDA, WITHOUT_IE, TaxRegime.LUCRO_REAL, ObligationSettingMode.ALWAYS)).isTrue();
    }

    @Test
    void ct20_withoutARegimeOnlyTheObligationsWithoutARegimeFilterEnter() {
        Filters noRegimeFilter = new Filters(Set.of(), null, null, null, ObligationMode.AUTO);
        assertThat(ObligationApplicability.applies(noRegimeFilter, WITH_IE_IN_PE, null, null)).isTrue();
        assertThat(ObligationApplicability.applies(PGDAS, WITH_IE_IN_PE, null, null)).isFalse();
    }

    @Test
    void ufAndCityFiltersCompareIgnoringCase() {
        Filters recife = new Filters(Set.of(), "pe", "2611606", null, ObligationMode.AUTO);
        assertThat(ObligationApplicability.applies(recife, WITH_IE_IN_PE, null, null)).isTrue();
        assertThat(ObligationApplicability.applies(recife, new CompanyFacts("PE", "2609600", Set.of()), null, null)).isFalse();
        assertThat(ObligationApplicability.applies(recife, new CompanyFacts("SP", "2611606", Set.of()), null, null)).isFalse();
    }
}
