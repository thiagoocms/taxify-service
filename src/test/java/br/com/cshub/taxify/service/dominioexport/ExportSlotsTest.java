package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.domain.dominioexport.AccumulatorScope;
import br.com.cshub.taxify.domain.dominioexport.AccumulatorTable;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** DOM-RN-23 (CT-DOM-16) and DOM-RN-12/28 (CT-DOM-10): the slots of one instance and the accumulator that prevails. */
class ExportSlotsTest {

    @Test
    void theThirdExportIsRefusedAndAFreedSlotIsReusable() {
        ExportSlots slots = new ExportSlots(2);
        assertThat(slots.tryAcquire()).isTrue();
        assertThat(slots.tryAcquire()).isTrue();
        assertThat(slots.tryAcquire()).isFalse();
        assertThat(slots.inUse()).isEqualTo(2);
        slots.release();
        assertThat(slots.tryAcquire()).isTrue();
    }

    @Test
    void zeroSlotsRefuseEveryExport() {
        assertThat(new ExportSlots(0).tryAcquire()).isFalse();
        assertThat(new ExportSlots(-1).tryAcquire()).isFalse();
    }

    @Test
    void theCompanysAccumulatorPrevailsOverTheFirms() {
        AccumulatorTable table = new AccumulatorTable(Map.of("1556", "15"), Map.of("1556", "12", "2124", "30"));
        assertThat(table.find("1556")).hasValueSatisfying(found -> {
            assertThat(found.code()).isEqualTo("15");
            assertThat(found.scope()).isEqualTo(AccumulatorScope.COMPANY);
        });
        assertThat(table.find("2124")).hasValueSatisfying(found -> {
            assertThat(found.code()).isEqualTo("30");
            assertThat(found.scope()).isEqualTo(AccumulatorScope.FIRM);
        });
        assertThat(table.find("1102")).isEmpty();
        assertThat(new AccumulatorTable(Map.of(), Map.of("1556", "12")).find("1556").orElseThrow().code()).isEqualTo("12");
    }
}
