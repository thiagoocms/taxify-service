package br.com.cshub.taxify.support;

import br.com.cshub.taxify.domain.subscription.CurrentPlanServiceRow;
import br.com.cshub.taxify.domain.subscription.Subscription;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.repository.SubscriptionRepository;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

/**
 * The schedulers read every company's current plan in one query ({@link SubscriptionRepository#findCurrentPlanServices}).
 * For the unit tests that stub the per-company lookup ({@code findFirstBy...OrderByStartDateDesc}, with {@code any()} or
 * per company), this answers the batch query from those same stubs, for the given companies - so each test keeps saying
 * "this company is (not) entitled" the way it always did.
 */
public final class CurrentPlanStubs {

    private CurrentPlanStubs() {
    }

    /** The batch query answers, for each of {@code companyIds} (read on every call), what the per-company stub answers. */
    public static void fromPerCompanyStubs(SubscriptionRepository repository, Supplier<? extends Collection<UUID>> companyIds) {
        lenient().when(repository.findCurrentPlanServices(any())).thenAnswer(invocation -> {
            LocalDate day = invocation.getArgument(0);
            List<CurrentPlanServiceRow> rows = new ArrayList<>();
            for (UUID companyId : List.copyOf(companyIds.get())) {
                Optional<Subscription> current = repository
                        .findFirstByCompanyIdAndDeletedIsFalseAndStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDateDesc(
                                companyId, day, day);
                current.ifPresent(subscription -> rows.addAll(rowsOf(companyId, subscription)));
            }
            return rows;
        });
    }

    public static void fromPerCompanyStubs(SubscriptionRepository repository, UUID... companyIds) {
        List<UUID> ids = List.of(companyIds);
        fromPerCompanyStubs(repository, () -> ids);
    }

    /** The batch query answers from {@code current} (company id -> its current subscription), read on every call. */
    public static void fromMap(SubscriptionRepository repository, Map<UUID, Subscription> current) {
        lenient().when(repository.findCurrentPlanServices(any())).thenAnswer(invocation -> {
            List<CurrentPlanServiceRow> rows = new ArrayList<>();
            Map.copyOf(current).forEach((companyId, subscription) -> rows.addAll(rowsOf(companyId, subscription)));
            return rows;
        });
    }

    /** The rows of one subscription: one per service of its plan, or one with a null service. */
    public static List<CurrentPlanServiceRow> rowsOf(UUID companyId, Subscription subscription) {
        UUID subscriptionId = subscription.getId() == null ? UUID.nameUUIDFromBytes(companyId.toString().getBytes())
                : subscription.getId();
        Set<PlanServiceEnum> services = subscription.getPlan() == null || subscription.getPlan().getServices() == null
                ? Set.of() : subscription.getPlan().getServices();
        if (services.isEmpty()) {
            return List.of(new CurrentPlanServiceRow(companyId, subscription.getStartDate(), subscriptionId, null));
        }
        return services.stream()
                .map(service -> new CurrentPlanServiceRow(companyId, subscription.getStartDate(), subscriptionId, service))
                .toList();
    }
}
