package db.migration;

/**
 * Importação de certificados A1 em lote (spec 2026-12-02-importacao-certificados-a1-em-lote, CI-RN-17): one row per
 * import (who, when, how many of each result) - never the CNPJ or the result of each file (P-CI-04). New and empty, so
 * safe with the previous version running along: it knows nothing about the table.
 */
public class V91_41__CertificateImportBatches extends TableMigration {

    public V91_41__CertificateImportBatches() {
        super("certificate_import_batches");
        lockWaitSeconds(5);

        column("id", "varchar(36) not null");
        column("accounting_firm_id", "varchar(36) not null");
        column("user_id", "varchar(36) not null");
        column("started_at", "datetime(6) not null");
        column("finished_at", "datetime(6)");
        column("expected_files", "int not null");
        column("processed_files", "int not null default 0");
        for (String result : new String[]{"linked", "replaced", "kept_current", "already_current", "duplicate",
                "company_not_found", "company_ambiguous", "company_inactive", "wrong_password", "invalid_file", "no_cnpj",
                "expired", "batch_limit", "error"}) {
            column(result, "int not null default 0");
        }
        column("deleted", "bit not null default 0");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        index("idx_certificate_import_batches_firm_started", "accounting_firm_id", "started_at");
        foreignKey("fk_certificate_import_batches_firm", "accounting_firm_id", "accounting_firms");
        foreignKey("fk_certificate_import_batches_user", "user_id", "users");
    }
}
