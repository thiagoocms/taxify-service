package db.migration;

/**
 * "Sincronizar agora" em todas as fontes (spec 2026-12-03, SNA-RN-06): a reserva por empresa entre instâncias da NF-e
 * da SEFAZ, igual à do CT-e ({@code sefaz_cte_dist_control}) - quem consulta a SEFAZ (agendador, "Capturar agora" ou o
 * botão do painel) grava o dono e até quando ({@code lease_until}, UTC). Colunas novas e nulas: a versão anterior da
 * aplicação, rodando junto, não as conhece e segue gravando a entidade como antes. Tabela pequena (uma linha por
 * empresa), sem índice novo (o acesso é por {@code company_id}, já único).
 */
public class V91_60__SefazDistControlLease extends TableMigration {

    public V91_60__SefazDistControlLease() {
        super("sefaz_dist_control");
        lockWaitSeconds(5);

        column("lease_owner", "varchar(64)");
        column("lease_until", "datetime(3)");
    }
}
