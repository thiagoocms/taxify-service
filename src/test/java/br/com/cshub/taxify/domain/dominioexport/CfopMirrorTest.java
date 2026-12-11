package br.com.cshub.taxify.domain.dominioexport;

import br.com.cshub.taxify.domain.dominioexport.CfopMirror.Status;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** XES-RN-08 and CT-XES-04. */
class CfopMirrorTest {

    @Test
    void everyEntryCfopMirrorsToTheExitOneWithTheSameOperation() {
        for (int cfop = 1000; cfop <= 3999; cfop++) {
            CfopMirror.Result result = CfopMirror.mirror(String.valueOf(cfop));
            assertThat(result.status()).isEqualTo(Status.MIRRORED);
            assertThat(result.mirror()).isEqualTo(String.valueOf(cfop + 4000)).matches("^[567]\\d{3}$");
        }
    }

    @Test
    void theExamplesOfTheSpec() {
        assertThat(CfopMirror.mirror("2124").mirror()).isEqualTo("6124");
        assertThat(CfopMirror.mirror("1556").mirror()).isEqualTo("5556");
        assertThat(CfopMirror.mirror("3102").mirror()).isEqualTo("7102");
        assertThat(CfopMirror.mirror(" 2124 ").mirror()).isEqualTo("6124");
    }

    @Test
    void exitCfopsAreRefusedAsExit() {
        for (int cfop = 5000; cfop <= 7999; cfop++) {
            assertThat(CfopMirror.mirror(String.valueOf(cfop)).status()).isEqualTo(Status.EXIT_CFOP);
        }
    }

    @Test
    void anythingElseIsInvalidAndNeverCorrected() {
        for (String cfop : new String[]{"0124", "4124", "8124", "9124", "212", "21A4", "21244", "", " ", null}) {
            CfopMirror.Result result = CfopMirror.mirror(cfop);
            assertThat(result.status()).as(String.valueOf(cfop)).isEqualTo(Status.INVALID);
            assertThat(result.mirror()).isNull();
        }
    }
}
