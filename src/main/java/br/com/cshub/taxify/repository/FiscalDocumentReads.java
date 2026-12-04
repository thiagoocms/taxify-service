package br.com.cshub.taxify.repository;

import org.springframework.beans.factory.annotation.Value;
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
 *     <li>{@link #jdbc}: a template with a statement timeout ({@code TAXIFY_CAPTURE_PANEL_QUERY_TIMEOUT_SECONDS},
 *     default 15) - the driver cancels the statement, so a slow read never holds the database.</li>
 * </ul>
 */
@Component
public class FiscalDocumentReads {

    /** Companies per statement: 40 x 4 types = 160 ranges, below the default eq_range_index_dive_limit of 200. */
    public static final int COMPANY_BATCH = 40;
    private static final Pattern INDEX_NAME = Pattern.compile("[a-z0-9_]{1,64}");
    private static final Duration MISSING_RECHECK = Duration.ofMinutes(10);

    private final JdbcTemplate plain;
    private final NamedParameterJdbcTemplate timed;
    private final Clock clock;
    /** index name -> when it was found missing (looked up again after {@link #MISSING_RECHECK}). */
    private final Map<String, Instant> missingSince = new ConcurrentHashMap<>();
    private final Map<String, Boolean> present = new ConcurrentHashMap<>();

    public FiscalDocumentReads(DataSource dataSource, Clock clock,
                               @Value("${taxify.capture-panel.query-timeout-seconds:15}") int timeoutSeconds) {
        this.plain = new JdbcTemplate(dataSource);
        JdbcTemplate withTimeout = new JdbcTemplate(dataSource);
        withTimeout.setQueryTimeout(Math.max(1, timeoutSeconds));
        this.timed = new NamedParameterJdbcTemplate(withTimeout);
        this.clock = clock;
    }

    /** The template with the statement timeout, for the grouped reads of the panel and the coverage. */
    public NamedParameterJdbcTemplate jdbc() {
        return timed;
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
