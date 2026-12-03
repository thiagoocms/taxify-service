package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.domain.capture.cte.CteNsu;
import br.com.cshub.taxify.domain.capture.cte.CteRunCounters;
import br.com.cshub.taxify.domain.capture.cte.SefazCteDistControl;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * {@code sefaz_cte_dist_control} (CTD-RN-04, 11, 17): plain SQL, every write conditional so two instances never call
 * SEFAZ for the same company at once nor move its NSU twice. Instants in UTC. The reservation and the end of a run are
 * written on their own (auto-commit, seen by the other instance at once); the NSU advance of a batch runs inside the
 * transaction that stores the batch (the caller's), so a rollback leaves the NSU where it was.
 */
@Repository
public class SefazCteDistControlRepository {

    private static final String COLUMNS = "id, company_id, ult_nsu, max_nsu, next_query_at, lease_owner, lease_until, last_run_at,"
            + " last_status, last_new_documents, last_known_documents, last_events, last_unsupported, last_not_participant,"
            + " last_parse_errors, last_nsu_jumped";

    private final NamedParameterJdbcTemplate jdbc;

    public SefazCteDistControlRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    /** The company's row, created the first time without touching one that exists (the unique key lets one through). */
    public void ensure(UUID companyId, Instant now) {
        jdbc.update("INSERT INTO sefaz_cte_dist_control (id, company_id, ult_nsu, last_nsu_jumped, deleted, created_by,"
                        + " created_date) VALUES (:id, :company, :zero, 0, 0, 'system', :now)"
                        + " ON DUPLICATE KEY UPDATE company_id = company_id",
                params().addValue("id", UUID.randomUUID().toString()).addValue("company", companyId.toString())
                        .addValue("zero", CteNsu.ZERO.text()).addValue("now", utc(now)));
    }

    public Optional<SefazCteDistControl> find(UUID companyId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM sefaz_cte_dist_control WHERE company_id = :company AND deleted = 0",
                params().addValue("company", companyId.toString()), MAPPER).stream().findFirst();
    }

    /** The rows of the given companies (one query - the scheduler's order). */
    public List<SefazCteDistControl> findByCompanies(Collection<UUID> companyIds) {
        if (companyIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query("SELECT " + COLUMNS + " FROM sefaz_cte_dist_control WHERE company_id IN (:ids) AND deleted = 0",
                params().addValue("ids", companyIds.stream().map(UUID::toString).toList()), MAPPER);
    }

    /**
     * CTD-RN-17: 1 = this run holds the company until {@code until}; 0 = another run holds it, or SEFAZ's wait is still
     * on (CTD-RN-07) - either way, no call.
     */
    public int reserve(UUID companyId, String owner, Instant now, Instant until) {
        return jdbc.update("UPDATE sefaz_cte_dist_control SET lease_owner = :owner, lease_until = :until"
                        + " WHERE company_id = :company AND deleted = 0 AND (lease_until IS NULL OR lease_until < :now)"
                        + " AND (next_query_at IS NULL OR next_query_at <= :now)",
                params().addValue("company", companyId.toString()).addValue("owner", owner).addValue("now", utc(now))
                        .addValue("until", utc(until)));
    }

    /**
     * CTD-RN-11: the NSU after a batch, in the caller's transaction - only while the NSU is still the one read and this
     * run still holds the company; the reservation is renewed up to {@code leaseUntil}, so a long run keeps it. 0 = the
     * caller rolls the batch back.
     */
    public int advance(UUID companyId, String owner, CteNsu expected, CteNsu ultNsu, CteNsu maxNsu, Instant now,
                       Instant leaseUntil) {
        return jdbc.update("UPDATE sefaz_cte_dist_control SET ult_nsu = :ult, max_nsu = COALESCE(:max, max_nsu),"
                        + " lease_until = :until, last_modified_by = 'system', last_modified_date = :now"
                        + " WHERE company_id = :company AND ult_nsu = :expected AND lease_owner = :owner",
                params().addValue("company", companyId.toString()).addValue("owner", owner)
                        .addValue("expected", expected.text()).addValue("ult", ultNsu.text())
                        .addValue("max", maxNsu == null ? null : maxNsu.text()).addValue("now", utc(now))
                        .addValue("until", utc(leaseUntil)));
    }

    /**
     * CTD-RN-17, 20: the end of the run - counters, status, SEFAZ's wait ({@code nextQueryAt} null keeps the one there)
     * and the reservation given back, only while this run still holds it. Auto-commit.
     */
    public int finish(UUID companyId, String owner, SefazCteDistControl.Status status, CteRunCounters counters,
                      Instant nextQueryAt, Instant now) {
        return jdbc.update("UPDATE sefaz_cte_dist_control SET last_run_at = :now, last_status = :status,"
                        + " last_new_documents = :new, last_known_documents = :known, last_events = :events,"
                        + " last_unsupported = :unsupported, last_not_participant = :notParticipant,"
                        + " last_parse_errors = :parseErrors, last_nsu_jumped = :jumped,"
                        + " next_query_at = COALESCE(:next, next_query_at), lease_owner = NULL, lease_until = NULL,"
                        + " last_modified_by = 'system', last_modified_date = :now"
                        + " WHERE company_id = :company AND lease_owner = :owner",
                params().addValue("company", companyId.toString()).addValue("owner", owner).addValue("now", utc(now))
                        .addValue("status", status.name()).addValue("new", counters.newDocuments())
                        .addValue("known", counters.knownDocuments()).addValue("events", counters.events())
                        .addValue("unsupported", counters.unsupported()).addValue("notParticipant", counters.notParticipant())
                        .addValue("parseErrors", counters.parseErrors()).addValue("jumped", counters.nsuJumped())
                        .addValue("next", utc(nextQueryAt)));
    }

    /** SNA-RN-04: a reservation no run used, given back - only while {@code owner} still holds it. Auto-commit. */
    public int release(UUID companyId, String owner) {
        return jdbc.update("UPDATE sefaz_cte_dist_control SET lease_owner = NULL, lease_until = NULL"
                        + " WHERE company_id = :company AND lease_owner = :owner",
                params().addValue("company", companyId.toString()).addValue("owner", owner));
    }

    private static MapSqlParameterSource params() {
        return new MapSqlParameterSource();
    }

    static Timestamp utc(Instant instant) {
        return instant == null ? null : Timestamp.valueOf(LocalDateTime.ofInstant(instant, ZoneOffset.UTC));
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toLocalDateTime().toInstant(ZoneOffset.UTC);
    }

    private static Integer intOrNull(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static final RowMapper<SefazCteDistControl> MAPPER = (rs, i) -> new SefazCteDistControl(rs.getString("id"),
            UUID.fromString(rs.getString("company_id")), CteNsu.parseOrZero(rs.getString("ult_nsu")),
            CteNsu.parse(rs.getString("max_nsu")), instant(rs, "next_query_at"), rs.getString("lease_owner"),
            instant(rs, "lease_until"), instant(rs, "last_run_at"), SefazCteDistControl.Status.parse(rs.getString("last_status")),
            intOrNull(rs, "last_new_documents"), intOrNull(rs, "last_known_documents"), intOrNull(rs, "last_events"),
            intOrNull(rs, "last_unsupported"), intOrNull(rs, "last_not_participant"), intOrNull(rs, "last_parse_errors"),
            rs.getBoolean("last_nsu_jumped"));
}
