package br.com.cshub.taxify.domain.capture.nsu;

import br.com.cshub.taxify.enumerated.ReadFailureReason;

import java.util.regex.Pattern;

/**
 * One document of the cursor capture that was not read (N2-RN-30): the reason of the closed list, the local name of the
 * root element (a schema name, only when it fits {@link #ROOT_PATTERN}), the NSU when it is known (a single call) and,
 * for {@code INGESTION_REJECTED}, the ingestion's own reason. Nothing else about the document - no content, key, CNPJ,
 * file name or exception message.
 */
public record ReadFailure(ReadFailureReason reason, String rootElement, Long nsu, String ingestionReason) {

    public static final Pattern ROOT_PATTERN = Pattern.compile("^[A-Za-z][A-Za-z0-9]{0,39}$");
    private static final Pattern INGESTION_REASON = Pattern.compile("^[A-Z_]{1,40}$");

    public ReadFailure {
        rootElement = sanitizeRoot(rootElement);
        ingestionReason = ingestionReason != null && INGESTION_REASON.matcher(ingestionReason).matches() ? ingestionReason : null;
    }

    public static ReadFailure of(ReadFailureReason reason, String rootElement) {
        return new ReadFailure(reason, rootElement, null, null);
    }

    public ReadFailure withNsu(Long nsu) {
        return new ReadFailure(reason, rootElement, nsu, ingestionReason);
    }

    /** The name only when it is a plain schema name; anything else is dropped (N2-RN-30). */
    public static String sanitizeRoot(String name) {
        return name != null && ROOT_PATTERN.matcher(name).matches() ? name : null;
    }
}
