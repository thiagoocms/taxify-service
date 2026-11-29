package br.com.cshub.taxify.service.firmaccess;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.PlatformAdminService;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.firmaccess.FirmSubscription;
import br.com.cshub.taxify.enumerated.FirmSubscriptionStatus;
import br.com.cshub.taxify.repository.FirmSubscriptionRepository;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * F1-RN-10 in one query per round: {@link RoutineGate#prefetch} answers the firms at once with the same rule as the
 * per-firm question, and the skipped counts of the log stay the same.
 */
class RoutineGateTest {

    private final UUID active = UUID.randomUUID();
    private final UUID blocked = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    @Test
    void prefetchAnswersEveryFirmInOneCallAndTheRoundAsksNoMore() {
        AtomicInteger single = new AtomicInteger();
        List<Collection<UUID>> bulk = new ArrayList<>();
        RoutineGate gate = new RoutineGate("test", firmId -> {
            single.incrementAndGet();
            return !blocked.equals(firmId);
        }, firmIds -> {
            bulk.add(List.copyOf(firmIds));
            Map<UUID, Boolean> answers = new HashMap<>();
            firmIds.forEach(firmId -> answers.put(firmId, !blocked.equals(firmId)));
            return answers;
        });

        gate.prefetch(Arrays.asList(active, blocked, active, null));

        assertThat(bulk).hasSize(1);
        assertThat(bulk.getFirst()).containsExactlyInAnyOrder(active, blocked);
        assertThat(gate.allowsFirm(active)).isTrue();
        assertThat(gate.allowsFirm(blocked)).isFalse();
        assertThat(gate.allows(company(blocked))).isFalse();
        assertThat(gate.allows(company(active))).isTrue();
        assertThat(single).as("no per-firm question for the prefetched firms").hasValue(0);
        // the skipped counts are the round's questions, as before
        assertThat(gate.skippedFirms()).isEqualTo(1);
        assertThat(gate.skippedCompanies()).isEqualTo(1);

        // a firm out of the prefetch: asked alone, the same rule
        assertThat(gate.allowsFirm(other)).isTrue();
        assertThat(single).hasValue(1);
        // prefetching what is known asks nothing
        gate.prefetch(List.of(active, blocked, other));
        assertThat(bulk).hasSize(1);
    }

    @Test
    void withoutBulkThePrefetchDoesNothing() {
        RoutineGate gate = RoutineGate.allowAll("test").prefetch(List.of(active, blocked));

        assertThat(gate.allowsFirm(blocked)).isTrue();
        assertThat(gate.allowsFirm(null)).isFalse();
    }

    /** The real service: one query for the firms (findByAccountingFirmIdIn), the same answers as one by one. */
    @Test
    void theServiceGateAnswersTheFirmsWithOneQuery() {
        FirmSubscriptionRepository repository = mock(FirmSubscriptionRepository.class);
        FirmSubscription activeSubscription = subscription(active, FirmSubscriptionStatus.ACTIVE);
        FirmSubscription blockedSubscription = subscription(blocked, FirmSubscriptionStatus.BLOCKED);
        when(repository.findByAccountingFirmIdInAndDeletedIsFalse(any()))
                .thenReturn(List.of(activeSubscription, blockedSubscription));
        FirmAccessService service = new FirmAccessService(repository, mock(PlatformAdminService.class),
                mock(CurrentUserService.class), new MutableClock(LocalDateTime.of(2026, 11, 28, 10, 0)));

        RoutineGate gate = service.routineGate("test").prefetch(Set.of(active, blocked, other));

        assertThat(gate.allowsFirm(active)).isTrue();
        assertThat(gate.allowsFirm(blocked)).isFalse();
        assertThat(gate.allowsFirm(other)).as("no firm_subscription: SUSPENDED, as one by one").isFalse();
        verify(repository, times(1)).findByAccountingFirmIdInAndDeletedIsFalse(any());
        verify(repository, never()).findByAccountingFirmIdAndDeletedIsFalse(any());
        // one by one, the same answers
        when(repository.findByAccountingFirmIdAndDeletedIsFalse(active)).thenReturn(Optional.of(activeSubscription));
        when(repository.findByAccountingFirmIdAndDeletedIsFalse(blocked)).thenReturn(Optional.of(blockedSubscription));
        for (UUID firmId : List.of(active, blocked, other)) {
            assertThat(service.allowsAutomaticRoutines(firmId)).as("firm %s", firmId).isEqualTo(gate.allowsFirm(firmId));
        }
    }

    private static Company company(UUID firmId) {
        Company company = new Company(UUID.randomUUID());
        company.setAccountingFirm(new AccountingFirm(firmId));
        return company;
    }

    private static FirmSubscription subscription(UUID firmId, FirmSubscriptionStatus status) {
        FirmSubscription subscription = new FirmSubscription();
        subscription.setAccountingFirmId(firmId);
        subscription.setStatus(status);
        return subscription;
    }
}
