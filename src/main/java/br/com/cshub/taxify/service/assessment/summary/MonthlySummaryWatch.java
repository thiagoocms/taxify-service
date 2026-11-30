package br.com.cshub.taxify.service.assessment.summary;

import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository.CompanyMonth;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Guards the summary against writes nobody tracked - an older image running after a rollback (the SIEG/NSU capture
 * keeps storing notes without recording their months), or the application down while something else wrote.
 *
 * <p>While this version runs it beats every minute ({@code assessment_summary_state}). On the way up, before the
 * summary is read ({@link #verified()} is {@code false} until then and {@link MonthlySummaryFigures} reads every company
 * from the notes), every built company with a note written since the last beat - minus a margin - gets a whole-company
 * change: it is read from the notes until the routine rebuilds it. No beat yet with companies built = all of them.
 *
 * <p>The comparison uses the notes' audit date ({@code last_modified_date}, set on insert and update by Spring Data's
 * auditing with the JVM's clock - so the beat uses the same clock, {@link Clock#systemDefaultZone()}); index
 * {@code idx_fd_last_modified_company}. A note hard-deleted or an item changed alone by an untracked writer is not seen
 * here: that is the runbook's procedure (docs/runbooks/resumo-mensal-apuracao.md) and the nightly check.
 */
@Component
public class MonthlySummaryWatch {

    private static final Logger log = LoggerFactory.getLogger(MonthlySummaryWatch.class);
    /** Clock skew and transactions still committing around the last beat. */
    static final int MARGIN_MINUTES = 10;

    private final AssessmentMonthlySummaryRepository repository;
    private final boolean enabled;
    /** The clock of the audit dates (Spring Data's CurrentDateTimeProvider: the JVM's default zone). */
    private final Clock auditClock;
    private volatile boolean verified;

    @Autowired
    public MonthlySummaryWatch(AssessmentMonthlySummaryRepository repository,
                               @Value("${taxify.assessment-summary.enabled:true}") boolean enabled) {
        this(repository, enabled, Clock.systemDefaultZone());
    }

    MonthlySummaryWatch(AssessmentMonthlySummaryRepository repository, boolean enabled, Clock auditClock) {
        this.repository = repository;
        this.enabled = enabled;
        this.auditClock = auditClock;
    }

    /** {@code true} once the writes since the last beat were checked: from then on the summary may be read. */
    public boolean verified() {
        return verified;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (enabled) {
            Thread.ofVirtual().name("assessment-summary-watch").start(this::verifyQuietly);
        }
    }

    /** The beat - or, while the check on the way up hasn't succeeded, another try of it. */
    @Scheduled(initialDelayString = "${taxify.assessment-summary.heartbeat-ms:60000}",
            fixedDelayString = "${taxify.assessment-summary.heartbeat-ms:60000}")
    public void beat() {
        if (!enabled) {
            return;
        }
        if (!verified) {
            verifyQuietly();
            return;
        }
        try {
            repository.heartbeat(LocalDateTime.now(auditClock));
        } catch (RuntimeException e) {
            log.warn("assessment.summary.heartbeat.failed {}", e.getClass().getSimpleName());
        }
    }

    /** The check on the way up; returns how many companies were put to rebuild in full. */
    public synchronized int verifyNow() {
        LocalDateTime now = LocalDateTime.now(auditClock);
        Optional<LocalDateTime> last = repository.lastHeartbeat();
        List<UUID> companies = last.isPresent()
                ? repository.builtCompaniesWrittenSince(last.get().minusMinutes(MARGIN_MINUTES))
                : repository.allBuiltCompanies();
        repository.recordChanges(companies.stream()
                .map(id -> new CompanyMonth(id, AssessmentMonthlySummaryRepository.FULL_PERIOD)).toList(), now);
        repository.heartbeat(now);
        verified = true;
        log.info("assessment.summary.verified companies={} sinceBeat={}", companies.size(), last.isPresent());
        return companies.size();
    }

    private void verifyQuietly() {
        try {
            verifyNow();
        } catch (RuntimeException e) {
            log.warn("assessment.summary.verify.failed {}", e.getClass().getSimpleName());
        }
    }
}
