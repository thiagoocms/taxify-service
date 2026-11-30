package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.config.CapturePanelProperties;
import br.com.cshub.taxify.repository.CaptureDocumentCountRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps {@code fiscal_document_day_counts} built, off the requests (spec 2026-11-30, CMP-RN-12; decision of the product owner:
 * the completeness may be up to about 5 minutes old, in exchange for a fast screen): every {@code completeness-counters-delay-ms}
 * (5 min) it recounts every company, one at a time, in a short transaction each - the first run is the backfill. No margin and no
 * transaction timeout are needed: a note committed late is in the next recount.
 *
 * <p>Off by default ({@code TAXIFY_CAPTURE_PANEL_COMPLETENESS_COUNTERS_ENABLED}). One run at a time per instance
 * ({@link AtomicBoolean}) and, between instances, one at a time by the named lock {@code GET_LOCK}, held on one connection until
 * the run ends. The failure of one company does not stop the others, and the state always advances (the ones that fail are kept in capture_count_stale). Logs carry
 * counts only.
 */
@Component
public class CaptureDocumentCountMaintenance {

    private static final Logger log = LoggerFactory.getLogger(CaptureDocumentCountMaintenance.class);
    static final String LOCK = "taxify-capture-doc-counts";

    private final CaptureDocumentCountRepository repository;
    private final CapturePanelProperties properties;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    /** The clock of the notes' audit dates (Spring Data's auditing: the JVM's zone). */
    private final Clock auditClock;
    private final AtomicBoolean running = new AtomicBoolean(false);

    @Autowired
    public CaptureDocumentCountMaintenance(CaptureDocumentCountRepository repository, CapturePanelProperties properties,
                                           DataSource dataSource, Clock clock) {
        this(repository, properties, dataSource, clock, Clock.systemDefaultZone());
    }

    CaptureDocumentCountMaintenance(CaptureDocumentCountRepository repository, CapturePanelProperties properties,
                                    DataSource dataSource, Clock clock, Clock auditClock) {
        this.repository = repository;
        this.properties = properties;
        this.jdbc = new JdbcTemplate(dataSource);
        this.clock = clock;
        this.auditClock = auditClock;
    }

    @Scheduled(initialDelayString = "${taxify.capture-panel.completeness-counters-delay-ms:300000}",
            fixedDelayString = "${taxify.capture-panel.completeness-counters-delay-ms:300000}")
    public void run() {
        if (!properties.isCompletenessCountersEnabled() || !running.compareAndSet(false, true)) {
            return;
        }
        try {
            runOnce();
        } catch (RuntimeException e) {
            log.warn("capture.counts.failed error={}", e.getClass().getSimpleName());
        } finally {
            running.set(false);
        }
    }

    /** One run under the named lock; {@code -1} when another instance holds it. Public for the tests. */
    public int runOnce() {
        Integer rebuilt = jdbc.execute((Connection connection) -> {
            try (var statement = connection.prepareStatement("SELECT GET_LOCK(?, 0)")) {
                statement.setString(1, LOCK);
                try (var result = statement.executeQuery()) {
                    if (!result.next() || result.getInt(1) != 1) {
                        return -1;
                    }
                }
            }
            try {
                return cycle();
            } finally {
                try (var statement = connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
                    statement.setString(1, LOCK);
                    statement.execute();
                }
            }
        });
        return rebuilt == null ? -1 : rebuilt;
    }

    private void markStaleQuietly(UUID company, LocalDateTime at) {
        try {
            repository.markStale(company, at);
        } catch (RuntimeException e) {
            log.warn("capture.counts.stale.failed company={} error={}", company, e.getClass().getSimpleName());
        }
    }

    /**
     * One full recount: every company, one at a time, each in a short transaction of its own (READ COMMITTED, no waiting for the
     * transactions that save notes). A note committed late is simply in the next run - no margin, no transaction timeout. A company that
     * fails is kept in {@code capture_count_stale} (counted live by the panel, tried again next run) and never holds the state back.
     * Returns the companies rebuilt.
     */
    int cycle() {
        long started = System.nanoTime();
        LocalDateTime now = LocalDateTime.now(auditClock);
        Set<UUID> companies = new LinkedHashSet<>(repository.allCompanies());
        companies.addAll(repository.staleCompanies());
        LocalDate from = YearMonth.from(LocalDate.now(clock)).minusMonths(1).atDay(1);
        int failures = 0;
        for (UUID company : companies) {
            try {
                repository.rebuild(company, from);
                repository.clearStale(company);
            } catch (RuntimeException e) {
                failures++;
                log.warn("capture.counts.company.failed company={} error={}", company, e.getClass().getSimpleName());
                markStaleQuietly(company, now);
            }
        }
        repository.purgeBefore(from);
        repository.saveState(now);
        log.info("capture.counts.cycle companies={} failures={} ms={}", companies.size(), failures, (System.nanoTime() - started) / 1_000_000);
        return companies.size();
    }
}
