package db.migration;

/**
 * Captura SIEG por NSU (spec 2026-11-27-captura-sieg-nsu, seção 7, NSU-RN-02, 08, 09, 10, 22): o fluxo de captura por
 * cursor. Uma linha por escopo (escritório, {@code scope_type = FIRM}) x provedor x modo x tipo x lado ({@code *} no
 * escopo do escritório). Reserva por {@code UPDATE} condicional em {@code lease_until}; o cursor só avança com
 * {@code WHERE cursor_value <=> :esperado AND lease_owner = :instancia}. {@code missing_cursor}/{@code missing_attempts}:
 * o primeiro NSU que não veio e em quantos ticks ele já foi pedido (NSU-RN-10); {@code failed_batch_*}: o lote que não
 * gravou e quantas vezes seguidas (depois de N, os documentos dele vão um a um). Instantes em UTC (NSU-RN-19). Tabela
 * nova e pequena (uma linha por escritório com o NSU ligado): nenhuma versão anterior a lê.
 */
public class V90__CaptureStream extends TableMigration {

    public V90__CaptureStream() {
        super("capture_stream");

        column("id", "varchar(36) not null");
        column("scope_type", "varchar(10) not null");
        column("scope_id", "varchar(36) not null");
        column("provider_key", "varchar(30) not null");
        column("retrieval_mode", "varchar(10) not null");
        column("document_type", "varchar(10) not null");
        column("side", "varchar(10) not null");
        column("cursor_value", "bigint");
        column("provider_first_cursor", "bigint");
        column("provider_last_cursor", "bigint");
        column("provider_range_checked_at", "datetime(6)");
        column("lease_owner", "varchar(60)");
        column("lease_until", "datetime(6)");
        column("missing_cursor", "bigint");
        column("missing_attempts", "int not null default 0");
        column("failed_batch_from", "bigint");
        column("failed_batch_attempts", "int not null default 0");
        column("gap_from", "bigint");
        column("gap_to", "bigint");
        column("start_search_point", "bigint");
        column("start_search_cursor", "bigint");
        column("start_search_limit_date", "date");
        column("start_search_at", "datetime(6)");
        column("failure_code", "varchar(40)");
        column("warning_code", "varchar(40)");
        column("last_success_at", "datetime(6)");
        column("last_failure_at", "datetime(6)");
        column("last_attempt_at", "datetime(6)");
        column("version", "bigint not null default 0");
        column("deleted", "bit not null default 0");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        unique("uk_capture_stream", "scope_type", "scope_id", "provider_key", "retrieval_mode", "document_type", "side");
        index("idx_capture_stream_queue", "provider_key", "retrieval_mode", "lease_until");
    }
}
