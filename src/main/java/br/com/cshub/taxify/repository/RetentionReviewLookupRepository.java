package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.InListChunks;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * The "conferida" marks of the retentions shown on the screen, read by the exact pairs (company, natural key) on
 * {@code uk_retention_reviews_company_key}: {@code (company_id, natural_key) IN ((?, ?), ...)} is one range per pair.
 * The derived {@code company_id IN (...) AND natural_key IN (...)} it replaces asks the optimizer for every company x
 * every key (306 x thousands of ranges): past {@code range_optimizer_max_mem_size} it gave up and read the whole table,
 * every firm and every month. Plain SQL in the caller's transaction.
 */
@Repository
public class RetentionReviewLookupRepository {

    /** One mark: who checked the retention and when. */
    public record Mark(UUID companyId, String naturalKey, String reviewedBy, LocalDateTime reviewedAt) {
    }

    /** One retention of the screen: the company and its natural key. */
    public record Pair(UUID companyId, String naturalKey) {
    }

    private final JdbcTemplate jdbc;

    public RetentionReviewLookupRepository(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    /** The marks of the pairs (a pair without a mark is not in the answer), in slices of {@link InListChunks#KEY_SIZE}. */
    public List<Mark> findMarks(Collection<Pair> pairs) {
        if (pairs.isEmpty()) {
            return List.of();
        }
        return InListChunks.query(pairs, InListChunks.KEY_SIZE, this::slice);
    }

    private List<Mark> slice(List<Pair> pairs) {
        List<Object> args = new ArrayList<>(pairs.size() * 2);
        for (Pair pair : pairs) {
            args.add(pair.companyId().toString());
            args.add(pair.naturalKey());
        }
        String tuples = String.join(", ", Collections.nCopies(pairs.size(), "(?, ?)"));
        return jdbc.query("SELECT company_id, natural_key, reviewed_by, reviewed_at FROM retention_reviews"
                        + " WHERE (company_id, natural_key) IN (" + tuples + ")",
                (rs, row) -> new Mark(UUID.fromString(rs.getString(1)), rs.getString(2), rs.getString(3),
                        rs.getObject(4, LocalDateTime.class)),
                args.toArray());
    }
}
