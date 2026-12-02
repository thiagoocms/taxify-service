package db.migration;

/**
 * Importação de certificados A1 em lote (CI-RN-07 linha 11 e CI-RN-17): {@code company_certificates} ganha o SHA-256 do
 * X.509 ({@code fingerprint_sha256}, público como o próprio certificado; nulo nos antigos) e o lote que gravou o
 * certificado ({@code import_batch_id}; nulo no upload unitário). Só colunas nulas, uma por uma (a tabela tem uma linha
 * por empresa): a versão antiga da aplicação continua gravando sem conhecê-las. Roda depois da V91_41, de onde vem a
 * chave estrangeira.
 */
public class V91_42__CompanyCertificateImportColumns extends TableMigration {

    public V91_42__CompanyCertificateImportColumns() {
        super("company_certificates");
        lockWaitSeconds(5);

        column("fingerprint_sha256", "char(64)");
        column("import_batch_id", "varchar(36)");

        index("idx_company_certificates_import_batch", "import_batch_id");
        foreignKey("fk_company_certificates_import_batch", "import_batch_id", "certificate_import_batches");
    }
}
