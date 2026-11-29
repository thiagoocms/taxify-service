package br.com.cshub.taxify.domain.subscription;

import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The current plan of every company from one query: the same choice the per-company lookup made (the "vigente"
 * subscription with the most recent start), the entitlement rules of the schedulers on top of it.
 */
class CurrentPlansTest {

    private static final UUID COMPANY = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-0000000000c2");
    private static final UUID OLD_SUBSCRIPTION = UUID.fromString("00000000-0000-0000-0000-00000000005a");
    private static final UUID NEW_SUBSCRIPTION = UUID.fromString("00000000-0000-0000-0000-00000000005b");
    private static final LocalDate JAN = LocalDate.of(2026, 1, 1);
    private static final LocalDate JUN = LocalDate.of(2026, 6, 1);

    private static CurrentPlanServiceRow row(UUID company, LocalDate start, UUID subscription, PlanServiceEnum service) {
        return new CurrentPlanServiceRow(company, start, subscription, service);
    }

    @Test
    void aCompanyWithoutACurrentSubscriptionHasNoServices() {
        CurrentPlans plans = CurrentPlans.of(List.of(row(OTHER, JAN, OLD_SUBSCRIPTION, PlanServiceEnum.FISCAL_XML_IMPORT)));

        assertThat(plans.servicesOf(COMPANY)).isEmpty();
        assertThat(plans.importsFrom(COMPANY, PlanServiceEnum.SIEG_INTEGRATION)).isFalse();
        assertThat(plans.includes(COMPANY, PlanServiceEnum.FISCAL_XML_IMPORT)).isFalse();
    }

    @Test
    void importNeedsTheSourceToo() {
        CurrentPlans plans = CurrentPlans.of(List.of(
                row(COMPANY, JAN, OLD_SUBSCRIPTION, PlanServiceEnum.FISCAL_XML_IMPORT),
                row(COMPANY, JAN, OLD_SUBSCRIPTION, PlanServiceEnum.SEFAZ_INTEGRATION)));

        assertThat(plans.importsFrom(COMPANY, PlanServiceEnum.SEFAZ_INTEGRATION)).isTrue();
        assertThat(plans.importsFrom(COMPANY, PlanServiceEnum.SIEG_INTEGRATION)).isFalse();
        assertThat(plans.importsFrom(COMPANY, PlanServiceEnum.NFSE_NATIONAL_INTEGRATION)).isFalse();
        assertThat(plans.includes(COMPANY, PlanServiceEnum.FISCAL_XML_IMPORT)).isTrue();
    }

    @Test
    void theSourceWithoutTheImportIsNotEntitled() {
        CurrentPlans plans = CurrentPlans.of(List.of(row(COMPANY, JAN, OLD_SUBSCRIPTION, PlanServiceEnum.SIEG_INTEGRATION)));

        assertThat(plans.importsFrom(COMPANY, PlanServiceEnum.SIEG_INTEGRATION)).isFalse();
    }

    /** The most recent start wins, in whatever order the rows come - and the older plan's services do not leak in. */
    @Test
    void theMostRecentStartWinsWhateverTheOrderOfTheRows() {
        List<CurrentPlanServiceRow> rows = new ArrayList<>(List.of(
                row(COMPANY, JAN, OLD_SUBSCRIPTION, PlanServiceEnum.FISCAL_XML_IMPORT),
                row(COMPANY, JAN, OLD_SUBSCRIPTION, PlanServiceEnum.SIEG_INTEGRATION),
                row(COMPANY, JUN, NEW_SUBSCRIPTION, PlanServiceEnum.FISCAL_XML_IMPORT),
                row(COMPANY, JUN, NEW_SUBSCRIPTION, PlanServiceEnum.SEFAZ_INTEGRATION)));
        Random random = new Random(11);
        for (int i = 0; i < 20; i++) {
            Collections.shuffle(rows, random);
            CurrentPlans plans = CurrentPlans.of(rows);
            assertThat(plans.servicesOf(COMPANY))
                    .containsExactlyInAnyOrder(PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SEFAZ_INTEGRATION);
            assertThat(plans.importsFrom(COMPANY, PlanServiceEnum.SIEG_INTEGRATION)).isFalse();
        }
    }

    /** The most recent subscription on a plan without services: not entitled, even with an older one that was. */
    @Test
    void theMostRecentOnAPlanWithoutServicesIsNotEntitled() {
        CurrentPlans plans = CurrentPlans.of(List.of(
                row(COMPANY, JAN, OLD_SUBSCRIPTION, PlanServiceEnum.FISCAL_XML_IMPORT),
                row(COMPANY, JAN, OLD_SUBSCRIPTION, PlanServiceEnum.SIEG_INTEGRATION),
                row(COMPANY, JUN, NEW_SUBSCRIPTION, null)));

        assertThat(plans.servicesOf(COMPANY)).isEmpty();
        assertThat(plans.importsFrom(COMPANY, PlanServiceEnum.SIEG_INTEGRATION)).isFalse();
    }

    /** Same start (only possible outside the screen): the greater subscription id, so the answer never flips. */
    @Test
    void aTieOnTheStartIsBrokenByTheSubscriptionId() {
        List<CurrentPlanServiceRow> rows = new ArrayList<>(List.of(
                row(COMPANY, JAN, OLD_SUBSCRIPTION, PlanServiceEnum.FISCAL_XML_IMPORT),
                row(COMPANY, JAN, NEW_SUBSCRIPTION, PlanServiceEnum.FISCAL_XML_IMPORT),
                row(COMPANY, JAN, NEW_SUBSCRIPTION, PlanServiceEnum.NFSE_NATIONAL_INTEGRATION)));
        Random random = new Random(3);
        for (int i = 0; i < 10; i++) {
            Collections.shuffle(rows, random);
            assertThat(CurrentPlans.of(rows).importsFrom(COMPANY, PlanServiceEnum.NFSE_NATIONAL_INTEGRATION)).isTrue();
        }
    }

    @Test
    void eachCompanyKeepsItsOwnPlan() {
        CurrentPlans plans = CurrentPlans.of(List.of(
                row(COMPANY, JAN, OLD_SUBSCRIPTION, PlanServiceEnum.FISCAL_XML_IMPORT),
                row(COMPANY, JAN, OLD_SUBSCRIPTION, PlanServiceEnum.SIEG_INTEGRATION),
                row(OTHER, JUN, NEW_SUBSCRIPTION, PlanServiceEnum.REPORTS)));

        assertThat(plans.importsFrom(COMPANY, PlanServiceEnum.SIEG_INTEGRATION)).isTrue();
        assertThat(plans.servicesOf(OTHER)).containsExactly(PlanServiceEnum.REPORTS);
        assertThat(plans.importsFrom(OTHER, PlanServiceEnum.SIEG_INTEGRATION)).isFalse();
    }
}
