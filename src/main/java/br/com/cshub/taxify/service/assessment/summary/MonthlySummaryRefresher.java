package br.com.cshub.taxify.service.assessment.summary;

import br.com.cshub.taxify.common.NamedLocks;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository.Change;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Rebuilds a company's monthly summary from its notes, in its own transaction:
 * <ul>
 *   <li><b>READ COMMITTED</b> - the {@code INSERT ... SELECT} reads the latest committed notes and takes no lock on
 *       them (no gap or shared locks on {@code fiscal_documents}: the captures keep writing meanwhile);</li>
 *   <li>under the company's named lock ({@code GET_LOCK}, held until the commit) - two instances, or the routine and a
 *       request, never rebuild the same company at once, so a slower, older rebuild can't commit over a newer one;</li>
 *   <li>the changes are read <b>after</b> the lock and only the ids read are deleted: a change committed later stays
 *       for the next rebuild (it may already be in this one - rebuilding twice is harmless).</li>
 * </ul>
 */
@Component
public class MonthlySummaryRefresher {

    private static final Logger log = LoggerFactory.getLogger(MonthlySummaryRefresher.class);
    private static final String LOCK_PREFIX = "taxify_asum_";
    private static final YearMonth FIRST = YearMonth.of(1000, 1);
    private static final YearMonth LAST = YearMonth.of(9999, 11);

    /** What a refresh did. */
    public enum Outcome {
        /** The summary of the company is current (nothing pending, or the pending months were rebuilt). */
        CURRENT,
        /** Only whole-company work was pending and it was not allowed here (left to the routine). */
        SKIPPED,
        /** Another instance or thread held the company's lock longer than the wait. */
        BUSY
    }

    private final AssessmentMonthlySummaryRepository repository;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final int lockSeconds;

    public MonthlySummaryRefresher(AssessmentMonthlySummaryRepository repository, PlatformTransactionManager transactionManager,
                                   Clock clock, @Value("${taxify.assessment-summary.lock-seconds:5}") int lockSeconds) {
        this.repository = repository;
        this.clock = clock;
        this.lockSeconds = lockSeconds;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /**
     * Applies the company's pending changes.
     *
     * @param allowWholeCompany rebuild every month when the company was never built or a whole-company change is
     *                          pending (the routine); {@code false} on a request, which reads such a company from the notes
     */
    public Outcome refresh(UUID companyId, boolean allowWholeCompany) {
        return Objects.requireNonNull(transaction.execute(status -> locked(companyId, Outcome.BUSY, () -> {
            List<Change> changes = repository.changes(List.of(companyId));
            boolean built = !repository.builtCompanies(List.of(companyId)).isEmpty();
            if (!built || changes.stream().anyMatch(Change::wholeCompany)) {
                if (!allowWholeCompany) {
                    return Outcome.SKIPPED;
                }
                repository.rebuildCompany(companyId, LocalDateTime.now(clock));
            } else {
                changes.stream().map(change -> YearMonth.from(change.period())).distinct()
                        .forEach(month -> repository.rebuild(companyId, month, month));
            }
            repository.deleteChanges(changes.stream().map(Change::id).toList());
            return Outcome.CURRENT;
        })));
    }

    /**
     * Rebuilds every month of the company whatever is pending (the nightly reconciliation).
     *
     * @return {@code null} when the company's lock was busy; {@code true} when the summary differed from the notes
     *         without any pending change (something wrote the notes without being tracked)
     */
    public Boolean rebuildCompany(UUID companyId) {
        return transaction.execute(status -> locked(companyId, null, () -> {
            List<Change> changes = repository.changes(List.of(companyId));
            var cfopBefore = repository.cfopTotals(List.of(companyId), FIRST, LAST);
            var totalsBefore = repository.totals(List.of(companyId), FIRST, LAST);
            repository.rebuildCompany(companyId, LocalDateTime.now(clock));
            repository.deleteChanges(changes.stream().map(Change::id).toList());
            return changes.isEmpty() && (!sameRows(cfopBefore, repository.cfopTotals(List.of(companyId), FIRST, LAST))
                    || !sameRows(totalsBefore, repository.totals(List.of(companyId), FIRST, LAST)));
        }));
    }

    private static <T> boolean sameRows(List<T> before, List<T> after) {
        return before.size() == after.size() && new HashSet<>(before).equals(new HashSet<>(after));
    }

    /** Runs {@code work} holding the company's named lock (released when the transaction ends); {@code busy} if not got. */
    private <T> T locked(UUID companyId, T busy, Supplier<T> work) {
        String name = NamedLocks.name(LOCK_PREFIX, companyId.toString());
        NamedLocks.Held lock = NamedLocks.untilTransactionEnds(() -> repository.getLock(name, lockSeconds), () -> release(name));
        if (lock == null) {
            log.info("assessment.summary.busy company={}", companyId);
            return busy;
        }
        try (NamedLocks.Held held = lock) {
            return work.get();
        }
    }

    private void release(String name) {
        try {
            repository.releaseLock(name);
        } catch (RuntimeException e) {
            log.warn("assessment.summary.lock.release.failed {}", e.getClass().getSimpleName());
        }
    }
}
