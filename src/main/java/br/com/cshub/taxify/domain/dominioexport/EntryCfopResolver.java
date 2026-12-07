package br.com.cshub.taxify.domain.dominioexport;

import br.com.cshub.taxify.common.DocumentNumbers;
import br.com.cshub.taxify.domain.fiscalrule.ProductFiscalRule;
import br.com.cshub.taxify.domain.fiscalrule.ProductRules;
import br.com.cshub.taxify.service.fiscalcheck.OperationCfops;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The CFOP of <b>entry</b> of one item of a received note (DOM-RN-06 to 08), from the company's product rules: the
 * supplier's own rule, else the code's general rule ({@link ProductRules}); the first digit follows the note's idDest
 * ({@link OperationCfops}). Pure: no I/O, no clock.
 *
 * <p>It never converts an exit CFOP: a rule registered as 5xxx/6xxx/7xxx, or with a malformed CFOP, is
 * {@code REGRA_INVALIDA} (DOM-RN-07). {@link #isEntryCfop} is also the final guard of the file writer.
 */
public final class EntryCfopResolver {

    private static final Pattern ENTRY_CFOP = Pattern.compile("[123]\\d{3}");

    private EntryCfopResolver() {
    }

    /** 4 digits starting with 1, 2 or 3. */
    public static boolean isEntryCfop(String cfop) {
        return cfop != null && ENTRY_CFOP.matcher(cfop).matches();
    }

    /**
     * @param supplierDocument CNPJ/CPF of the note's issuer
     * @param supplierCfop     {@code prod/CFOP} of the supplier's XML (as stored), for the memory only
     * @param idDest           {@code ide/idDest} of the note
     */
    public static CfopResolution resolve(ProductRules rules, String productCode, String supplierDocument, String supplierCfop,
                                         String idDest) {
        Optional<ProductFiscalRule> found = rules.find(productCode, supplierDocument);
        if (found.isEmpty()) {
            return CfopResolution.failed(ExclusionReason.SEM_REGRA, null, null, null, null, supplierCfop, idDest);
        }
        ProductFiscalRule rule = found.get();
        String ruleCfop = rule.getCorrectCfop() == null ? null : rule.getCorrectCfop().strip();
        RuleType type = isSupplierRule(rule) ? RuleType.FORNECEDOR : RuleType.GERAL;
        String ruleId = rule.getId() == null ? null : rule.getId().toString();
        if (!isEntryCfop(ruleCfop)) {
            return CfopResolution.failed(ExclusionReason.REGRA_INVALIDA, type, ruleId, ruleCfop, rule.getLastModifiedDate(),
                    supplierCfop, idDest);
        }
        if (!validDestination(idDest)) {
            return CfopResolution.failed(ExclusionReason.SEM_IDDEST, type, ruleId, ruleCfop, rule.getLastModifiedDate(),
                    supplierCfop, idDest);
        }
        String entryCfop = OperationCfops.forOperation(ruleCfop, idDest.strip());
        if (!isEntryCfop(entryCfop)) {
            return CfopResolution.failed(ExclusionReason.REGRA_INVALIDA, type, ruleId, ruleCfop, rule.getLastModifiedDate(),
                    supplierCfop, idDest);
        }
        return CfopResolution.resolved(entryCfop, type, ruleId, ruleCfop, rule.getLastModifiedDate(), supplierCfop, idDest);
    }

    private static boolean isSupplierRule(ProductFiscalRule rule) {
        String supplier = DocumentNumbers.onlyDigits(rule.getSupplierDocument());
        return supplier != null && !supplier.isEmpty();
    }

    private static boolean validDestination(String idDest) {
        if (idDest == null) {
            return false;
        }
        String value = idDest.strip();
        return value.length() == 1 && value.charAt(0) >= '1' && value.charAt(0) <= '3';
    }
}
