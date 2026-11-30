package db.migration;

/**
 * Resumo mensal da Apuração (perf/apuracao-resumo-mensal), 1 de 4: per company, month, direction and CFOP, the sum of
 * the item values of the non-canceled, non-deleted NF-e/NFC-e - what {@code sumByCompanyMonthAndCfop} computed from 13
 * months of notes on each request. {@code period} is the first day of the month of the issue date; an item without
 * CFOP is stored with {@code cfop = ''}.
 *
 * <p>New, empty and small (a few thousand rows per company at most); nothing on {@code fiscal_documents} is touched.
 * It is filled by the application after the deploy ({@code MonthlySummaryMaintenance}), company by company; until a
 * company is built the Apuração reads it from the notes, as before. An old version of the application running
 * alongside ignores the table.
 */
public class V91_21__AssessmentMonthCfopTotals extends TableMigration {

    public V91_21__AssessmentMonthCfopTotals() {
        super("assessment_month_cfop_totals");
        lockWaitSeconds(5);

        column("company_id", "varchar(36) not null");
        column("period", "date not null");
        column("direction", "varchar(10) not null");
        column("cfop", "varchar(10) not null");
        column("item_amount", "decimal(25,2) not null");
        primaryKey("company_id", "period", "direction", "cfop");
    }
}
