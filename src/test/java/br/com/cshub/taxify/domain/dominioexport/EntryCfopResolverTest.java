package br.com.cshub.taxify.domain.dominioexport;

import br.com.cshub.taxify.domain.fiscalrule.ProductFiscalRule;
import br.com.cshub.taxify.domain.fiscalrule.ProductRules;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Spec 2026-12-07: the CFOP of entry of an item (DOM-RN-06 to 08, CT-DOM-01 to 06 and 22). Fictitious data. */
class EntryCfopResolverTest {

    private static final String F1 = "11444777000161";
    private static final String F2 = "12345678000195";

    private static ProductFiscalRule rule(String code, String supplier, String cfop) {
        ProductFiscalRule rule = new ProductFiscalRule(UUID.randomUUID());
        rule.setProductCode(code);
        rule.setSupplierDocument(supplier);
        rule.setCorrectCfop(cfop);
        return rule;
    }

    @Test
    void interstateNoteWithRule2124KeepsTheEntryCfop2124() {
        ProductRules rules = ProductRules.of(List.of(rule("KIT-01", null, "2124")));
        CfopResolution result = EntryCfopResolver.resolve(rules, "KIT-01", F1, "6124", "2");
        assertThat(result.resolved()).isTrue();
        assertThat(result.entryCfop()).isEqualTo("2124");
        assertThat(result.ruleType()).isEqualTo(RuleType.GERAL);
        assertThat(result.ruleCfop()).isEqualTo("2124");
        assertThat(result.supplierCfop()).isEqualTo("6124");
        assertThat(result.idDest()).isEqualTo("2");
    }

    @Test
    void theFirstDigitFollowsTheDestination() {
        ProductRules rules = ProductRules.of(List.of(rule("KIT-01", null, "2124"), rule("LUVA-01", null, "1556")));
        assertThat(EntryCfopResolver.resolve(rules, "KIT-01", F2, "5124", "1").entryCfop()).isEqualTo("1124");
        assertThat(EntryCfopResolver.resolve(rules, "LUVA-01", F2, "5102", "1").entryCfop()).isEqualTo("1556");
        assertThat(EntryCfopResolver.resolve(rules, "LUVA-01", F1, "6102", "2").entryCfop()).isEqualTo("2556");
        assertThat(EntryCfopResolver.resolve(rules, "LUVA-01", F1, "7102", "3").entryCfop()).isEqualTo("3556");
    }

    @Test
    void theSuppliersOwnRuleWinsOverTheGeneralOne() {
        ProductRules rules = ProductRules.of(List.of(rule("LUVA-01", F2, "1556"), rule("LUVA-01", null, "1102")));
        CfopResolution own = EntryCfopResolver.resolve(rules, "LUVA-01", F2, "5102", "1");
        assertThat(own.entryCfop()).isEqualTo("1556");
        assertThat(own.ruleType()).isEqualTo(RuleType.FORNECEDOR);
        CfopResolution general = EntryCfopResolver.resolve(rules, "LUVA-01", F1, "6102", "2");
        assertThat(general.entryCfop()).isEqualTo("2102");
        assertThat(general.ruleType()).isEqualTo(RuleType.GERAL);
    }

    @Test
    void anItemWithoutRuleIsSemRegraAndHasNoCfop() {
        CfopResolution result = EntryCfopResolver.resolve(ProductRules.none(), "PARAF-8", F1, "6102", "2");
        assertThat(result.failure()).isEqualTo(ExclusionReason.SEM_REGRA);
        assertThat(result.entryCfop()).isNull();
    }

    @Test
    void aRuleRegisteredWithAnExitCfopIsInvalidAndNeverConverted() {
        ProductRules rules = ProductRules.of(List.of(rule("CABO-01", null, "5102"), rule("FIO-01", null, "6102"),
                rule("TUBO-01", null, "7102"), rule("RUIM-01", null, "12"), rule("RUIM-02", null, "ABCD")));
        for (String code : List.of("CABO-01", "FIO-01", "TUBO-01", "RUIM-01", "RUIM-02")) {
            CfopResolution result = EntryCfopResolver.resolve(rules, code, F1, "5102", "1");
            assertThat(result.failure()).as(code).isEqualTo(ExclusionReason.REGRA_INVALIDA);
            assertThat(result.entryCfop()).as(code).isNull();
        }
        assertThat(EntryCfopResolver.resolve(rules, "CABO-01", F1, "5102", "1").ruleCfop()).isEqualTo("5102");
    }

    @Test
    void aMissingOrInvalidIdDestIsSemIdDestWithoutGuessingByTheState() {
        ProductRules rules = ProductRules.of(List.of(rule("KIT-01", null, "1124")));
        for (String idDest : new String[]{null, "", "0", "4", "9", "12", "x"}) {
            assertThat(EntryCfopResolver.resolve(rules, "KIT-01", F1, "6124", idDest).failure())
                    .as("idDest " + idDest).isEqualTo(ExclusionReason.SEM_IDDEST);
        }
    }

    /** CT-DOM-22: every rule with a CFOP 1xxx to 3xxx x idDest 1 to 3 gives [123]\d{3}, the first digit being the idDest. */
    @Test
    void propertyEveryEntryRuleAndEveryDestinationGivesAnEntryCfopWithTheDestinationDigit() {
        for (int first = 1; first <= 3; first++) {
            for (int operation = 0; operation < 1000; operation++) {
                String cfop = first + String.format("%03d", operation);
                ProductRules rules = ProductRules.of(List.of(rule("P", null, cfop)));
                for (int idDest = 1; idDest <= 3; idDest++) {
                    CfopResolution result = EntryCfopResolver.resolve(rules, "P", F1, "5102", String.valueOf(idDest));
                    assertThat(result.entryCfop()).matches("[123]\\d{3}");
                    assertThat(result.entryCfop().charAt(0)).isEqualTo((char) ('0' + idDest));
                    assertThat(result.entryCfop().substring(1)).isEqualTo(cfop.substring(1));
                }
            }
        }
    }

    @Test
    void isEntryCfopOnlyAcceptsFourDigitsStartingWith123() {
        assertThat(EntryCfopResolver.isEntryCfop("1556")).isTrue();
        assertThat(EntryCfopResolver.isEntryCfop("3949")).isTrue();
        for (String bad : new String[]{null, "", "5102", "6124", "7101", "0102", "155", "15567", "15 6", "A556"}) {
            assertThat(EntryCfopResolver.isEntryCfop(bad)).as(String.valueOf(bad)).isFalse();
        }
    }
}
