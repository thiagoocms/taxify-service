package br.com.cshub.taxify.validation;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.obligation.CompanyObligation;
import br.com.cshub.taxify.dto.obligation.MonthClosingDTOs;
import br.com.cshub.taxify.enumerated.ObligationStatus;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Entry rules of the month closing (FM-RN-08, section 4.4): the competence, the marking (status, amount with up to 2 places,
 * date not in the future, notes) and the not-found/conflict answers of the obligation. A text amount is parsed here and never
 * rounded: 3 places is a 400.
 */
@Component
public class MonthClosingValidation {

    static final String COMPETENCE_INVALID = "error.obligation.competence.invalid";
    static final String COMPETENCE_FUTURE = "error.obligation.competence.future";
    static final String STATUS_INVALID = "error.obligation.status.invalid";
    static final String AMOUNT_INVALID = "error.obligation.amount.invalid";
    static final String DONE_DATE_INVALID = "error.obligation.done.date.invalid";
    static final String NOTES_INVALID = "error.obligation.notes.invalid";
    static final String NOT_APPLICABLE = "error.obligation.not.applicable";
    static final String TYPE_NOT_FOUND = "error.obligation.type.not.found";
    static final String CONFLICT = "error.obligation.conflict";
    static final String SETTING_CONFLICT = "error.obligation.setting.conflict";

    private static final Pattern AMOUNT = Pattern.compile("\\d{1,15}(\\.\\d{1,2})?");

    private final MessageService messageService;
    private final Clock clock;

    public MonthClosingValidation(MessageService messageService, Clock clock) {
        this.messageService = messageService;
        this.clock = clock;
    }

    /** "AAAA-MM"; blank = the previous month (as the assessment). */
    public YearMonth competenceOrPrevious(String competence) {
        return competenceOr(competence, YearMonth.now(clock).minusMonths(1));
    }

    /** "AAAA-MM"; blank = the given default. */
    public YearMonth competenceOr(String competence, YearMonth fallback) {
        if (competence == null || competence.isBlank()) {
            return fallback;
        }
        try {
            return YearMonth.parse(competence.strip());
        } catch (DateTimeParseException e) {
            throw new BadRequestException(COMPETENCE_INVALID, messageService.getMessage(COMPETENCE_INVALID));
        }
    }

    /** The current month in Recife. */
    public YearMonth currentMonth() {
        return YearMonth.now(clock);
    }

    /** Marking a competence after the current month is refused (FM-RN-08). */
    public void checkNotFuture(YearMonth competence) {
        if (competence.isAfter(YearMonth.now(clock))) {
            throw new BadRequestException(COMPETENCE_FUTURE, messageService.getMessage(COMPETENCE_FUTURE));
        }
    }

    /** The marking checked: status DONE, NOT_APPLICABLE or PENDING; amount and date only with a real marking. */
    public Marking checkMarking(MonthClosingDTOs.MarkRequest body) {
        if (body == null || body.status() == null
                || !(body.status().isMarking() || body.status() == ObligationStatus.PENDING)) {
            throw new BadRequestException(STATUS_INVALID, messageService.getMessage(STATUS_INVALID));
        }
        BigDecimal amount = amount(body.amount());
        LocalDate today = LocalDate.now(clock);
        if (body.doneAt() != null && body.doneAt().isAfter(today)) {
            throw new BadRequestException(DONE_DATE_INVALID, messageService.getMessage(DONE_DATE_INVALID));
        }
        String notes = body.notes() == null || body.notes().isBlank() ? null : body.notes().strip();
        if (notes != null && notes.length() > CompanyObligation.NOTES_MAX) {
            throw new BadRequestException(NOTES_INVALID, messageService.getMessage(NOTES_INVALID));
        }
        LocalDate doneAt = body.status() == ObligationStatus.DONE ? (body.doneAt() == null ? today : body.doneAt()) : body.doneAt();
        return new Marking(body.status(), amount, doneAt, notes, body.version());
    }

    /** The checked marking: {@code amount} with 2 places, {@code doneAt} filled for DONE. */
    public record Marking(ObligationStatus status, BigDecimal amount, LocalDate doneAt, String notes, Long version) {
    }

    public ResourceNotFoundException notApplicable() {
        return new ResourceNotFoundException(NOT_APPLICABLE, messageService.getMessage(NOT_APPLICABLE));
    }

    public ResourceNotFoundException typeNotFound() {
        return new ResourceNotFoundException(TYPE_NOT_FOUND, messageService.getMessage(TYPE_NOT_FOUND));
    }

    /** 409: another writer made the same setting at the same time. */
    public ConflictException settingConflict() {
        return new ConflictException(SETTING_CONFLICT, messageService.getMessage(SETTING_CONFLICT));
    }

    /** 409 with the version now stored ({@code null} when there is no marking) at the top of the body. */
    public ConflictException conflict(Long currentVersion) {
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("currentVersion", currentVersion);
        return new ConflictException(CONFLICT, messageService.getMessage(CONFLICT), extras);
    }

    private BigDecimal amount(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String value = text.strip();
        if (!AMOUNT.matcher(value).matches()) {
            throw new BadRequestException(AMOUNT_INVALID, messageService.getMessage(AMOUNT_INVALID));
        }
        return new BigDecimal(value).setScale(CompanyObligation.AMOUNT_SCALE);
    }
}
