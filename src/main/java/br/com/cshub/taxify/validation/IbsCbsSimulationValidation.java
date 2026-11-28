package br.com.cshub.taxify.validation;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.reform.IbsCbsRatePolicy;
import br.com.cshub.taxify.domain.reform.simulation.ClassCodePeriod;
import br.com.cshub.taxify.domain.reform.simulation.IbsCbsSimulationInput;
import br.com.cshub.taxify.dto.reform.IbsCbsSimulationRequestDTO;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Entry rules of the Calculadora de IBS/CBS (spec 2026-11-28, CA-RN-01 and CA-RN-02), in this order: year, amount,
 * cClassTrib, NCM, operation date and "cClassTrib or NCM". Each field error is a 400 with its code and
 * {@code invalidField} at the top of the body; nothing is rounded. Also the 404 of the flag and the 400 of CA-RN-04
 * when the code changes within the year ({@code periods} at the top).
 */
@Component
public class IbsCbsSimulationValidation {

    public static final String DISABLED = "error.reform.simulation.disabled";
    static final String YEAR_INVALID = "error.reform.simulation.year.invalid";
    static final String AMOUNT_INVALID = "error.reform.simulation.amount.invalid";
    static final String CLASS_CODE_INVALID = "error.reform.simulation.class.code.invalid";
    static final String NCM_INVALID = "error.reform.simulation.ncm.invalid";
    static final String DATE_INVALID = "error.reform.simulation.date.invalid";
    static final String CODE_REQUIRED = "error.reform.simulation.code.required";
    static final String DATE_REQUIRED = "error.reform.simulation.date.required";

    /** 9.999.999.999,99 - the largest amount accepted. */
    static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999999.99");
    private static final int AMOUNT_PLACES = 2;
    private static final int REDUCTION_PLACES = 4;
    private static final Pattern CLASS_CODE = Pattern.compile("\\d{6}");
    private static final Pattern NCM = Pattern.compile("\\d{8}");
    private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    private final MessageService messageService;

    public IbsCbsSimulationValidation(MessageService messageService) {
        this.messageService = messageService;
    }

    /** CA-RN-01: the flag off answers 404, as if the route did not exist. */
    public ResourceNotFoundException disabled() {
        return new ResourceNotFoundException(DISABLED, messageService.getMessage(DISABLED));
    }

    /** CA-RN-02: the checked and normalized input (amount with 2 places, codes trimmed, blank = not informed). */
    public IbsCbsSimulationInput checkInput(IbsCbsSimulationRequestDTO body) {
        IbsCbsSimulationRequestDTO request = body == null ? new IbsCbsSimulationRequestDTO(null, null, null, null, null) : body;
        int year = checkYear(request.year());
        BigDecimal amount = checkAmount(request.amount());
        String classCode = checkCode(request.classCode(), CLASS_CODE, CLASS_CODE_INVALID, "classCode");
        String ncm = checkCode(request.ncm(), NCM, NCM_INVALID, "ncm");
        LocalDate operationDate = checkDate(request.operationDate(), year);
        if (classCode == null && ncm == null) {
            throw new BadRequestException(CODE_REQUIRED, messageService.getMessage(CODE_REQUIRED));
        }
        return new IbsCbsSimulationInput(year, amount, classCode, ncm, operationDate);
    }

    /** CA-RN-04: without the date, the code changes within the year - the periods of the year at the top of the body. */
    public BadRequestException dateRequired(List<ClassCodePeriod> periods) {
        List<Map<String, Object>> body = periods.stream().map(IbsCbsSimulationValidation::periodBody).toList();
        return new BadRequestException(DATE_REQUIRED, messageService.getMessage(DATE_REQUIRED), Map.of("periods", body));
    }

    private int checkYear(Integer year) {
        if (year == null || year < IbsCbsRatePolicy.MIN_YEAR || year > IbsCbsRatePolicy.MAX_YEAR) {
            throw invalid(YEAR_INVALID, "year");
        }
        return year;
    }

    /** Greater than zero, at most 9.999.999.999,99 and at most 2 places (10.005 is refused, never rounded). */
    private BigDecimal checkAmount(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || amount.compareTo(MAX_AMOUNT) > 0
                || amount.stripTrailingZeros().scale() > AMOUNT_PLACES) {
            throw invalid(AMOUNT_INVALID, "amount");
        }
        return amount.setScale(AMOUNT_PLACES, RoundingMode.UNNECESSARY);
    }

    private String checkCode(String value, Pattern format, String code, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.strip();
        if (!format.matcher(trimmed).matches()) {
            throw invalid(code, field);
        }
        return trimmed;
    }

    private LocalDate checkDate(String value, int year) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.strip();
        try {
            if (!ISO_DATE.matcher(trimmed).matches()) {
                throw invalid(DATE_INVALID, "operationDate");
            }
            LocalDate date = LocalDate.parse(trimmed);
            if (date.getYear() != year) {
                throw invalid(DATE_INVALID, "operationDate");
            }
            return date;
        } catch (DateTimeParseException e) {
            throw invalid(DATE_INVALID, "operationDate");
        }
    }

    private BadRequestException invalid(String code, String field) {
        return new BadRequestException(code, messageService.getMessage(code), Map.of("invalidField", field));
    }

    /** {@code {validFrom, validTo, cst, ibsReduction, cbsReduction}}; LinkedHashMap keeps the order and the nulls. */
    private static Map<String, Object> periodBody(ClassCodePeriod period) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("validFrom", period.validFrom());
        body.put("validTo", period.validTo());
        body.put("cst", period.cst());
        body.put("ibsReduction", scaled(period.ibsReduction()));
        body.put("cbsReduction", scaled(period.cbsReduction()));
        return body;
    }

    private static BigDecimal scaled(BigDecimal value) {
        return value == null ? null : value.setScale(REDUCTION_PLACES, RoundingMode.HALF_UP);
    }
}
