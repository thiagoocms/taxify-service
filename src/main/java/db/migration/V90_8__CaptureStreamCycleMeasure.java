package db.migration;

/**
 * N2-RN-27 e N2-RN-36 (parte): a medida do último ciclo do fluxo com lotes ({@code last_cycle_nsus}, NSUs que o cursor
 * andou, e {@code last_cycle_ms}, a duração do ciclo), para a estimativa do fim da primeira carga, e
 * {@code first_load_done_at} (UTC), a primeira vez que o fluxo ficou em dia. Colunas nulas: a versão anterior, rodando
 * junto, não as lê. Um fluxo que já terminou a primeira carga ganha a data no próximo ciclo que fica em dia (5 min).
 * Tabela pequena (uma linha por escritório).
 */
public class V90_8__CaptureStreamCycleMeasure extends TableMigration {

    public V90_8__CaptureStreamCycleMeasure() {
        super("capture_stream");
        lockWaitSeconds(5);

        column("last_cycle_nsus", "int");
        column("last_cycle_ms", "int");
        column("first_load_done_at", "datetime(6)");
    }
}
