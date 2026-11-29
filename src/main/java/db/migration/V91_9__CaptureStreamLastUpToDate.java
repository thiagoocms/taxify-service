package db.migration;

/**
 * N2-RN-36 (parte): {@code last_up_to_date_at} (UTC) do fluxo - o último ciclo que terminou com o cursor no fim da
 * faixa do SIEG. É o que a saúde compara com o relógio (N2-RN-37). Coluna nula: a versão anterior, rodando junto, não a
 * lê; um fluxo que já estava em dia ganha o valor no próximo ciclo em dia (5 min). Tabela pequena (uma linha por
 * escritório).
 */
public class V91_9__CaptureStreamLastUpToDate extends TableMigration {

    public V91_9__CaptureStreamLastUpToDate() {
        super("capture_stream");
        lockWaitSeconds(5);

        column("last_up_to_date_at", "datetime(6)");
    }
}
