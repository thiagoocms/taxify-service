package br.com.cshub.taxify.service.assessment.summary;

import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository;
import br.com.cshub.taxify.service.assessment.summary.MonthlySummaryRefresher.Outcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps the monthly summary built, off the requests:
 * <ul>
 *   <li>{@link #applyPending()} (every {@code maintenance-delay-ms}): the companies never built - every company on the
 *       first run after the deploy (the backfill: one company at a time, each an {@code INSERT ... SELECT} of its own
 *       notes, nothing in the application's memory) - and the ones with pending changes;</li>
 *   <li>{@link #reconcile()} (nightly): every built company rebuilt from its notes - the safety net for writes that
 *       bypass the change tracking (SQL run by hand); a company that differed is counted in the log.</li>
 * </ul>
 * On a virtual thread, one run at a time per instance; two instances are safe (each company is rebuilt under its
 * named lock). The failure of one company doesn't stop the others. Logs carry only counts and ids.
 */
@Component
public class MonthlySummaryMaintenance {

    private static final Logger log = LoggerFactory.getLogger(MonthlySummaryMaintenance.class);

    private final AssessmentMonthlySummaryRepository repository;
    private final MonthlySummaryRefresher refresher;
    private final boolean enabled;
    private final boolean reconcileEnabled;
    private final int batch;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public MonthlySummaryMaintenance(AssessmentMonthlySummaryRepository repository, MonthlySummaryRefresher refresher,
                                     @Value("${taxify.assessment-summary.maintenance-enabled:true}") boolean enabled,
                                     @Value("${taxify.assessment-summary.reconcile-enabled:true}") boolean reconcileEnabled,
                                     @Value("${taxify.assessment-summary.batch:500}") int batch) {
        this.repository = repository;
        this.refresher = refresher;
        this.enabled = enabled;
        this.reconcileEnabled = reconcileEnabled;
        this.batch = batch;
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

    /** Every built company rebuilt; returns how many differed from their notes. */
    public int reconcileNow() {
        int differed = 0;
        int busy = 0;
        int failed = 0;
        List<UUID> companies = repository.allBuiltCompanies();
        for (UUID companyId : companies) {
            try {
                Boolean drift = refresher.rebuildCompany(companyId);
                if (drift == null) {
                    busy++;
                } else if (drift) {
                    differed++;
                    log.warn("assessment.summary.drift company={}", companyId);
                }
            } catch (RuntimeException e) {
                failed++;
                log.warn("assessment.summary.reconcile.failed company={} {}", companyId, e.getClass().getSimpleName());
            }
        }
        log.info("assessment.summary.reconciled companies={} differed={} busy={} failed={}", companies.size(), differed, busy, failed);
        return differed;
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
