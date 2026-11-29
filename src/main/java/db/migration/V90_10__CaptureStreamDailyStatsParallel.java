package db.migration;

/**
 * N2-RN-07, 07a, 07b e 42 (parte): contadores do dia do fluxo para o critério de saída - {@code ticks} (ciclos do
 * agendador), {@code ticks_up_to_date} (os que terminaram em dia, C5), {@code period_events_found} (eventos novos com mais
 * de 24 h gravados pela varredura do modo período, C3) e {@code max_consecutive_failures} (o maior número de falhas
 * seguidas do fluxo no dia, C4). Colunas com padrão 0: a versão anterior, rodando junto, não as escreve. Tabela pequena
 * (escritórios x 400 dias).
 */
public class V90_10__CaptureStreamDailyStatsParallel extends TableMigration {

    public V90_10__CaptureStreamDailyStatsParallel() {
        super("capture_stream_daily_stats");
        lockWaitSeconds(5);

        column("ticks", "int not null default 0");
        column("ticks_up_to_date", "int not null default 0");
        column("period_events_found", "int not null default 0");
        column("max_consecutive_failures", "int not null default 0");
    }
}
