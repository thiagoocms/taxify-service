package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.enumerated.CertificateImportResult;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The batch's counters, changed only by an incremental {@code UPDATE ... SET x = x + ?} (CI-RN-17, 6.3): two blocks of
 * the same batch - even on two instances - add up, and none overwrites the other. The column names come from the
 * {@link CertificateImportResult} enum, never from the request.
 */
@Repository
public class CertificateImportBatchCounters {

    private final JdbcTemplate jdbc;

    public CertificateImportBatchCounters(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Adds one request's results to the batch; {@code BATCH_LIMIT} items are not "processed". */
    @Transactional
    public void add(UUID batchId, Map<CertificateImportResult, Integer> counts) {
        StringBuilder sql = new StringBuilder("UPDATE certificate_import_batches SET processed_files = processed_files + ?");
        List<Object> args = new ArrayList<>();
        int processed = counts.entrySet().stream().filter(e -> e.getKey() != CertificateImportResult.BATCH_LIMIT)
                .mapToInt(Map.Entry::getValue).sum();
        args.add(processed);
        counts.forEach((result, count) -> {
            if (count > 0) {
                sql.append(", ").append(result.column()).append(" = ").append(result.column()).append(" + ?");
                args.add(count);
            }
        });
        sql.append(" WHERE id = ?");
        args.add(batchId.toString());
        jdbc.update(sql.toString(), args.toArray());
    }
}
