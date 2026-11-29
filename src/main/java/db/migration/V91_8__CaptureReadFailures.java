package db.migration;

/**
 * N2-RN-29 a 33: os documentos do NSU que o Taxify não conseguiu ler, um por linha, só com o motivo da lista fechada,
 * o nome local do elemento raiz (nome de esquema) e o NSU quando se sabe - nunca conteúdo, chave, CNPJ ou nome de
 * arquivo. {@code status}: PENDING, RESOLVED, STILL_FAILING, IGNORED_TYPE, EXPIRED. {@code reader_version}: a versão
 * do leitor que falhou (o reprocesso automático tenta de novo as de versão menor). Tabela nova e vazia; as linhas
 * fechadas há mais de 180 dias são apagadas pela limpeza do NSU.
 */
public class V91_8__CaptureReadFailures extends TableMigration {

    public V91_8__CaptureReadFailures() {
        super("capture_read_failures");
        lockWaitSeconds(5);

        column("id", "varchar(36) not null");
        column("stream_id", "varchar(36) not null");
        column("lot_from", "bigint not null");
        column("lot_to", "bigint not null");
        column("nsu", "bigint");
        column("reason", "varchar(30) not null");
        column("root_element", "varchar(40)");
        column("ingestion_reason", "varchar(40)");
        column("status", "varchar(15) not null");
        column("attempts", "int not null default 0");
        column("reader_version", "int not null");
        column("detected_at", "datetime(6) not null");
        column("last_attempt_at", "datetime(6)");
        column("reprocess_requested_at", "datetime(6)");
        column("closed_at", "datetime(6)");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        index("idx_crf_stream_status", "stream_id", "status");
        index("idx_crf_status_detected", "status", "detected_at");
        foreignKey("fk_crf_stream", "stream_id", "capture_stream");
    }
}
