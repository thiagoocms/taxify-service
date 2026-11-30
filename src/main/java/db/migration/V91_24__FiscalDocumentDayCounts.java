package db.migration;

/**
 * Painel da captura, completude (spec 2026-11-30, CMP-RN-12): the notes' count per company, type, role and SIEG day
 * ({@code DATE(issue_date + 3 h)}, the UTC day of SIEG's windows), of the last two months, kept by
 * {@code CaptureDocumentCountMaintenance} (off the requests) and read by the panel in O(companies) instead of counting about
 * a million index entries per request. A cache of {@code fiscal_documents}, never a source: the panel recounts live any
 * company written after the last build, and the whole table can be thrown away and rebuilt. New and empty (no backfill
 * here: the maintenance builds it company by company on its first run - no long lock in the deploy).
 */
public class V91_24__FiscalDocumentDayCounts extends TableMigration {

    public V91_24__FiscalDocumentDayCounts() {
        super("fiscal_document_day_counts");
        lockWaitSeconds(5);

        column("company_id", "varchar(36) not null");
        column("document_type", "varchar(10) not null");
        column("company_role", "varchar(12) not null");
        column("sieg_day", "date not null");
        column("total", "int not null");
        primaryKey("company_id", "sieg_day", "document_type", "company_role");
    }
}
