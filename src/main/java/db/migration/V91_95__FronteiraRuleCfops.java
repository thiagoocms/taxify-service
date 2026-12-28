package db.migration;

/**
 * Fronteira PE: the CFOPs a rule is valid for - normalized, ascending, comma separated, no spaces (up to 20 x 4
 * digits). Null = any CFOP, so a rule without it (and the previous version of the application) works as before.
 */
public class V91_95__FronteiraRuleCfops extends TableMigration {

    public V91_95__FronteiraRuleCfops() {
        super("fronteira_rules");

        column("cfops", "varchar(100)");
    }
}
