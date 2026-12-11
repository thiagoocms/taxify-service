package db.migration;

/**
 * Exportação do XML com CFOP espelho para o Domínio (spec 2026-12-10, XES-RN-24): o histórico de {@code dominio_exports}
 * ganha o formato da exportação e as contagens do espelho. Colunas com {@code DEFAULT} ou nulas: as linhas de antes
 * ficam {@code TXT}, e a versão anterior da aplicação, rodando junto, continua gravando sem elas. Tabela pequena.
 */
public class V91_86__DominioExportsXmlMirror extends TableMigration {

    public V91_86__DominioExportsXmlMirror() {
        super("dominio_exports");
        lockWaitSeconds(5);

        column("format", "varchar(20) not null default 'TXT'");
        column("mirrored_notes", "int null");
        column("mirrored_items", "int null");
    }
}
