package db.migration;

/**
 * Dia da última varredura dos eventos (cancelamento) dos CT-e e das NFC-e trazidos pelo SIEG no modo por período (uma
 * vez por dia, como a das NF-e). Colunas novas e nulas numa tabela pequena (uma linha por empresa): a versão anterior
 * continua rodando junto, sem ler nem gravar nelas.
 */
public class V91_22__SyncControlPeriodDocumentEvents extends TableMigration {

    public V91_22__SyncControlPeriodDocumentEvents() {
        super("fiscal_xml_sync_control");
        lockWaitSeconds(5);

        column("cte_events_checked_on", "date");
        column("nfce_events_checked_on", "date");
    }
}
