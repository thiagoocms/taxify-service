package br.com.cshub.taxify.repository;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The firms a PRIVATE plan is offered to (platform_plan_firms, CC-RN-01). Plain JDBC on the transaction's connection:
 * a two-column table with no entity of its own. Ids go as text (the columns are varchar(36)).
 */
@Repository
public class PlatformPlanFirmRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public PlatformPlanFirmRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    public List<UUID> firmsOf(UUID planId) {
        return jdbc.query("SELECT accounting_firm_id FROM platform_plan_firms WHERE platform_plan_id = :plan"
                        + " ORDER BY accounting_firm_id", new MapSqlParameterSource("plan", planId.toString()),
                (rs, i) -> UUID.fromString(rs.getString(1)));
    }

    /** The plans offered privately to this firm. */
    public Set<UUID> plansOf(UUID firmId) {
        return Set.copyOf(jdbc.query("SELECT platform_plan_id FROM platform_plan_firms WHERE accounting_firm_id = :firm",
                new MapSqlParameterSource("firm", firmId.toString()), (rs, i) -> UUID.fromString(rs.getString(1))));
    }

    /** How many firms each plan is offered to, in one query; plans without any are absent. */
    public Map<UUID, Integer> countByPlan(Collection<UUID> planIds) {
        Map<UUID, Integer> counts = new HashMap<>();
        if (planIds.isEmpty()) {
            return counts;
        }
        jdbc.query("SELECT platform_plan_id, COUNT(*) FROM platform_plan_firms WHERE platform_plan_id IN (:plans)"
                        + " GROUP BY platform_plan_id",
                new MapSqlParameterSource("plans", planIds.stream().map(UUID::toString).toList()),
                rs -> {
                    counts.put(UUID.fromString(rs.getString(1)), rs.getInt(2));
                });
        return counts;
    }

    /** Replaces the whole list (the caller holds the plan's lock). */
    public void replace(UUID planId, Collection<UUID> firmIds) {
        jdbc.update("DELETE FROM platform_plan_firms WHERE platform_plan_id = :plan",
                new MapSqlParameterSource("plan", planId.toString()));
        if (firmIds.isEmpty()) {
            return;
        }
        SqlParameterSource[] rows = firmIds.stream()
                .map(firmId -> new MapSqlParameterSource().addValue("plan", planId.toString()).addValue("firm", firmId.toString()))
                .toArray(SqlParameterSource[]::new);
        jdbc.batchUpdate("INSERT INTO platform_plan_firms (platform_plan_id, accounting_firm_id) VALUES (:plan, :firm)", rows);
    }
}
