package db.migration;

/**
 * Contadores do fluxo de captura por dia de Recife (NSU-RN-12): só quantidades, nunca CNPJ, chave ou valor. Upsert
 * atômico ({@code INSERT ... ON DUPLICATE KEY UPDATE x = x + :n}), seguro com duas instâncias. Tabela nova: uma linha
 * por fluxo e dia.
 */
public class V90_1__CaptureStreamDailyStats extends TableMigration {

    static final String[] COUNTERS = {"requests", "fetched", "stored_new", "duplicated", "events_stored", "unmatched",
            "unsupported_cfe", "unsupported_other", "parse_errors", "skipped_nsu", "discarded_too_old", "old_events_applied",
            "search_requests", "repositioned_nsus"};

    public V90_1__CaptureStreamDailyStats() {
        super("capture_stream_daily_stats");

        column("id", "varchar(36) not null");
        column("stream_id", "varchar(36) not null");
        column("stat_date", "date not null");
        for (String counter : COUNTERS) {
            column(counter, "int not null default 0");
        }
        column("created_date", "datetime(6) not null");
        column("last_modified_date", "datetime(6)");

        unique("uk_capture_stream_daily_stats", "stream_id", "stat_date");
        index("idx_capture_stream_daily_stats_date", "stat_date");
        foreignKey("fk_capture_stream_daily_stats_stream", "stream_id", "capture_stream");
    }
}
