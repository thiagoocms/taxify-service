package br.com.cshub.taxify.integration.sieg;

import br.com.cshub.taxify.enumerated.CaptureStreamCode;
import br.com.cshub.taxify.service.capture.nsu.CursorProviderException;
import br.com.cshub.taxify.support.NsuXmls;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** B-NSU-02: the ZIP of a batch read in memory and the closed list of codes (NSU-RN-21). Never calls the SIEG. */
class SiegNsuProviderTest {

    @Test
    void aBatchZipGivesOneXmlPerEntry() {
        byte[] zip = NsuXmls.zip(List.of(NsuXmls.nfe(NsuXmls.E1, NsuXmls.E2, "2026-11-10T10:00:00-03:00", 1),
                NsuXmls.cfe(), NsuXmls.nfe(NsuXmls.E1, null, "2026-11-10T10:00:00-03:00", 2)));
        assertThat(SiegNsuProvider.xmls(zip, true)).hasSize(3);
    }

    @Test
    void aJsonBodyIsNoDocumentAndABrokenZipFailsTheBatchOnly() {
        assertThat(SiegNsuProvider.xmls("{\"IsSuccess\":false}".getBytes(StandardCharsets.UTF_8), true)).isEmpty();
        byte[] broken = {'P', 'K', 3, 4, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26,
                27, 28, 29, 30};
        assertThatThrownBy(() -> SiegNsuProvider.xmls(broken, true)).isInstanceOf(CursorProviderException.class)
                .satisfies(e -> assertThat(((CursorProviderException) e).code()).isEqualTo(CaptureStreamCode.PROVIDER_BAD_RESPONSE));
        assertThat(SiegNsuProvider.xmls(broken, false)).isEmpty();
    }

    @Test
    void theStatusIsClassifiedByTheClosedList() {
        assertThat(SiegNsuProvider.classify(401)).isEqualTo(CaptureStreamCode.PROVIDER_AUTH_FAILED);
        assertThat(SiegNsuProvider.classify(403)).isEqualTo(CaptureStreamCode.PROVIDER_AUTH_FAILED);
        assertThat(SiegNsuProvider.classify(429)).isEqualTo(CaptureStreamCode.RATE_LIMITED);
        assertThat(SiegNsuProvider.classify(503)).isEqualTo(CaptureStreamCode.PROVIDER_UNAVAILABLE);
        assertThat(SiegNsuProvider.classify(400)).isEqualTo(CaptureStreamCode.PROVIDER_BAD_RESPONSE);
        assertThat(SiegNsuProvider.classify(null)).isEqualTo(CaptureStreamCode.PROVIDER_BAD_RESPONSE);
    }

    @Test
    void theCredentialSlotNeverCarriesTheKey() {
        String scope = SiegFeignClientConfig.scopeOf("chave-ficticia-de-teste");
        assertThat(scope).hasSize(33).startsWith("k").doesNotContain("chave");
        assertThat(SiegFeignClientConfig.scopeOf("chave-ficticia-de-teste")).isEqualTo(scope);
        assertThat(SiegFeignClientConfig.scopeOf("outra-chave")).isNotEqualTo(scope);
    }
}
