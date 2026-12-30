package br.com.cshub.taxify.service.fiscalcheck;

import br.com.cshub.taxify.domain.fiscaldocument.FiscalDocumentItem;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import br.com.cshub.taxify.domain.fiscalrule.ProductFiscalRule;
import br.com.cshub.taxify.domain.fiscalrule.ProductRules;
import br.com.cshub.taxify.domain.manualrectification.ManualFieldValue;
import br.com.cshub.taxify.domain.manualrectification.ManualRectificationIndex;
import br.com.cshub.taxify.domain.manualrectification.RectifiableField;
import br.com.cshub.taxify.enumerated.DivergenceSeverity;
import br.com.cshub.taxify.support.TestNotes;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MR-RN-23 and 25 (CT-08, conference): a field with a manual correction is not compared with the rule - only the conflict
 * (the rule changed afterwards, to another value) is a finding, as {@code RULE_MANUAL_CONFLICT}; the fields without manual
 * keep the comparison of before.
 */
class ProductRuleCheckManualTest {

    private static final LocalDateTime SAVED = LocalDateTime.of(2026, 12, 30, 14, 5, 0);

    private final UUID documentId = UUID.randomUUID();
    private final GoodsInvoice note = TestNotes.note(TestNotes.company(TestNotes.COMPANY_CNPJ)).id(documentId)
            .issuer("11222333000181", "Fornecedor").destinationType("2").issuedAt(LocalDateTime.of(2026, 12, 15, 10, 0)).build();
    private final FiscalDocumentItem item = TestNotes.item(1).code("TEC-001").cfop("6101").ncm("52081200").build();

    {
        note.addItem(item);
    }

    private ProductFiscalRule rule(String cfop, String ncm) {
        ProductFiscalRule rule = new ProductFiscalRule(UUID.randomUUID());
        rule.setProductCode("TEC-001");
        rule.setSupplierDocument("11222333000181");
        rule.setCorrectCfop(cfop);
        rule.setCorrectNcm(ncm);
        ReflectionTestUtils.setField(rule, "createdDate", SAVED.minusDays(5));
        return rule;
    }

    private FiscalCheckContext context(ProductFiscalRule rule, ProductFiscalRule acknowledged, ManualFieldValue... manual) {
        return new FiscalCheckContext(UUID.randomUUID(), ProductRules.of(List.of(rule)), Map.of(), ManualRectificationIndex.of(List.of(manual)));
    }

    private ManualFieldValue manual(RectifiableField field, String value, ProductFiscalRule acknowledged) {
        return new ManualFieldValue(documentId, 1, "TEC-001", field, "6101", value, "Motivo da correção (fictício)", acknowledged.getId(),
                SAVED, "Fiscal Um", SAVED);
    }

    @Test
    void withoutManualCorrectionsTheRuleIsComparedAsBefore() {
        ProductFiscalRule rule = rule("1102", "52081300");

        List<FiscalDivergence> found = new ProductRuleCheck().check(item, new FiscalCheckContext(UUID.randomUUID(), ProductRules.of(List.of(rule)), Map.of()));

        assertThat(found).extracting(FiscalDivergence::code).containsExactly(ProductRuleCheck.CFOP, ProductRuleCheck.NCM);
    }

    @Test
    void aManualFieldIsNotComparedWithTheRuleTheAnalystAlreadyDecidedAndTheOthersAre() {
        ProductFiscalRule rule = rule("1102", "52081300");

        List<FiscalDivergence> found = new ProductRuleCheck().check(item, context(rule, rule, manual(RectifiableField.CFOP, "2101", rule)));

        assertThat(found).extracting(FiscalDivergence::code).containsExactly(ProductRuleCheck.NCM);
    }

    @Test
    void theRuleChangedAfterTheAnalystSawItIsTheOnlyFindingOnTheManualField() {
        ProductFiscalRule rule = rule("1556", null);
        ReflectionTestUtils.setField(rule, "lastModifiedDate", SAVED.plusHours(2));

        List<FiscalDivergence> found = new ProductRuleCheck().check(item, context(rule, rule, manual(RectifiableField.CFOP, "2101", rule)));

        assertThat(found).hasSize(1);
        FiscalDivergence conflict = found.get(0);
        assertThat(conflict.code()).isEqualTo(ProductRuleCheck.MANUAL_CONFLICT).isEqualTo("RULE_MANUAL_CONFLICT");
        assertThat(conflict.severity()).isEqualTo(DivergenceSeverity.ERROR);
        assertThat(conflict.field()).isEqualTo("CFOP");
        assertThat(conflict.message()).isEqualTo("CFOP corrigido manualmente para 2101; a regra do produto agora diz 2556");
    }

    @Test
    void aRuleWithoutTheFieldNeverConflicts() {
        ProductFiscalRule rule = rule("1102", null);
        ReflectionTestUtils.setField(rule, "lastModifiedDate", SAVED.plusHours(2));

        List<FiscalDivergence> found = new ProductRuleCheck().check(item, context(rule, rule, manual(RectifiableField.NCM, "52081100", rule)));

        assertThat(found).extracting(FiscalDivergence::code).containsExactly(ProductRuleCheck.CFOP);
    }
}
