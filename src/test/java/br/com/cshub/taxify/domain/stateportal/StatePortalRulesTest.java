package br.com.cshub.taxify.domain.stateportal;

import br.com.cshub.taxify.enumerated.StatePortalChannelStatus;
import br.com.cshub.taxify.enumerated.StatePortalNotApplicableReason;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spec 2026-12-04: the provider registry (PES-RN-01/02), the routing of a note to the issuer (PES-RN-09/11), the channel
 * status (PES-RN-14, CA-PES-10) and the import totals (6.1). Fictitious CNPJs.
 */
class StatePortalRulesTest {

    private static final String ALFA = "11222333000181";
    private static final String BETA = "12345678000195";
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 4);

    // ------------------------------------------------------------------ PES-RN-01/02

    @Test
    void theRegistryResolvesPeOnlyWhenTheUfIsEnabled() {
        StateOutboundProviderRegistry on = new StateOutboundProviderRegistry(List.of(new PeAssistedProvider()), Set.of("PE"));
        StateOutboundProviderRegistry off = new StateOutboundProviderRegistry(List.of(new PeAssistedProvider()), Set.of());

        assertThat(on.resolve(" pe ").applies()).isTrue();
        assertThat(on.resolve("PE").provider().providerKey()).isEqualTo("STATE_PORTAL_PE");
        assertThat(on.resolve("SP").reason()).isEqualTo(StatePortalNotApplicableReason.UF_WITHOUT_PROVIDER);
        assertThat(on.resolve(null).reason()).isEqualTo(StatePortalNotApplicableReason.COMPANY_WITHOUT_UF);
        assertThat(on.resolve(" ").reason()).isEqualTo(StatePortalNotApplicableReason.COMPANY_WITHOUT_UF);
        assertThat(off.resolve("PE").reason()).isEqualTo(StatePortalNotApplicableReason.UF_DISABLED);
    }

    // ------------------------------------------------------------------ PES-RN-09/11

    @Test
    void aNoteGoesToTheIssuerOnlyWhenActiveInPlanAndInThePortfolio() {
        UUID alfa = UUID.randomUUID();
        StatePortalRouter router = new StatePortalRouter(Map.of(
                ALFA, new StatePortalRouter.Candidate(alfa, "Alfa", true, true, true, "PE"),
                BETA, new StatePortalRouter.Candidate(UUID.randomUUID(), "Beta", true, true, false, "PE"),
                "33444555000181", new StatePortalRouter.Candidate(UUID.randomUUID(), "Gama", false, true, true, "PE"),
                "98765432000198", new StatePortalRouter.Candidate(UUID.randomUUID(), "Delta", true, false, true, "PE"),
                "11444777000161", new StatePortalRouter.Candidate(UUID.randomUUID(), "Epsilon", true, true, true, "PB")), "PE");

        assertThat(router.route("55", ALFA).outcome()).isEqualTo(StatePortalRouter.Outcome.STORE);
        assertThat(router.route("55", ALFA).company().companyId()).isEqualTo(alfa);
        assertThat(router.route("65", ALFA).outcome()).isEqualTo(StatePortalRouter.Outcome.STORE);
        assertThat(router.route("57", ALFA).outcome()).isEqualTo(StatePortalRouter.Outcome.NOT_NFE);
        assertThat(router.route("55", "00000000000191").outcome()).isEqualTo(StatePortalRouter.Outcome.NOT_REGISTERED);
        assertThat(router.route("55", "33444555000181").outcome()).isEqualTo(StatePortalRouter.Outcome.INACTIVE);
        assertThat(router.route("55", "98765432000198").outcome()).isEqualTo(StatePortalRouter.Outcome.NOT_IN_PLAN);
        StatePortalRouter.Route portfolio = router.route("55", BETA);
        assertThat(portfolio.outcome()).isEqualTo(StatePortalRouter.Outcome.NOT_IN_PORTFOLIO);
        assertThat(portfolio.company()).as("never says which company").isNull();
        StatePortalRouter.Route otherUf = router.route("55", "11444777000161");
        assertThat(otherUf.outcome()).isEqualTo(StatePortalRouter.Outcome.STORE);
        assertThat(otherUf.ufMismatch()).isTrue();
    }

    @Test
    void anEventGoesToTheIssuerOfItsKey() {
        UUID alfa = UUID.randomUUID();
        StatePortalRouter router = new StatePortalRouter(Map.of(ALFA,
                new StatePortalRouter.Candidate(alfa, "Alfa", true, true, true, "PE")), "PE");
        String key = "26" + "2611" + ALFA + "55" + "001" + "000000123" + "1" + "12345678" + "0";

        assertThat(router.routeEvent(key).company().companyId()).isEqualTo(alfa);
        assertThat(router.routeEvent("123").outcome()).isEqualTo(StatePortalRouter.Outcome.NOT_NFE);
    }

    // ------------------------------------------------------------------ PES-RN-14

    @Test
    void ca10TheChannelStatusFollowsTheOrderOfTheRule() {
        LocalDateTime emitted = TODAY.minusDays(3).atTime(10, 0);

        assertThat(status(true, LocalDate.of(2026, 12, 3), emitted)).isEqualTo(StatePortalChannelStatus.NOT_LINKED);
        assertThat(status(false, null, null)).isEqualTo(StatePortalChannelStatus.NO_RECENT_EMISSION);
        assertThat(status(false, null, TODAY.minusDays(91).atStartOfDay())).isEqualTo(StatePortalChannelStatus.NO_RECENT_EMISSION);
        assertThat(status(false, null, emitted)).isEqualTo(StatePortalChannelStatus.NEVER_IMPORTED);
        // CA-PES-10: covered until 24/11, today 04/12 -> 10 days without importing, more than 7
        assertThat(StatePortalChannelRules.daysWithoutImport(LocalDate.of(2026, 11, 24), TODAY)).isEqualTo(10);
        assertThat(status(false, LocalDate.of(2026, 11, 24), emitted)).isEqualTo(StatePortalChannelStatus.STALE);
        assertThat(status(false, LocalDate.of(2026, 11, 27), emitted)).as("7 days is not more than 7")
                .isEqualTo(StatePortalChannelStatus.COVERED);
    }

    @Test
    void theCompanyStatusIsTheWorstOfItsModels() {
        assertThat(StatePortalChannelRules.worst(List.of(StatePortalChannelStatus.COVERED, StatePortalChannelStatus.STALE)))
                .isEqualTo(StatePortalChannelStatus.STALE);
        assertThat(StatePortalChannelRules.worst(List.of(StatePortalChannelStatus.NO_RECENT_EMISSION,
                StatePortalChannelStatus.NEVER_IMPORTED))).isEqualTo(StatePortalChannelStatus.NEVER_IMPORTED);
        assertThat(StatePortalChannelRules.worst(List.of())).isEqualTo(StatePortalChannelStatus.NO_RECENT_EMISSION);
    }

    // ------------------------------------------------------------------ 6.1

    @Test
    void xmlReadSumsEverythingButTheUfWarning() {
        StatePortalImportTotals.Tally tally = new StatePortalImportTotals.Tally();
        tally.stored = 20;
        tally.alreadyPresent = 5;
        tally.ignoredCteAuthorized = 25;
        tally.ignoredPassageRecord = 4;
        tally.notRegistered = 1;
        tally.ufMismatch = 3;

        StatePortalImportTotals totals = tally.toTotals();

        assertThat(totals.xmlRead()).isEqualTo(55);
        assertThat(totals.plus(totals).xmlRead()).isEqualTo(110);
        assertThat(totals.plus(StatePortalImportTotals.ZERO)).isEqualTo(totals);
    }

    private static StatePortalChannelStatus status(boolean notLinked, LocalDate coveredUntil, LocalDateTime lastOutbound) {
        return StatePortalChannelRules.status(new StatePortalChannelRules.Facts(notLinked, coveredUntil, lastOutbound), TODAY, 7);
    }
}
