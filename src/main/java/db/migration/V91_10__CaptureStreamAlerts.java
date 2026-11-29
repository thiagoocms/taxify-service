package db.migration;

/**
 * N2-RN-41: o aviso imediato por e-mail na passagem de um fluxo para CRITICAL - uma linha por fluxo, motivo e dia
 * (Recife), com chave única: a instância que inserir primeiro envia, a outra não. Só códigos: nenhum dado de empresa ou
 * de documento. Tabela nova e vazia.
 */
public class V91_10__CaptureStreamAlerts extends TableMigration {

    public V91_10__CaptureStreamAlerts() {
        super("capture_stream_alerts");
        lockWaitSeconds(5);

        column("id", "varchar(36) not null");
        column("stream_id", "varchar(36) not null");
        column("reason", "varchar(40) not null");
        column("alert_date", "date not null");
        column("sent_at", "datetime(6)");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");

        unique("uk_capture_stream_alerts", "stream_id", "reason", "alert_date");
        index("idx_capture_stream_alerts_date", "alert_date");
        foreignKey("fk_capture_stream_alerts_stream", "stream_id", "capture_stream");
    }
}
