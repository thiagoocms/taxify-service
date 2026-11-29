package db.migration;

/**
 * N2-RN-17, 25, 36 e 37 (parte): no fluxo, a impressão digital da chave com que ele anda ({@code credential_fingerprint},
 * 64 hex - uma troca de chave zera o fluxo), quando a troca foi vista ({@code credential_changed_at}, UTC: a saúde mostra
 * {@code CREDENTIAL_CHANGED} por 24 h) e desde quando a primeira carga espera a vez na instância
 * ({@code first_load_waiting_at}, UTC: {@code FIRST_LOAD_WAITING}). Colunas nulas: a versão anterior, rodando junto,
 * não as lê; o fluxo antigo ganha a impressão digital no primeiro ciclo, sem zerar nada (CT-N2-19). Tabela pequena (uma
 * linha por escritório).
 */
public class V91_13__CaptureStreamCredential extends TableMigration {

    public V91_13__CaptureStreamCredential() {
        super("capture_stream");
        lockWaitSeconds(5);

        column("credential_fingerprint", "char(64)");
        column("credential_changed_at", "datetime(6)");
        column("first_load_waiting_at", "datetime(6)");
    }
}
