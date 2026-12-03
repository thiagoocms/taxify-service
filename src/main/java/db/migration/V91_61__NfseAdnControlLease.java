package db.migration;

/**
 * "Sincronizar agora" em todas as fontes (spec 2026-12-03, SNA-RN-06): a reserva por empresa entre instâncias da
 * captura do Ambiente Nacional (ADN), igual à do CT-e - dono e validade ({@code lease_until}, UTC). Colunas novas e
 * nulas: a versão anterior da aplicação, rodando junto, não as conhece. Tabela pequena (uma linha por empresa), sem
 * índice novo (o acesso é por {@code company_id}, já único).
 */
public class V91_61__NfseAdnControlLease extends TableMigration {

    public V91_61__NfseAdnControlLease() {
        super("nfse_adn_control");
        lockWaitSeconds(5);

        column("lease_owner", "varchar(64)");
        column("lease_until", "datetime(3)");
    }
}
