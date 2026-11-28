package br.com.cshub.taxify.validation;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.reform.simulation.ClassCodePeriod;
import br.com.cshub.taxify.domain.reform.simulation.IbsCbsSimulationInput;
import br.com.cshub.taxify.dto.reform.IbsCbsSimulationRequestDTO;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ReloadableResourceBundleMessageSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** CA-RN-01, CA-RN-02 and the 400 of CA-RN-04 (spec 2026-11-28): CT-CA-12 and CT-CA-14 to CT-CA-18. */
class IbsCbsSimulationValidationTest {

    private final IbsCbsSimulationValidation validation = new IbsCbsSimulationValidation(messages());

    @BeforeEach
    void portuguese() {
        LocaleContextHolder.setLocale(Locale.forLanguageTag("pt-BR"));
    }

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void normalizesAValidInput() {
        IbsCbsSimulationInput input = validation.checkInput(body(2026, "1000", " 200010 ", "", "2026-03-10"));
        assertThat(input.year()).isEqualTo(2026);
        assertThat(input.amount()).isEqualTo(new BigDecimal("1000.00"));
        assertThat(input.classCode()).isEqualTo("200010");
        assertThat(input.ncm()).isNull();
        assertThat(input.operationDate()).isEqualTo(LocalDate.of(2026, 3, 10));
    }

    @Test
    void trailingZerosAreNotExtraPlaces() {
        assertThat(validation.checkInput(body(2026, "10.500", null, "10063021", null)).amount()).isEqualTo(new BigDecimal("10.50"));
    }

    @Test
    void ct14YearOutOfRange() {
        for (Integer year : new Integer[]{2025, 2041, null}) {
            assertInvalid(body(year, "1000.00", null, "10063021", null), "error.reform.simulation.year.invalid", "year");
        }
    }

    @Test
    void ct15AmountInvalidIsNeverRounded() {
        for (String amount : new String[]{"0", "-1", "10.005", "10000000000.00", null}) {
            assertInvalid(body(2026, amount, null, "10063021", null), "error.reform.simulation.amount.invalid", "amount");
        }
        assertThat(validation.checkInput(body(2026, "9999999999.99", null, "10063021", null)).amount())
                .isEqualTo(new BigDecimal("9999999999.99"));
    }

    @Test
    void ct16CodesWithTheWrongFormat() {
        assertInvalid(body(2026, "1000.00", "20001", null, null), "error.reform.simulation.class.code.invalid", "classCode");
        assertInvalid(body(2026, "1000.00", "20001A", null, null), "error.reform.simulation.class.code.invalid", "classCode");
        assertInvalid(body(2026, "1000.00", null, "1006.30.21", null), "error.reform.simulation.ncm.invalid", "ncm");
        assertInvalid(body(2026, "1000.00", null, "1006302", null), "error.reform.simulation.ncm.invalid", "ncm");
    }

    @Test
    void ct17NeitherCodeNorNcm() {
        BadRequestException error = catchThrowableOfType(BadRequestException.class,
                () -> validation.checkInput(body(2026, "1000.00", " ", null, null)));
        assertThat(error.getCode()).isEqualTo("error.reform.simulation.code.required");
        assertThat(error.getMessage()).isEqualTo("Informe o cClassTrib ou o NCM.");
        assertThat(error.getExtras()).isEmpty();
    }

    @Test
    void ct18DateOutsideTheYearOrMalformed() {
        for (String date : new String[]{"2027-01-01", "2026-02-30", "10/03/2026", "2026-3-10"}) {
            assertInvalid(body(2026, "1000.00", null, "10063021", date), "error.reform.simulation.date.invalid", "operationDate");
        }
    }

    @Test
    void noBodyIsAnInvalidYear() {
        BadRequestException error = catchThrowableOfType(BadRequestException.class, () -> validation.checkInput(null));
        assertThat(error.getCode()).isEqualTo("error.reform.simulation.year.invalid");
    }

    @Test
    void ct12DateRequiredBringsThePeriodsAtTheTop() {
        BadRequestException error = validation.dateRequired(List.of(new ClassCodePeriod(LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 6, 30), "200", new BigDecimal("40"), new BigDecimal("60"))));
        assertThat(error.getCode()).isEqualTo("error.reform.simulation.date.required");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> periods = (List<Map<String, Object>>) error.getExtras().get("periods");
        assertThat(periods).hasSize(1);
        assertThat(periods.getFirst()).containsEntry("validFrom", LocalDate.of(2026, 1, 1))
                .containsEntry("validTo", LocalDate.of(2026, 6, 30))
                .containsEntry("cst", "200")
                .containsEntry("ibsReduction", new BigDecimal("40.0000"))
                .containsEntry("cbsReduction", new BigDecimal("60.0000"));
    }

    @Test
    void disabledIsA404() {
        ResourceNotFoundException error = validation.disabled();
        assertThat(error.getCode()).isEqualTo("error.reform.simulation.disabled");
        assertThat(error.getMessage()).isEqualTo("Recurso não encontrado.");
    }

    private void assertInvalid(IbsCbsSimulationRequestDTO body, String code, String field) {
        BadRequestException error = catchThrowableOfType(BadRequestException.class, () -> validation.checkInput(body));
        assertThat(error).as(code + " for " + body).isNotNull();
        assertThat(error.getCode()).isEqualTo(code);
        assertThat(error.getExtras()).containsEntry("invalidField", field);
        assertThat(error.getMessage()).doesNotStartWith("error.");
    }

    private static IbsCbsSimulationRequestDTO body(Integer year, String amount, String classCode, String ncm, String date) {
        return new IbsCbsSimulationRequestDTO(year, amount == null ? null : new BigDecimal(amount), classCode, ncm, date);
    }

    static MessageService messages() {
        ReloadableResourceBundleMessageSource source = new ReloadableResourceBundleMessageSource();
        source.setBasenames("classpath:/i18n/fields", "classpath:/i18n/errors", "classpath:/i18n/messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        source.setDefaultLocale(Locale.forLanguageTag("pt-BR"));
        return new MessageService(source);
    }
}
