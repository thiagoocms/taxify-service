package db.migration;

/**
 * NF-e transportadas por um CT-e (NSU-RN-31): uma linha por {@code infDoc/infNFe/chave}. {@code company_id} é
 * redundante de propósito (ligação reversa e "CT-e desta NF-e" pela chave, só dentro da mesma empresa);
 * {@code referenced_document_id} é a NF-e/NFC-e da mesma empresa, quando existe. Tabela nova (cerca de 4 mil linhas
 * por mês numa transportadora com 2 mil CT-e).
 */
public class V90_4__FiscalDocumentReferences extends TableMigration {

    public V90_4__FiscalDocumentReferences() {
        super("fiscal_document_references");

        column("id", "varchar(36) not null");
        column("company_id", "varchar(36) not null");
        column("document_id", "varchar(36) not null");
        column("referenced_access_key", "char(44) not null");
        column("referenced_document_id", "varchar(36)");
        column("reference_kind", "varchar(20) not null");
        column("deleted", "bit not null default 0");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        unique("uk_fdr_document_key", "document_id", "referenced_access_key", "reference_kind");
        index("idx_fdr_company_key", "company_id", "referenced_access_key");
        index("idx_fdr_unlinked", "referenced_document_id", "company_id");
        foreignKey("fk_fdr_document", "document_id", "fiscal_documents");
        foreignKey("fk_fdr_referenced_document", "referenced_document_id", "fiscal_documents");
    }
}
