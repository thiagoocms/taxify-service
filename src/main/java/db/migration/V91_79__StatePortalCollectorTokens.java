package db.migration;

/**
 * O token próprio da extensão "Taxify Coletor e-Fisco" (spec 2026-12-04, PES-RN-23): uma linha por token emitido, só o
 * {@code jti} (nunca o token), o usuário, a validade e a revogação ("Desconectar"). O filtro do token do coletor só
 * aceita um {@code jti} desta tabela, não revogado e dentro da validade. Tabela nova: segura com a versão anterior.
 */
public class V91_79__StatePortalCollectorTokens extends TableMigration {

    public V91_79__StatePortalCollectorTokens() {
        super("state_portal_collector_tokens");
        lockWaitSeconds(5);

        column("jti", "varchar(36) not null");
        column("accounting_firm_id", "varchar(36) not null");
        column("user_id", "varchar(36) not null");
        column("uf", "char(2) not null");
        column("created_date", "datetime(6) not null");
        column("expires_at", "datetime(6) not null");
        column("revoked_at", "datetime(6)");

        primaryKey("jti");
        index("idx_state_portal_collector_tokens_user", "user_id", "revoked_at");
        index("idx_state_portal_collector_tokens_expires", "expires_at");
        foreignKey("fk_state_portal_collector_tokens_firm", "accounting_firm_id", "accounting_firms");
    }
}
