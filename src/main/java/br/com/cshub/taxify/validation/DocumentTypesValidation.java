package br.com.cshub.taxify.validation;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.enumerated.FiscalDocumentType;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.repository.FiscalDocumentSearchFilter;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Entry rule of the {@code documentTypes} of the notes screen (NSU-RN-33 a): {@code NFE}, {@code NFCE}, {@code CTE} in
 * any case; null or empty = the three. Another value is a 400 {@code error.document.filter.invalid} with
 * {@code invalidField = documentTypes} at the top of the body.
 */
@Component
public class DocumentTypesValidation {

    static final String INVALID = "error.document.filter.invalid";

    private final MessageService messageService;

    public DocumentTypesValidation(MessageService messageService) {
        this.messageService = messageService;
    }

    public Set<FiscalDocumentType> check(Collection<String> values) {
        Set<FiscalDocumentType> types = EnumSet.noneOf(FiscalDocumentType.class);
        if (values == null) {
            return types;
        }
        for (String value : values) {
            FiscalDocumentType type = parse(value);
            if (type == null || !FiscalDocumentSearchFilter.SCREEN_TYPES.contains(type)) {
                throw new BadRequestException(INVALID, messageService.getMessage(INVALID), Map.of("invalidField", "documentTypes"));
            }
            types.add(type);
        }
        return types;
    }

    private static FiscalDocumentType parse(String value) {
        if (value == null) {
            return null;
        }
        try {
            return FiscalDocumentType.valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
