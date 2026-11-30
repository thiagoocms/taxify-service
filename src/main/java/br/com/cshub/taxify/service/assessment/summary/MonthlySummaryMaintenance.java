package br.com.cshub.taxify.service.assessment.summary;

import br.com.cshub.taxify.common.InListChunks;
import br.com.cshub.taxify.enumerated.FiscalDirection;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository.Change;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository.CompanyMonth;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository.DocumentCounts;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository.TotalsRow;
import br.com.cshub.taxify.service.assessment.summary.MonthlySummaryRefresher.Outcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * Keeps the monthly summary built, off the requests:
 * <ul>
 *   <li>{@link #applyPending()} (every {@code maintenance-delay-ms}): the companies never built - every company on the
 *       first run after the deploy (the backfill: one company at a time, each an {@code INSERT ... SELECT} of its own
 *       notes, nothing in the application's memory) - and the ones with pending changes;</li>
 *   <li>{@link #reconcile()} (nightly): a cheap check, not a rebuild - for the last {@code reconcile-months} months, the
 *       notes' counts per company, month and direction (from the covering index of {@code fiscal_documents}, no row
 *       read) against the summary's, in one snapshot; a month that differs <b>with no pending change in that same
 *       snapshot</b> is a real drift (something wrote the notes without being tracked) and gets a change - only that
 *       month is rebuilt, by the next pass. A note written meanwhile commits with its change, so it never looks like
 *       drift.</li>
 * </ul>
 * On a virtual thread, one run at a time per instance; two instances are safe (each company is rebuilt under its
 * named lock). The failure of one company doesn't stop the others. Logs carry only counts and ids.
 */
@Component
public class MonthlySummaryMaintenance {

    private static final Logger log = LoggerFactory.getLogger(MonthlySummaryMaintenance.class);

    private final AssessmentMonthlySummaryRepository repository;
    private final MonthlySummaryRefresher refresher;
    private final TransactionTemplate snapshot;
    private final Clock clock;
    private final boolean enabled;
    private final boolean reconcileEnabled;
    private final int batch;
    private final int reconcileMonths;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public MonthlySummaryMaintenance(AssessmentMonthlySummaryRepository repository, MonthlySummaryRefresher refresher,
                                     PlatformTransactionManager transactionManager, Clock clock,
                                     @Value("${taxify.assessment-summary.maintenance-enabled:true}") boolean enabled,
                                     @Value("${taxify.assessment-summary.reconcile-enabled:true}") boolean reconcileEnabled,
                                     @Value("${taxify.assessment-summary.batch:500}") int batch,
                                     @Value("${taxify.assessment-summary.reconcile-months:3}") int reconcileMonths) {
        this.repository = repository;
        this.refresher = refresher;
        this.clock = clock;
        this.enabled = enabled;
        this.reconcileEnabled = reconcileEnabled;
        this.batch = batch;
        this.reconcileMonths = reconcileMonths;
        this.snapshot = new TransactionTemplate(transactionManager);
        this.snapshot.setReadOnly(true);
    }

    @Scheduled(initialDelayString = "${taxify.assessment-summary.initial-delay-ms:30000}",
            fixedDelayString = "${taxify.assessment-summary.maintenance-delay-ms:60000}")
    public void applyPending() {
        if (enabled) {
            runAlone("assessment-summary", this::applyPendingNow);
        }
    }

    @Scheduled(cron = "${taxify.assessment-summary.reconcile-cron:0 40 3 * * *}", zone = "America/Recife")
    public void reconcile() {
        if (enabled && reconcileEnabled) {
            runAlone("assessment-summary-reconcile", this::reconcileNow);
        }
    }

    /** One pass over the pending companies; returns how many were brought up to date. */
    public int applyPendingNow() {
        List<UUID> companies = repository.companiesToRefresh(batch);
        int current = 0;
        int failed = 0;
        for (UUID companyId : companies) {
            try {
                if (refresher.refresh(companyId, true) == Outcome.CURRENT) {
                    current++;
                }
            } catch (RuntimeException e) {
                failed++;
                log.warn("assessment.summary.refresh.failed company={} {}", companyId, e.getClass().getSimpleName());
            }
        }
        if (!companies.isEmpty()) {
            log.info("assessment.summary.refreshed companies={} current={} failed={}", companies.size(), current, failed);
        }
        return current;
    }

    /** The nightly check; returns how many (company, month) differed from the notes and were put to rebuild. */
    public int reconcileNow() {
        YearMonth last = YearMonth.now(clock);
        YearMonth first = last.minusMonths(reconcileMonths - 1L);
        List<UUID> companies = repository.allBuiltCompanies();
        int drifted = 0;
        int failed = 0;
        for (int from = 0; from < companies.size(); from += InListChunks.SIZE) {
            List<UUID> slice = companies.subList(from, Math.min(from + InListChunks.SIZE, companies.size()));
            try {
                Set<CompanyMonth> drift = Objects.requireNonNull(snapshot.execute(status -> drift(slice, first, last)));
                drift.forEach(change -> log.warn("assessment.summary.drift company={} month={}", change.companyId(),
                        YearMonth.from(change.period())));
                repository.recordChanges(drift, LocalDateTime.now(clock));
                drifted += drift.size();
            } catch (RuntimeException e) {
                failed++;
                log.warn("assessment.summary.reconcile.failed {}", e.getClass().getSimpleName());
            }
        }
        log.info("assessment.summary.reconciled companies={} months={} drifted={} failedSlices={}", companies.size(),
                reconcileMonths, drifted, failed);
        return drifted;
    }

    private record Key(UUID companyId, YearMonth month, FiscalDirection direction) {
    }

    private record Counts(long goods, long nfce, long pendingReviews) {
    }

    /** In one snapshot: the months whose counts differ, of the companies without any pending change. */
    private Set<CompanyMonth> drift(List<UUID> companies, YearMonth first, YearMonth last) {
        Set<UUID> pending = repository.changes(companies).stream().map(Change::companyId).collect(Collectors.toSet());
        Map<Key, Counts> summary = new HashMap<>();
        for (TotalsRow row : repository.totals(companies, first, last)) {
            if (row.goodsDocuments() > 0) {
                summary.put(new Key(row.companyId(), row.month(), row.direction()),
                        new Counts(row.goodsDocuments(), row.nfceDocuments(), row.pendingReviews()));
            }
        }
        Map<Key, Counts> notes = new HashMap<>();
        for (DocumentCounts row : repository.documentCounts(companies, first, last)) {
            notes.put(new Key(row.companyId(), row.month(), row.direction()),
                    new Counts(row.goodsDocuments(), row.nfceDocuments(), row.pendingReviews()));
        }
        Set<Key> keys = new HashSet<>(summary.keySet());
        keys.addAll(notes.keySet());
        return keys.stream()
                .filter(key -> !pending.contains(key.companyId()) && !Objects.equals(summary.get(key), notes.get(key)))
                .map(key -> new CompanyMonth(key.companyId(), key.month().atDay(1)))
                .collect(Collectors.toSet());
    }

    private void runAlone(String name, Runnable work) {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        Thread.ofVirtual().name(name).start(() -> {
            try {
                work.run();
            } catch (RuntimeException e) {
                log.warn("{} failed {}", name, e.getClass().getSimpleName());
            } finally {
                running.set(false);
            }
        });
    }
}
