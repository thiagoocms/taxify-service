package db.migration;

/**
 * N2-RN-42 (parte): {@code unsupported_cte_os} (CT-e OS, modelo 67, contado à parte de {@code unsupported_other} para
 * medir o volume e decidir se vale uma spec) e {@code read_failures_resolved} (erros de leitura que o reprocesso
 * resolveu). Colunas com padrão 0: a versão anterior, rodando junto, não as escreve. Tabela pequena (escritórios x 400
 * dias).
 */
public class V90_15__CaptureStreamDailyStatsUnsupported extends TableMigration {

    public V90_15__CaptureStreamDailyStatsUnsupported() {
        super("capture_stream_daily_stats");
        lockWaitSeconds(5);

        column("unsupported_cte_os", "int not null default 0");
        column("read_failures_resolved", "int not null default 0");
    }
}
