package br.com.cshub.taxify.domain.capture.nsu;

import br.com.cshub.taxify.enumerated.ReadFailureReason;

import java.util.regex.Pattern;

/**
 * One document of the cursor capture that was not read (N2-RN-30): the reason of the closed list, the local name of the
 * root element (a schema name, only when it fits {@link #ROOT_PATTERN}), its namespace URI (truncated; it names the
 * municipal layout of an unread NFS-e), the NSU when it is known (a single call) and, for {@code INGESTION_REJECTED},
 * the ingestion's own reason. Nothing else about the document - no content, key, CNPJ, file name or exception message.
 */
public record ReadFailure(ReadFailureReason reason, String rootElement, String rootNamespace, Long nsu,
                          String ingestionReason) {

    public static final Pattern ROOT_PATTERN = Pattern.compile("^[A-Za-z][A-Za-z0-9_.-]{0,39}$");
    public static final int NAMESPACE_MAX = 120;
    private static final Pattern NAMESPACE_PATTERN = Pattern.compile("^https?://[a-z0-9.-]+(/[A-Za-z0-9._-]*)*$");
    private static final Pattern LONG_DIGITS = Pattern.compile("\\d{11,}");
    private static final int NAMESPACE_MAX_SEGMENTS = 4;
    private static final Pattern INGESTION_REASON = Pattern.compile("^[A-Z_]{1,40}$");

    public ReadFailure {
        rootElement = sanitizeRoot(rootElement);
        rootNamespace = sanitizeNamespace(rootNamespace);
        ingestionReason = ingestionReason != null && INGESTION_REASON.matcher(ingestionReason).matches() ? ingestionReason : null;
    }

    public ReadFailure(ReadFailureReason reason, String rootElement, Long nsu, String ingestionReason) {
        this(reason, rootElement, null, nsu, ingestionReason);
    }

    public static ReadFailure of(ReadFailureReason reason, String rootElement) {
        return new ReadFailure(reason, rootElement, null, null, null);
    }

    public static ReadFailure of(ReadFailureReason reason, String rootElement, String rootNamespace) {
        return new ReadFailure(reason, rootElement, rootNamespace, null, null);
    }

    public ReadFailure withNsu(Long nsu) {
        return new ReadFailure(reason, rootElement, rootNamespace, nsu, ingestionReason);
    }

    /** The name only when it is a plain schema name; anything else is dropped (N2-RN-30). */
    public static String sanitizeRoot(String name) {
        return name != null && ROOT_PATTERN.matcher(name).matches() ? name : null;
    }

    /**
     * The namespace URI (the single filter of the reader and of the record), cut at {@link #NAMESPACE_MAX}. Kept only as
     * a plain {@code http(s)} schema address - lower-case host, at most 4 path segments, no query, fragment, user, port
     * or run of 11+ digits (a CNPJ, key or number); anything else is dropped (null), never a note's data.
     */
    public static String sanitizeNamespace(String uri) {
        if (uri == null || !NAMESPACE_PATTERN.matcher(uri).matches() || LONG_DIGITS.matcher(uri).find()
                || uri.substring(uri.indexOf("//") + 2).split("/", -1).length - 1 > NAMESPACE_MAX_SEGMENTS) {
            return null;
        }
        return uri.length() > NAMESPACE_MAX ? uri.substring(0, NAMESPACE_MAX) : uri;
    }
}
