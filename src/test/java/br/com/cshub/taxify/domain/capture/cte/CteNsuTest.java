package br.com.cshub.taxify.domain.capture.cte;

import br.com.cshub.taxify.config.SefazCteProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** CTD-RN-04 and 07: the NSU of 15 digits compared as a number, never back; the wait never below one hour. */
class CteNsuTest {

    @Test
    void parsesFifteenDigitsAndComparesAsANumber() {
        assertThat(CteNsu.parse("000000000000120")).isEqualTo(new CteNsu(120));
        assertThat(CteNsu.parse(" 120 ")).isEqualTo(new CteNsu(120));
        assertThat(CteNsu.parse("000000000001000").isAfter(CteNsu.parse("999"))).isTrue();
        assertThat(new CteNsu(1000).text()).isEqualTo("000000000001000");
        assertThat(CteNsu.ZERO.text()).isEqualTo("000000000000000");
    }

    @Test
    void anythingElseIsNoNsu() {
        assertThat(CteNsu.parse(null)).isNull();
        assertThat(CteNsu.parse("")).isNull();
        assertThat(CteNsu.parse("12a")).isNull();
        assertThat(CteNsu.parse("1234567890123456")).isNull();
        assertThat(CteNsu.parseOrZero("x")).isEqualTo(CteNsu.ZERO);
        assertThatThrownBy(() -> new CteNsu(-1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void neverMovesBack() {
        // CT-04: 656 with ultNSU 300 over 100 moves; CT-05: 50 over 100 stays at 100
        assertThat(new CteNsu(100).advancedTo(new CteNsu(300))).isEqualTo(new CteNsu(300));
        assertThat(new CteNsu(100).advancedTo(new CteNsu(50))).isEqualTo(new CteNsu(100));
        assertThat(new CteNsu(100).advancedTo(null)).isEqualTo(new CteNsu(100));
    }

    @Test
    void theWaitIsNeverBelowAnHour() {
        SefazCteProperties properties = new SefazCteProperties();
        assertThat(properties.effectiveWaitMinutes()).isEqualTo(65);
        properties.setWaitMinutes(30);
        assertThat(properties.effectiveWaitMinutes()).isEqualTo(60);
        properties.setWaitMinutes(90);
        assertThat(properties.effectiveWaitMinutes()).isEqualTo(90);
    }

    @Test
    void endpointAndAmbientFollowProduction() {
        SefazCteProperties properties = new SefazCteProperties();
        assertThat(properties.endpoint()).isEqualTo("https://www1.cte.fazenda.gov.br/CTeDistribuicaoDFe/CTeDistribuicaoDFe.asmx");
        assertThat(properties.tpAmb()).isEqualTo("1");
        properties.setProduction(false);
        assertThat(properties.endpoint()).isEqualTo("https://hom1.cte.fazenda.gov.br/CTeDistribuicaoDFe/CTeDistribuicaoDFe.asmx");
        assertThat(properties.tpAmb()).isEqualTo("2");
    }

    @Test
    void countersAddUp() {
        CteRunCounters a = new CteRunCounters(3, 1, 2, 0, 0, 0, false, 0);
        CteRunCounters b = new CteRunCounters(0, 0, 0, 2, 1, 1, false, 0);
        CteRunCounters sum = a.plus(b).withNsuJumped().withLostLease();
        assertThat(sum).isEqualTo(new CteRunCounters(3, 1, 2, 2, 1, 1, true, 1));
        assertThat(sum.moved()).isTrue();
        assertThat(b.moved()).isFalse();
    }
}
