package br.com.cshub.taxify.service.fronteira;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.enumerated.FronteiraAdjustmentMode;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.validation.FronteiraAdjustmentValidation;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** AJ-RN-02 and 03 (CT-14): the value and the reason, before the database is read. */
class FronteiraAdjustmentValidationTest {

    private final MessageService messages = mock(MessageService.class);
    private final FronteiraAdjustmentValidation validation = new FronteiraAdjustmentValidation(messages);

    FronteiraAdjustmentValidationTest() {
        when(messages.getMessage(anyString())).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void zeroingTakesNullOrZeroAndNothingElse() {
        assertThat(validation.value(FronteiraAdjustmentMode.ZERAR, null)).isEqualTo(new BigDecimal("0.00"));
        assertThat(validation.value(FronteiraAdjustmentMode.ZERAR, BigDecimal.ZERO)).isEqualTo(new BigDecimal("0.00"));
        assertThatThrownBy(() -> validation.value(FronteiraAdjustmentMode.ZERAR, new BigDecimal("5.00")))
                .isInstanceOf(BadRequestException.class).extracting("code").isEqualTo("error.fronteira.adjustment.value.invalid");
    }

    @Test
    void aValueNeedsZeroOrMoreWithTwoDecimalsAtMostAndIsNeverRounded() {
        assertThat(validation.value(FronteiraAdjustmentMode.VALOR, new BigDecimal("40"))).isEqualTo(new BigDecimal("40.00"));
        assertThat(validation.value(FronteiraAdjustmentMode.VALOR, new BigDecimal("10.500"))).isEqualTo(new BigDecimal("10.50"));
        assertThat(validation.value(FronteiraAdjustmentMode.VALOR, new BigDecimal("999999999.99"))).isEqualTo(new BigDecimal("999999999.99"));
        assertThat(validation.value(FronteiraAdjustmentMode.VALOR, BigDecimal.ZERO)).isEqualTo(new BigDecimal("0.00"));
        for (String bad : new String[]{"-1.00", "10.005", "1000000000.00"}) {
            assertThatThrownBy(() -> validation.value(FronteiraAdjustmentMode.VALOR, new BigDecimal(bad)))
                    .as(bad).isInstanceOf(BadRequestException.class).extracting("code").isEqualTo("error.fronteira.adjustment.value.invalid");
        }
        assertThatThrownBy(() -> validation.value(FronteiraAdjustmentMode.VALOR, null))
                .isInstanceOf(BadRequestException.class).extracting("code").isEqualTo("error.fronteira.adjustment.value.invalid");
    }

    @Test
    void theReasonIsTrimmedWithoutControlCharactersAndTenToFiveHundredLong() {
        assertThat(validation.reason("  Benefício fiscal conforme decreto \t\u0007 fictício  ")).isEqualTo("Benefício fiscal conforme decreto  fictício");
        assertThat(validation.reason("linha um\r\nlinha dois")).isEqualTo("linha um\nlinha dois");
        assertThat(validation.reason("x".repeat(500))).hasSize(500);
        for (String bad : new String[]{null, "", "   curto  ", "123456789", "x".repeat(501), "\u0007\u0007" + " ".repeat(20)}) {
            assertThatThrownBy(() -> validation.reason(bad)).as(String.valueOf(bad))
                    .isInstanceOf(BadRequestException.class).extracting("code").isEqualTo("error.fronteira.adjustment.reason.required");
        }
    }
}
