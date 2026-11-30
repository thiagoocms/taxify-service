package br.com.cshub.taxify.validation;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.dto.obligation.HolidayDTO;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.regex.Pattern;

/** Entry rules of the platform holiday calendar (FM-RN-05): the scope decides which of UF and city is required. */
@Component
public class HolidayValidation {

    static final String INVALID = "error.obligation.holiday.invalid";
    static final String DUPLICATE = "error.obligation.holiday.duplicate";
    static final String NOT_FOUND = "error.obligation.holiday.not.found";
    static final String YEAR_INVALID = "error.obligation.holiday.year.invalid";

    public static final int MIN_YEAR = 2000;
    public static final int MAX_YEAR = 2100;
    private static final int NAME_MAX = 120;
    private static final int SOURCE_MAX = 500;
    private static final Pattern UF = Pattern.compile("[A-Za-z]{2}");
    private static final Pattern CITY = Pattern.compile("\\d{7}");

    private final MessageService messageService;

    public HolidayValidation(MessageService messageService) {
        this.messageService = messageService;
    }

    public int checkYear(Integer year) {
        if (year == null || year < MIN_YEAR || year > MAX_YEAR) {
            throw new BadRequestException(YEAR_INVALID, messageService.getMessage(YEAR_INVALID));
        }
        return year;
    }

    /** The holiday checked: scope UF needs the UF, scope CITY the 7-digit IBGE code, NATIONAL neither. */
    public HolidayDTO check(HolidayDTO body) {
        if (body == null || body.date() == null || body.scope() == null || body.name() == null || body.name().isBlank()
                || body.name().strip().length() > NAME_MAX
                || (body.sourceReference() != null && body.sourceReference().strip().length() > SOURCE_MAX)) {
            throw invalid();
        }
        checkYear(body.date().getYear());
        String uf = body.uf() == null || body.uf().isBlank() ? null : body.uf().strip().toUpperCase(Locale.ROOT);
        String city = body.cityCode() == null || body.cityCode().isBlank() ? null : body.cityCode().strip();
        boolean validScope = switch (body.scope()) {
            case NATIONAL -> uf == null && city == null;
            case UF -> uf != null && UF.matcher(uf).matches() && city == null;
            case CITY -> city != null && CITY.matcher(city).matches() && uf == null;
        };
        if (!validScope) {
            throw invalid();
        }
        String source = body.sourceReference() == null || body.sourceReference().isBlank() ? null : body.sourceReference().strip();
        return new HolidayDTO(null, body.date(), body.scope(), uf, city, body.name().strip(), source);
    }

    public ConflictException duplicate() {
        return new ConflictException(DUPLICATE, messageService.getMessage(DUPLICATE));
    }

    public ResourceNotFoundException notFound() {
        return new ResourceNotFoundException(NOT_FOUND, messageService.getMessage(NOT_FOUND));
    }

    private BadRequestException invalid() {
        return new BadRequestException(INVALID, messageService.getMessage(INVALID));
    }
}
