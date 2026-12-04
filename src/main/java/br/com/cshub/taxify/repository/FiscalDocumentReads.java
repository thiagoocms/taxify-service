package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.exception.ServiceUnavailableException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The guards of the grouped reads over {@code fiscal_documents} made by the capture panel, the completeness and the state
 * portal coverage (incident of 04/12: with ~500 thousand rows, an {@code IN} of 307 companies x 4 types is 1,228 ranges,
 * above {@code eq_range_index_dive_limit} = 200; the optimizer then estimates by stale statistics, picks
 * {@code uk_fiscal_documents_company_key} and reads every company's whole history - more than 90 s with a cold cache):
 * <ul>
 *     <li>{@link #batches}: the companies in groups of at most {@value #COMPANY_BATCH} (40 x 4 types = 160 ranges, below
 *     the dive limit, so the estimate is made by index dives on the right index);</li>
 *     <li>{@link #forceIndex}: the {@code FORCE INDEX} hint only when the index exists on this database (an online index
 *     whose DDL was refused never breaks the query);</li>
 *     <li>{@link #read}: one call (all its batches) with a statement timeout of
 *     {@code TAXIFY_CAPTURE_PANEL_QUERY_TIMEOUT_SECONDS} (15) each and a total of
 *     {@code TAXIFY_CAPTURE_PANEL_CALL_TIMEOUT_SECONDS} (30) - the driver cancels the statement, so a slow read never
 *     holds the database; a timeout answers 503 {@code error.capture.query.timeout} ("try again in a moment").</li>
 * </ul>
 */
@Component
public class FiscalDocumentReads {

    /** Companies per statement: 40 x 4 types = 160 ranges, below the default eq_range_index_dive_limit of 200. */
    public static final int COMPANY_BATCH = 40;
    public static final String TIMEOUT_CODE = "error.capture.query.timeout";
    private static final Pattern INDEX_NAME = Pattern.compile("[a-z0-9_]{1,64}");
    private static final Duration MISSING_RECHECK = Duration.ofMinutes(10);

    private final DataSource dataSource;
    private final JdbcTemplate plain;
    private final Clock clock;
    private final MessageService messageService;
    private final int statementSeconds;
    private final int callSeconds;
    /** index name -> when it was found missing (looked up again after {@link #MISSING_RECHECK}). */
    private final Map<String, Instant> missingSince = new ConcurrentHashMap<>();
    private final Map<String, Boolean> present = new ConcurrentHashMap<>();

    public FiscalDocumentReads(DataSource dataSource, Clock clock, MessageService messageService,
                               @Value("${taxify.capture-panel.query-timeout-seconds:15}") int statementSeconds,
                               @Value("${taxify.capture-panel.call-timeout-seconds:30}") int callSeconds) {
        this.dataSource = dataSource;
        this.plain = new JdbcTemplate(dataSource);
        this.clock = clock;
        this.messageService = messageService;
        this.statementSeconds = Math.max(1, statementSeconds);
        this.callSeconds = Math.max(this.statementSeconds, callSeconds);
    }

    /** One call's budget: each statement gets at most the statement timeout and never more than what is left of the call. */
    public final class Call {

        private final long deadlineNanos = System.nanoTime() + Duration.ofSeconds(callSeconds).toNanos();

        public NamedParameterJdbcTemplate jdbc() {
            long leftSeconds = Duration.ofNanos(deadlineNanos - System.nanoTime()).toSeconds();
            if (leftSeconds < 1) {
                throw timeout();
            }
            JdbcTemplate template = new JdbcTemplate(dataSource);
            template.setQueryTimeout((int) Math.min(statementSeconds, leftSeconds));
            return new NamedParameterJdbcTemplate(template);
        }
    }

    /** Runs one call (all its batches) under the budget; a statement cancelled by the timeout becomes the 503. */
    public <T> T read(Function<Call, T> work) {
        try {
            return work.apply(new Call());
        } catch (QueryTimeoutException e) {
            throw timeout();
        }
    }

    private ServiceUnavailableException timeout() {
        return new ServiceUnavailableException(TIMEOUT_CODE, messageService.getMessage(TIMEOUT_CODE));
    }

    public static <T> List<List<T>> batches(Collection<T> items) {
        List<T> all = new ArrayList<>(items);
        List<List<T>> result = new ArrayList<>((all.size() + COMPANY_BATCH - 1) / COMPANY_BATCH);
        for (int from = 0; from < all.size(); from += COMPANY_BATCH) {
            result.add(List.copyOf(all.subList(from, Math.min(all.size(), from + COMPANY_BATCH))));
        }
        return result;
    }

    /**
     * {@code " FORCE INDEX (name)"} when the index exists on {@code fiscal_documents}, else an empty string (looked up once;
     * a missing index is looked up again after 10 minutes, so an index created by hand is picked up without a restart).
     */
    public String forceIndex(String name) {
        if (!INDEX_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("invalid index name");
        }
        if (Boolean.TRUE.equals(present.get(name))) {
            return " FORCE INDEX (" + name + ")";
        }
        Instant missing = missingSince.get(name);
        Instant now = clock.instant();
        if (missing != null && missing.plus(MISSING_RECHECK).isAfter(now)) {
            return "";
        }
        Integer found = plain.queryForObject("SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE()"
                + " AND table_name = 'fiscal_documents' AND index_name = ?", Integer.class, name);
        if (found != null && found > 0) {
            present.put(name, Boolean.TRUE);
            missingSince.remove(name);
            return " FORCE INDEX (" + name + ")";
        }
        missingSince.put(name, now);
        return "";
    }
}
