package db.migration;

/**
 * Resumo mensal da Apuração, 2 de 4: per company, month and direction, over the non-canceled, non-deleted NF-e/NFC-e -
 * {@code goods_documents} (notes; {@code countOutboundByCompany} and {@code firstOutboundByCompany}),
 * {@code nfce_documents} (NFC-e among them; {@code nfceMonthsByCompany}), {@code pending_reviews} (inbound ones never
 * reviewed or PENDING; {@code countPendingReviewByCompany}, the closing checklist) and the IBS/CBS of the items with the group
 * ({@code ibs_cbs_documents}, {@code ibs_amount} = vIBS or vIBSUF + vIBSMun, {@code cbs_amount};
 * {@code sumIbsCbsByCompanyAndDirection}). New and empty; see V91_21.
 */
public class V91_21_1__AssessmentMonthTotals extends TableMigration {

    public V91_21_1__AssessmentMonthTotals() {
        super("assessment_month_totals");
        lockWaitSeconds(5);

        column("company_id", "varchar(36) not null");
        column("period", "date not null");
        column("direction", "varchar(10) not null");
        column("goods_documents", "int not null default 0");
        column("nfce_documents", "int not null default 0");
        column("pending_reviews", "int not null default 0");
        column("ibs_cbs_documents", "int not null default 0");
        column("ibs_amount", "decimal(25,2) not null default 0");
        column("cbs_amount", "decimal(25,2) not null default 0");
        primaryKey("company_id", "period", "direction");
    }
}
