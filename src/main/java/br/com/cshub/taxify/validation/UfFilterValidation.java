package br.com.cshub.taxify.validation;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.fiscaldocument.UfFilter;
import br.com.cshub.taxify.exception.BadRequestException;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Entry rule of the Fronteira UF filter (spec 2026-12-30, FR-UF-10): {@link UfFilter} reads it; a value that is not a UF
 * is a 400 with {@code value} at the top of the body.
 */
@Component
public class UfFilterValidation {

    static final String INVALID = "error.ufFilter.invalid";

    private final MessageService messageService;

    public UfFilterValidation(MessageService messageService) {
        this.messageService = messageService;
    }

    public UfFilter check(Collection<String> ufs) {
        try {
            return UfFilter.of(ufs);
        } catch (UfFilter.Invalid invalid) {
            String value = invalid.invalidValues().get(0);
            Map<String, Object> extras = new LinkedHashMap<>();
            extras.put("value", value);
            throw new BadRequestException(INVALID, messageService.getMessage(INVALID, value), extras);
        }
    }
}
