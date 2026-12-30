package br.com.cshub.taxify.service.manualrectification;

import br.com.cshub.taxify.domain.manualrectification.RectifiableField;
import br.com.cshub.taxify.dto.fiscalrule.ProductFiscalRuleDTO;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** MR-RN-28 / CT-14: the rule of the supplier changes only the fields corrected now - every other field (and the rates) stays. */
class ManualRuleApplierTest {

    @Test
    void onlyTheCorrectedFieldsOfAnExistingRuleChange() {
        ProductFiscalRuleDTO rule = new ProductFiscalRuleDTO("r1", "c1", "TEC-001", "Tecido", null, "1102", "obs", false, "0", "00", null,
                new BigDecimal("18.0000"), "0300700", "50", null, "01", new BigDecimal("1.6500"), null, null, null, null, "11222333000181");
        Map<RectifiableField, String> changed = new EnumMap<>(RectifiableField.class);
        changed.put(RectifiableField.NCM, "52081100");
        changed.put(RectifiableField.CST_PIS, "02");

        ProductFiscalRuleDTO updated = ManualRuleApplier.withFields(rule, changed);

        assertThat(updated.ncmCorreto()).isEqualTo("52081100");
        assertThat(updated.cstPis()).isEqualTo("02");
        assertThat(updated.cfopCorreto()).isEqualTo("1102");
        assertThat(updated.cstIcms()).isEqualTo("00");
        assertThat(updated.cest()).isEqualTo("0300700");
        assertThat(updated.aliquotaIcms()).isEqualByComparingTo("18");
        assertThat(updated.aliquotaPis()).isEqualByComparingTo("1.65");
        assertThat(updated.observacoes()).isEqualTo("obs");
        assertThat(updated.documentoFornecedor()).isEqualTo("11222333000181");
        assertThat(updated.id()).isEqualTo("r1");
    }
}
