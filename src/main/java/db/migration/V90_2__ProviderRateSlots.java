package db.migration;

/**
 * Limite de chamadas por provedor, faixa (um endpoint) e credencial, contado no banco para valer com duas instâncias
 * (FD-RN-45, NSU-RN-11, NSU-RN-29): antes de cada chamada, {@code INSERT IGNORE} da linha do minuto e
 * {@code UPDATE ... SET used = used + 1 WHERE ... AND used < :limite}. {@code scope_key} é o id do escritório dono da
 * credencial (a API key do SIEG é do escritório) - nunca a credencial. Linhas de minuto com mais de 2 dias são apagadas
 * pela própria captura. Tabela nova.
 */
public class V90_2__ProviderRateSlots extends TableMigration {

    public V90_2__ProviderRateSlots() {
        super("provider_rate_slots");

        column("provider_key", "varchar(30) not null");
        column("lane", "varchar(20) not null");
        column("scope_key", "varchar(36) not null");
        column("slot_minute", "datetime not null");
        column("used", "int not null default 0");
        primaryKey("provider_key", "lane", "scope_key", "slot_minute");

        index("idx_provider_rate_slots_minute", "slot_minute");
    }
}
