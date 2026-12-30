package br.com.cshub.taxify.domain.manualrectification;

import br.com.cshub.taxify.domain.fiscalrule.ProductFiscalRule;
import br.com.cshub.taxify.domain.fiscalrule.ProductTaxRule;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** MR-RN-02, 04, 05, 20 to 22: the fields, what the rule says for each and when the rule diverges after the analyst saw it. */
class ManualFieldValueTest {

    private static final LocalDateTime SAVED = LocalDateTime.of(2026, 12, 30, 14, 5, 0);

    private ProductFiscalRule rule(String cfop, String ncm) {
        ProductFiscalRule rule = new ProductFiscalRule(UUID.randomUUID());
        rule.setProductCode("TEC-001");
        rule.setCorrectCfop(cfop);
        rule.setCorrectNcm(ncm);
        return rule;
    }

    private ManualFieldValue manual(RectifiableField field, String value, ProductFiscalRule acknowledged) {
        return new ManualFieldValue(UUID.randomUUID(), 1, "TEC-001", field, "6101", value, "Motivo da correção (fictício)",
                acknowledged == null ? null : acknowledged.getId(), acknowledged == null ? null : SAVED, "Fiscal Um", SAVED);
    }

    @Test
    void phaseOneKeepsTheRatesAndTheCstOfIbsCbsReadOnlyInOnePlace() {
        assertThat(Arrays.stream(RectifiableField.values()).filter(field -> !field.manuallyEditable()))
                .containsExactly(RectifiableField.ALIQUOTA_ICMS, RectifiableField.ALIQUOTA_IPI, RectifiableField.ALIQUOTA_PIS,
                        RectifiableField.ALIQUOTA_COFINS, RectifiableField.CST_IBSCBS);
        assertThat(RectifiableField.ALIQUOTA_ICMS.phaseReason()).isEqualTo(RectifiableField.Reason.RATE);
        assertThat(RectifiableField.CST_IBSCBS.phaseReason()).isEqualTo(RectifiableField.Reason.IBS_CBS_CST);
        assertThat(RectifiableField.CFOP.phaseReason()).isNull();
    }

    @Test
    void theFormatsOfMrRn06() {
        assertThat(RectifiableField.CFOP.accepts("2101")).isTrue();
        assertThat(RectifiableField.CFOP.accepts("210")).isFalse();
        assertThat(RectifiableField.NCM.accepts("52081100")).isTrue();
        assertThat(RectifiableField.NCM.accepts("5208110")).isFalse();
        assertThat(RectifiableField.CEST.accepts("1234567")).isTrue();
        assertThat(RectifiableField.CEST.accepts("12345")).isFalse();
        assertThat(RectifiableField.ORIGEM.accepts("8")).isTrue();
        assertThat(RectifiableField.ORIGEM.accepts("9")).isFalse();
        assertThat(RectifiableField.CSOSN.accepts("102")).isTrue();
        assertThat(RectifiableField.CLASS_TRIB.accepts("000001")).isTrue();
    }

    @Test
    void theRuleValueOfTheCfopTakesTheFirstDigitOfTheOperation() {
        ProductFiscalRule rule = rule("1102", null);

        assertThat(RectifiableField.CFOP.valueOf(rule, "2")).isEqualTo("2102");
        assertThat(RectifiableField.CFOP.valueOf(rule, "1")).isEqualTo("1102");
        assertThat(RectifiableField.NCM.valueOf(rule, "2")).isNull();
        assertThat(RectifiableField.CST_PIS.valueOf(rule, "2")).isNull();
        rule.setTaxRule(new ProductTaxRule(null, null, null, null, null, null, null, "02", null, null, null, null, null));
        assertThat(RectifiableField.CST_PIS.valueOf(rule, "2")).isEqualTo("02");
    }

    /** CT-08 / CA-07: saving against a rule does not conflict; the rule edited afterwards, to another value, does. */
    @Test
    void aRuleChangedAfterTheCiencyToAnotherValueConflictsButTheOneTheAnalystSawDoesNot() {
        ProductFiscalRule seen = rule("1102", null);
        ReflectionTestUtils.setField(seen, "createdDate", SAVED.minusDays(3));
        ManualFieldValue manual = manual(RectifiableField.CFOP, "2101", seen);

        assertThat(manual.conflictsWith(seen, "2")).as("the rule the analyst saw").isFalse();

        seen.setCorrectCfop("1556");
        ReflectionTestUtils.setField(seen, "lastModifiedDate", SAVED.plusHours(1));
        assertThat(manual.conflictsWith(seen, "2")).as("edited later to 2556").isTrue();

        seen.setCorrectCfop("1101");
        assertThat(manual.conflictsWith(seen, "2")).as("the rule now says the manual value").isFalse();
    }

    @Test
    void aRuleThatDoesNotFixTheFieldOrAnotherRuleThatDoes() {
        ProductFiscalRule rule = rule("1102", null);
        ManualFieldValue ncm = manual(RectifiableField.NCM, "52081100", rule);
        assertThat(ncm.conflictsWith(rule, "2")).as("the rule does not fix the NCM").isFalse();

        ProductFiscalRule other = rule("1102", "52081300");
        assertThat(ncm.conflictsWith(other, "2")).as("another rule fixing another NCM").isTrue();
    }
}
