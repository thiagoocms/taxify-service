package br.com.cshub.taxify.repository;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.UUID;

/**
 * SNA-RN-06: the reservation of one company between instances in {@code sefaz_dist_control} (NF-e of the SEFAZ) and
 * {@code nfse_adn_control} (ADN), the same as the CT-e's ({@link SefazCteDistControlRepository#reserve}): a conditional
 * UPDATE lets one run through ({@code lease_until IS NULL OR lease_until < now}). Only the lease columns are written
 * here, never the NSU nor the run's fields (those stay with the JPA entity, which does not map the lease). Plain SQL in
 * auto-commit, so the other instance sees the reservation at once; instants in UTC. The table name comes only from the
 * closed {@link Table} enum, never from input.
 */
@Repository
public class CaptureLeaseRepository {

    /** The control tables that carry a lease, with the NSU a new row starts from. */
    public enum Table {
        SEFAZ_NFE("sefaz_dist_control", "company_id", "000000000000000"),
        ADN("nfse_adn_control", "company_id", 0L),
        /** Spec 2026-12-04 (PES-RN-22): the read of the firm's linked list in the e-Fisco; keyed by the firm, no NSU. */
        STATE_PORTAL_LINKED("state_portal_linked_sync", "accounting_firm_id", null);

        private final String name;
        private final String key;
        private final Object initialNsu;

        Table(String name, String key, Object initialNsu) {
            this.name = name;
            this.key = key;
            this.initialNsu = initialNsu;
        }

        public String tableName() {
            return name;
        }
    }

    private final NamedParameterJdbcTemplate jdbc;

    public CaptureLeaseRepository(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    /** The company's row, created the first time without touching one that exists (the unique key lets one through). */
    public void ensure(Table table, UUID companyId, Instant now) {
        if (table.initialNsu == null) {
            jdbc.update("INSERT INTO " + table.name + " (" + table.key + ") VALUES (:company)"
                    + " ON DUPLICATE KEY UPDATE " + table.key + " = " + table.key, params(companyId));
            return;
        }
        jdbc.update("INSERT INTO " + table.name + " (id, company_id, ult_nsu, deleted, created_by, created_date)"
                        + " VALUES (:id, :company, :nsu, 0, 'system', :now) ON DUPLICATE KEY UPDATE company_id = company_id",
                params(companyId).addValue("id", UUID.randomUUID().toString()).addValue("nsu", table.initialNsu)
                        .addValue("now", SefazCteDistControlRepository.utc(now)));
    }

    /** @return true = this run holds the company until {@code until}; false = another run holds it */
    public boolean reserve(Table table, UUID companyId, String owner, Instant now, Instant until) {
        return jdbc.update("UPDATE " + table.name + " SET lease_owner = :owner, lease_until = :until"
                        + " WHERE " + table.key + " = :company AND (lease_until IS NULL OR lease_until < :now)",
                params(companyId).addValue("owner", owner).addValue("now", SefazCteDistControlRepository.utc(now))
                        .addValue("until", SefazCteDistControlRepository.utc(until))) == 1;
    }

    /** After each stored batch: @return false = the reservation was lost (another run took the company) */
    public boolean renew(Table table, UUID companyId, String owner, Instant until) {
        return jdbc.update("UPDATE " + table.name + " SET lease_until = :until WHERE " + table.key + " = :company"
                        + " AND lease_owner = :owner",
                params(companyId).addValue("owner", owner).addValue("until", SefazCteDistControlRepository.utc(until))) == 1;
    }

    /** The end of the run (success, error or exception): gives the company back, only while this run holds it. */
    public void release(Table table, UUID companyId, String owner) {
        jdbc.update("UPDATE " + table.name + " SET lease_owner = NULL, lease_until = NULL WHERE " + table.key + " = :company"
                + " AND lease_owner = :owner", params(companyId).addValue("owner", owner));
    }

    private static MapSqlParameterSource params(UUID companyId) {
        return new MapSqlParameterSource().addValue("company", companyId.toString());
    }
}
