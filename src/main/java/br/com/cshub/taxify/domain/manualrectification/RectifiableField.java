package br.com.cshub.taxify.domain.manualrectification;

import br.com.cshub.taxify.domain.fiscalrule.ProductFiscalRule;
import br.com.cshub.taxify.domain.fiscalrule.ProductTaxRule;
import br.com.cshub.taxify.service.fiscalcheck.OperationCfops;

import java.math.BigDecimal;
import java.util.function.BiFunction;
import java.util.regex.Pattern;

/**
 * The fields of a rule that an item of the XML can have (MR-RN-02), in the order the screen shows them - the single place
 * that says which of them the analyst may correct by hand: {@link #manuallyEditable()}. Phase 1 leaves the rates and the
 * CST of IBS/CBS out (MR-RN-04 and 05, P-01/P-02 of the spec); turning one on later is flipping its flag here (and giving
 * the XML a locator, see {@code ItemXmlFields}) - the state, the trail, the conflict and the screens already carry every
 * field. Values and bases are not fields of the rule and are never editable.
 */
public enum RectifiableField {

    CFOP("CFOP", "CFOP", true, "\\d{4}", null, (rule, idDest) -> OperationCfops.forOperation(rule.getCorrectCfop(), idDest)),
    NCM("NCM", "NCM", true, "\\d{8}", null, (rule, idDest) -> rule.getCorrectNcm()),
    ORIGEM("Origem", "orig", true, "[0-8]", null, (rule, idDest) -> tax(rule, ProductTaxRule::goodsOrigin)),
    CST_ICMS("CST do ICMS", "CST do ICMS", true, "\\d{2}", null, (rule, idDest) -> tax(rule, ProductTaxRule::cstIcms)),
    CSOSN("CSOSN", "CSOSN", true, "\\d{3}", null, (rule, idDest) -> tax(rule, ProductTaxRule::csosn)),
    ALIQUOTA_ICMS("Alíquota do ICMS", "pICMS", false, "\\d{1,3}(\\.\\d{1,4})?", Reason.RATE,
            (rule, idDest) -> rate(rule, ProductTaxRule::icmsRate)),
    CEST("CEST", "CEST", true, "\\d{7}", null, (rule, idDest) -> tax(rule, ProductTaxRule::cest)),
    CST_IPI("CST do IPI", "CST do IPI", true, "\\d{2}", null, (rule, idDest) -> tax(rule, ProductTaxRule::cstIpi)),
    ALIQUOTA_IPI("Alíquota do IPI", "pIPI", false, "\\d{1,3}(\\.\\d{1,4})?", Reason.RATE,
            (rule, idDest) -> rate(rule, ProductTaxRule::ipiRate)),
    CST_PIS("CST do PIS", "CST do PIS", true, "\\d{2}", null, (rule, idDest) -> tax(rule, ProductTaxRule::cstPis)),
    ALIQUOTA_PIS("Alíquota do PIS", "pPIS", false, "\\d{1,3}(\\.\\d{1,4})?", Reason.RATE,
            (rule, idDest) -> rate(rule, ProductTaxRule::pisRate)),
    CST_COFINS("CST do COFINS", "CST do COFINS", true, "\\d{2}", null, (rule, idDest) -> tax(rule, ProductTaxRule::cstCofins)),
    ALIQUOTA_COFINS("Alíquota do COFINS", "pCOFINS", false, "\\d{1,3}(\\.\\d{1,4})?", Reason.RATE,
            (rule, idDest) -> rate(rule, ProductTaxRule::cofinsRate)),
    CST_IBSCBS("CST do IBS/CBS", "CST do IBS/CBS", false, "\\d{3}", Reason.IBS_CBS_CST,
            (rule, idDest) -> tax(rule, ProductTaxRule::cstIbsCbs)),
    CLASS_TRIB("cClassTrib", "cClassTrib", true, "\\d{6}", null, (rule, idDest) -> tax(rule, ProductTaxRule::taxClassification));

    /** Why a field is not editable by the phase (the key of the text in messages_*; the structural reasons come from the XML). */
    public enum Reason {
        RATE("manualRectification.field.rate.not.editable"),
        IBS_CBS_CST("manualRectification.field.ibscbs.cst.not.editable");

        private final String messageKey;

        Reason(String messageKey) {
            this.messageKey = messageKey;
        }

        public String messageKey() {
            return messageKey;
        }
    }

    private final String label;
    private final String correctionLabel;
    private final boolean manuallyEditable;
    private final Pattern format;
    private final Reason phaseReason;
    private final BiFunction<ProductFiscalRule, String, String> ruleValue;

    RectifiableField(String label, String correctionLabel, boolean manuallyEditable, String format, Reason phaseReason,
                     BiFunction<ProductFiscalRule, String, String> ruleValue) {
        this.label = label;
        this.correctionLabel = correctionLabel;
        this.manuallyEditable = manuallyEditable;
        this.format = Pattern.compile(format);
        this.phaseReason = phaseReason;
        this.ruleValue = ruleValue;
    }

    /** The label of the screen ("CST do ICMS"). */
    public String label() {
        return label;
    }

    /** The label of the lines of the list of corrections and of the XML comment ("orig", "CST do ICMS"). */
    public String correctionLabel() {
        return correctionLabel;
    }

    /** Whether phase 1 lets the analyst write this field (the structure of the XML decides, note by note, on top). */
    public boolean manuallyEditable() {
        return manuallyEditable;
    }

    /** Why the phase keeps the field read-only; null when {@link #manuallyEditable()}. */
    public Reason phaseReason() {
        return phaseReason;
    }

    /** MR-RN-06: whether {@code value} (already stripped) has the format of the field. */
    public boolean accepts(String value) {
        return value != null && format.matcher(value).matches();
    }

    /**
     * MR-RN-20: what the rule says for this field on a note of the operation {@code idDest} (the CFOP takes the first digit
     * of the operation); null = the rule does not fix the field.
     */
    public String valueOf(ProductFiscalRule rule, String idDest) {
        if (rule == null) {
            return null;
        }
        String value = ruleValue.apply(rule, idDest);
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String tax(ProductFiscalRule rule, java.util.function.Function<ProductTaxRule, String> getter) {
        return rule.getTaxRule() == null ? null : getter.apply(rule.getTaxRule());
    }

    private static String rate(ProductFiscalRule rule, java.util.function.Function<ProductTaxRule, BigDecimal> getter) {
        BigDecimal value = rule.getTaxRule() == null ? null : getter.apply(rule.getTaxRule());
        return value == null ? null : value.toPlainString();
    }
}
