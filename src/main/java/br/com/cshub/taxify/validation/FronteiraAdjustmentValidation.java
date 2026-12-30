package br.com.cshub.taxify.validation;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.enumerated.FronteiraAdjustmentMode;
import br.com.cshub.taxify.exception.BadRequestException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.UUID;

/**
 * Entry rules of the manual ICMS adjustment of the Fronteira PE (spec 2026-12-30): the value (AJ-RN-02), the reason (AJ-RN-03) and
 * the ids and period the screen sends. The rules that need the note or the stored adjustments live in the service.
 */
@Component
public class FronteiraAdjustmentValidation {

    public static final String VALUE_INVALID = "error.fronteira.adjustment.value.invalid";
    public static final String REASON_REQUIRED = "error.fronteira.adjustment.reason.required";
    static final String BAD_REQUEST = "error.generic.bad.request";

    static final int MIN_REASON = 10;
    static final int MAX_REASON = 500;
    static final int DECIMALS = 2;
    static final BigDecimal MAX_VALUE = new BigDecimal("999999999.99");

    private final MessageService messageService;

    public FronteiraAdjustmentValidation(MessageService messageService) {
        this.messageService = messageService;
    }

    /** The value in scale 2, exactly as informed: {@code ZERAR} is 0,00; {@code VALOR} needs a value from 0 to 999.999.999,99 with up to two decimals. */
    public BigDecimal value(FronteiraAdjustmentMode mode, BigDecimal informed) {
        if (mode == null) {
            throw badRequest();
        }
        if (mode == FronteiraAdjustmentMode.ZERAR) {
            if (informed != null && informed.signum() != 0) {
                throw valueInvalid();
            }
            return BigDecimal.ZERO.setScale(DECIMALS, RoundingMode.UNNECESSARY);
        }
        if (informed == null || informed.signum() < 0 || informed.stripTrailingZeros().scale() > DECIMALS
                || informed.compareTo(MAX_VALUE) > 0) {
            throw valueInvalid();
        }
        return informed.setScale(DECIMALS, RoundingMode.UNNECESSARY);
    }

    /** The reason without spaces at the ends and without control characters (line breaks stay), 10 to 500 characters. */
    public String reason(String informed) {
        String clean = informed == null ? "" : informed.replaceAll("\r\n?", "\n").replaceAll("[\\p{Cntrl}&&[^\n]]", "").strip();
        if (clean.length() < MIN_REASON || clean.length() > MAX_REASON) {
            throw new BadRequestException(REASON_REQUIRED, messageService.getMessage(REASON_REQUIRED));
        }
        return clean;
    }

    public UUID id(String informed) {
        try {
            return UUID.fromString(informed.strip());
        } catch (IllegalArgumentException | NullPointerException e) {
            throw badRequest();
        }
    }

    public YearMonth period(String informed) {
        try {
            return YearMonth.parse(informed.strip());
        } catch (DateTimeParseException | NullPointerException e) {
            throw badRequest();
        }
    }

    private BadRequestException valueInvalid() {
        return new BadRequestException(VALUE_INVALID, messageService.getMessage(VALUE_INVALID));
    }

    private BadRequestException badRequest() {
        return new BadRequestException(BAD_REQUEST, messageService.getMessage(BAD_REQUEST));
    }
}
