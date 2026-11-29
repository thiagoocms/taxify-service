package br.com.cshub.taxify.domain.subscription;

import br.com.cshub.taxify.enumerated.PlanServiceEnum;

import java.time.LocalDate;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The services of each company's current plan on a day, read for every company at once (one query per scheduler round
 * instead of one per company). The same rule as the per-company lookup the schedulers used
 * ({@code findFirstBy...OrderByStartDateDesc}): among the company's "vigente" subscriptions, the one with the most recent
 * {@code start_date}; a tie (two with the same start, only possible outside the screen, which refuses overlaps) is broken
 * by the subscription id, so the answer is stable - the same tie-break as {@code CaptureEntitlement}.
 *
 * <p>Pure: no I/O. A company without a current subscription has no services ({@link #servicesOf} is empty).
 */
public final class CurrentPlans {

    private final Map<UUID, Set<PlanServiceEnum>> servicesByCompany;

    private CurrentPlans(Map<UUID, Set<PlanServiceEnum>> servicesByCompany) {
        this.servicesByCompany = servicesByCompany;
    }

    public static CurrentPlans of(Collection<CurrentPlanServiceRow> rows) {
        Map<UUID, Pick> latest = new HashMap<>();
        for (CurrentPlanServiceRow row : rows) {
            if (row.companyId() == null) {
                continue;
            }
            Pick pick = latest.get(row.companyId());
            if (pick == null || pick.olderThan(row)) {
                pick = new Pick(row.startDate(), row.subscriptionId());
                latest.put(row.companyId(), pick);
            }
            if (pick.isOf(row) && row.service() != null) {
                pick.services.add(row.service());
            }
        }
        Map<UUID, Set<PlanServiceEnum>> result = new HashMap<>();
        latest.forEach((companyId, pick) -> result.put(companyId, Collections.unmodifiableSet(pick.services)));
        return new CurrentPlans(result);
    }

    /** The services of the company's current plan; empty without a current subscription. */
    public Set<PlanServiceEnum> servicesOf(UUID companyId) {
        return servicesByCompany.getOrDefault(companyId, Set.of());
    }

    /** {@link PlanServiceEnum#FISCAL_XML_IMPORT} with {@code source} as a source ({@link PlanServiceEnum#importsFrom}). */
    public boolean importsFrom(UUID companyId, PlanServiceEnum source) {
        return PlanServiceEnum.importsFrom(servicesOf(companyId), source);
    }

    public boolean includes(UUID companyId, PlanServiceEnum service) {
        return servicesOf(companyId).contains(service);
    }

    /** The subscription chosen so far for a company, and the services of its plan. */
    private static final class Pick {
        private final LocalDate startDate;
        private final UUID subscriptionId;
        private final Set<PlanServiceEnum> services = EnumSet.noneOf(PlanServiceEnum.class);

        private Pick(LocalDate startDate, UUID subscriptionId) {
            this.startDate = startDate;
            this.subscriptionId = subscriptionId;
        }

        boolean isOf(CurrentPlanServiceRow row) {
            return String.valueOf(subscriptionId).equals(String.valueOf(row.subscriptionId()));
        }

        /** {@code row} belongs to a subscription that starts later (or, on the same start, has the greater id). */
        boolean olderThan(CurrentPlanServiceRow row) {
            if (isOf(row)) {
                return false;
            }
            int byStart = compare(row.startDate(), startDate);
            if (byStart != 0) {
                return byStart > 0;
            }
            return String.valueOf(row.subscriptionId()).compareTo(String.valueOf(subscriptionId)) > 0;
        }

        private static int compare(LocalDate a, LocalDate b) {
            if (a == null || b == null) {
                return a == null ? (b == null ? 0 : -1) : 1;
            }
            return a.compareTo(b);
        }
    }
}
