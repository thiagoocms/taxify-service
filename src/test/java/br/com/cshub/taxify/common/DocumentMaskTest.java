package br.com.cshub.taxify.common;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DocumentMaskTest {

    @Test
    void aCpfShowsOnlyItsMiddleAndACnpjStaysAsItIs() {
        assertThat(DocumentMask.mask("11144477735")).isEqualTo("***.444.777-**");
        assertThat(DocumentMask.mask("111.444.777-35")).isEqualTo("***.444.777-**");
        assertThat(DocumentMask.mask("11444777000161")).isEqualTo("11444777000161");
        assertThat(DocumentMask.mask(null)).isNull();
    }

    @Test
    void forPrintFormatsTheCnpjInFullMasksTheCpfAndLeavesOthersAlone() {
        assertThat(DocumentMask.forPrint("11444777000161")).isEqualTo("11.444.777/0001-61");
        assertThat(DocumentMask.forPrint("11144477735")).isEqualTo("***.444.777-**");
        assertThat(DocumentMask.forPrint("ABC123")).isEqualTo("ABC123");
        assertThat(DocumentMask.forPrint(" ")).isNull();
        assertThat(DocumentMask.forPrint(null)).isNull();
    }
}
