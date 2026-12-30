package br.com.cshub.taxify.domain.feature;

/** The keys of the features the code uses (ROM-RN-01, section 5.1 of the spec). */
public final class FeatureKeys {

    public static final String TAXIFY = "taxify";

    /** Calculadora de IBS/CBS (spec 2026-11-28); ceiling TAXIFY_IBSCBS_SIMULATION_ENABLED. */
    public static final String IBS_CBS_CALCULATOR = "taxify.reform.ibs-cbs-calculator";
    /** Crédito presumido de CBS sobre o estoque (spec 2026-11-27); ceiling TAXIFY_STOCK_SURVEY_ENABLED. */
    public static final String STOCK_CREDIT = "taxify.reform.stock-credit";
    /** The NFC-e item of the menu (only the front reads it). */
    public static final String MENU_NFCE = "taxify.menu.nfce";
    /** The CT-e item of the menu (only the front reads it). */
    public static final String MENU_CTE = "taxify.menu.cte";

    /** Fechamento do mês, F1 (spec 2026-11-30); ceiling TAXIFY_MONTH_CLOSING_ENABLED. */
    public static final String MONTH_CLOSING_BOARD = "taxify.fiscal.month-closing-board";

    /** Retificação unitária da nota (spec 2026-12-30); ceiling TAXIFY_MANUAL_RECTIFICATION_ENABLED. */
    public static final String MANUAL_RECTIFICATION = "taxify.invoices.manual-rectification";

    /** Importação das saídas do portal estadual (spec 2026-12-04, PES-RN-03); ceiling TAXIFY_STATE_PORTAL_IMPORT_ENABLED. */
    public static final String STATE_PORTAL_IMPORT = "taxify.capture.state-portal-import";
    /** Coleta no navegador do Fiscal (spec 2026-12-04, PES-RN-16); ceiling TAXIFY_STATE_PORTAL_COLLECTOR_ENABLED. */
    public static final String STATE_PORTAL_COLLECTOR = "taxify.capture.state-portal-collector";

    private FeatureKeys() {
    }
}
