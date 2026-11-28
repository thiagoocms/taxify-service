package db.migration;

/**
 * Seleção do provedor e do modo de captura por escritório (FD-RN-43, NSU-RN-01, NSU-RN-14): o mínimo da fase P que o
 * NSU exige. Uma linha (SIEG, modo NSU, tipo e lado {@code *}, {@code enabled}) liga o NSU no escritório;
 * {@code parallel_until} é o último dia do paralelo com o modo por período. Sem linha = o comportamento de hoje (SIEG
 * por período). Só a plataforma altera. Tabela nova e vazia: nada muda até alguém gravar uma linha.
 */
public class V90_3__FirmCaptureProviders extends TableMigration {

    public V90_3__FirmCaptureProviders() {
        super("firm_capture_providers");

        column("id", "varchar(36) not null");
        column("accounting_firm_id", "varchar(36) not null");
        column("provider_key", "varchar(30) not null");
        column("retrieval_mode", "varchar(10) not null");
        column("document_type", "varchar(10) not null");
        column("side", "varchar(10) not null");
        column("priority", "int not null default 0");
        column("enabled", "bit not null default 0");
        column("valid_from", "date");
        column("parallel_until", "date");
        column("version", "bigint not null default 0");
        column("deleted", "bit not null default 0");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        unique("uk_firm_capture_providers", "accounting_firm_id", "provider_key", "document_type", "side");
        foreignKey("fk_firm_capture_providers_firm", "accounting_firm_id", "accounting_firms");
    }
}
