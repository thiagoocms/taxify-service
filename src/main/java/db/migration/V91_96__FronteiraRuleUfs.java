package db.migration;

/**
 * Fronteira PE: the UFs of the supplier a rule is valid for - normalized, ascending, comma separated, no spaces (up to 27 x 2
 * letters). Null = any UF, so a rule without it (and the previous version of the application) works as before.
 */
public class V91_96__FronteiraRuleUfs extends TableMigration {

    public V91_96__FronteiraRuleUfs() {
        super("fronteira_rules");

        column("ufs", "varchar(100)");
    }
}
