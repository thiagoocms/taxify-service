package db.migration;

/**
 * Fechamento do mês, F1 (spec 2026-11-30-fechamento-mes-etapas-4-a-6, FM-RN-01): the global catalog of fiscal
 * obligations, one row per (code, version). A new version of a confirmed obligation is a new row ({@code DRAFT}); the
 * older one keeps its {@code valid_to}. No seed: the platform registers every obligation as {@code DRAFT} and only a
 * {@code CONFIRMED} one reaches the firms (the deadline rule and its source are data, never code).
 *
 * <p>New and empty - the previous version of the application, running alongside, doesn't know it.
 */
public class V91_27__ObligationTypes extends TableMigration {

    public V91_27__ObligationTypes() {
        super("obligation_types");
        lockWaitSeconds(5);

        column("id", "varchar(36) not null");
        column("code", "varchar(40) not null");
        column("version", "int not null");
        column("name", "varchar(120) not null");
        column("kind", "varchar(15) not null");
        column("periodicity", "varchar(15) not null");
        column("annual_month", "int");
        column("due_rule", "varchar(25) not null");
        column("due_day", "int");
        column("due_month_offset", "int not null default 1");
        column("non_business_day_rule", "varchar(15) not null");
        column("regimes", "varchar(200)");
        column("uf", "varchar(2)");
        column("city_code", "varchar(7)");
        column("requires_state_registration_uf", "varchar(2)");
        column("default_mode", "varchar(10) not null");
        column("revenue_code", "varchar(20)");
        column("source_reference", "varchar(500) not null");
        column("source_url", "varchar(500)");
        column("valid_from", "date not null");
        column("valid_to", "date");
        column("status", "varchar(15) not null");
        column("confirmed_by", "varchar(50)");
        column("confirmed_at", "datetime(6)");
        column("deleted", "bit not null default 0");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        unique("uk_obligation_types_code_version", "code", "version");
        index("idx_obligation_types_status_valid_from", "status", "valid_from");
    }
}
