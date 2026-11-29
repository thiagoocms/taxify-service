package db.migration;

/**
 * N2-RN-36 (parte): {@code consecutive_failures} do fluxo - soma 1 a cada ciclo com falha e zera no ciclo que termina
 * bem. Coluna com padrão 0: a versão anterior, rodando junto, não a lê. Tabela pequena (uma linha por escritório).
 */
public class V90_11__CaptureStreamConsecutiveFailures extends TableMigration {

    public V90_11__CaptureStreamConsecutiveFailures() {
        super("capture_stream");
        lockWaitSeconds(5);

        column("consecutive_failures", "int not null default 0");
        // cycles in a row whose batches waited on a row lock without moving the cursor (N of them = a failure)
        column("lock_wait_cycles", "int not null default 0");
    }
}
