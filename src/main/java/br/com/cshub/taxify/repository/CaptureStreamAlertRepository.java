package br.com.cshub.taxify.repository;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code capture_stream_alerts} (N2-RN-41): the unique key (stream, reason, day) is the reservation of the alert - the
 * instance whose insert goes through sends it, the other one does not. Auto-commit, each statement on its own.
 */
@Repository
public class CaptureStreamAlertRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public CaptureStreamAlertRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    /** @return true when this call reserved the alert of the day (false = it was already reserved, nothing to send) */
    public boolean reserve(String streamId, String reason, LocalDate day, Instant now) {
        return jdbc.update("INSERT IGNORE INTO capture_stream_alerts (id, stream_id, reason, alert_date, sent_at, created_by,"
                        + " created_date) VALUES (:id, :streamId, :reason, :day, :now, 'system', :now)",
                new MapSqlParameterSource().addValue("id", UUID.randomUUID().toString()).addValue("streamId", streamId)
                        .addValue("reason", reason).addValue("day", java.sql.Date.valueOf(day))
                        .addValue("now", CaptureStreamRepository.utc(now))) == 1;
    }

    /** Alerts of days before {@code before} (retention). */
    public int purgeBefore(LocalDate before) {
        return jdbc.update("DELETE FROM capture_stream_alerts WHERE alert_date < :before",
                new MapSqlParameterSource().addValue("before", java.sql.Date.valueOf(before)));
    }
}
