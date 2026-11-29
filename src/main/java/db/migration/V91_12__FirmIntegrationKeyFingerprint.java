package db.migration;

/**
 * N2-RN-15, 16 e 16a: impressão digital da chave de API ({@code api_key_fingerprint}, HMAC-SHA256 em hexadecimal,
 * preenchida pela aplicação: a migration não conhece a CERT_ENCRYPTION_KEY), a situação da última validação no SIEG e
 * a estimativa de documentos da conta. Colunas nulas: a versão anterior, rodando junto, não as lê. Tabela pequena (uma
 * linha por escritório e integração).
 *
 * <p>Unicidade {@code uk_firm_integration_fingerprint (type, api_key_fingerprint)} (nulos não conflitam). Antes de
 * criá-la, conta as chaves repetidas entre escritórios comparando o texto guardado (nesta altura nenhuma está cifrada),
 * sem nunca ler a chave para fora do banco: com repetidas, o índice não é criado e o log diz só a quantidade
 * ({@code duplicates=N}) - decisão do Tony antes de ligar a cifra (CT-N2-11). A aplicação continua recusando a mesma
 * chave em outro escritório ao salvar (409), com ou sem o índice.
 */
public class V91_12__FirmIntegrationKeyFingerprint extends TableMigration {

    static final String UNIQUE = "uk_firm_integration_fingerprint";

    public V91_12__FirmIntegrationKeyFingerprint() {
        super("firm_integrations");
        lockWaitSeconds(5);

        column("api_key_fingerprint", "varchar(64)");
        column("api_key_validation", "varchar(15)");
        column("api_key_validated_at", "datetime(6)");
        column("provider_documents", "bigint");
    }

    @Override
    protected void beforeKeys() {
        if (indexesOf(true).containsKey(UNIQUE)) {
            return;
        }
        int duplicates = count("SELECT COUNT(*) FROM (SELECT type, TRIM(api_key) k FROM firm_integrations"
                + " WHERE deleted = 0 AND api_key IS NOT NULL AND TRIM(api_key) <> ''"
                + " GROUP BY type, TRIM(api_key) HAVING COUNT(DISTINCT accounting_firm_id) > 1) d");
        if (duplicates > 0) {
            log.warn("firm_integrations duplicates={} - {} not created: the same API key is in more than one firm", duplicates,
                    UNIQUE);
            return;
        }
        jdbc.execute("ALTER TABLE firm_integrations ADD CONSTRAINT " + UNIQUE + " UNIQUE (type, api_key_fingerprint)");
        log.info("Created unique key {}", UNIQUE);
    }
}
