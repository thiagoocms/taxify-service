package br.com.cshub.taxify.integration.fiscalxml;

import br.com.cshub.taxify.domain.capture.nsu.ReadFailure;
import br.com.cshub.taxify.enumerated.FiscalXmlKind;
import br.com.cshub.taxify.enumerated.ReadFailureReason;

import java.time.Instant;
import java.util.Set;

/**
 * The little the cursor capture reads of an XML before deciding whether it is kept (NSU-RN-03, 04, 23, 25): the kind,
 * the access key, the documents (CNPJ/CPF digits) of every participant group that counts for the distribution, and
 * the reference instant (issue; for an event, the event time). Held only while the batch is processed and never logged
 * (NSU-RN-36).
 *
 * @param participants the digits of each participant document (NF-e/NFC-e: emit and dest, never autXML; CT-e: emit,
 *                     rem, exped, receb, dest and toma4; NFS-e: provider and taker; event: the author)
 * @param reference    issue instant (or the authorization one when the document has no issue date); null = none
 * @param failure      N2-RN-29: why an {@code UNREADABLE} envelope was not read (null on a read one)
 * @param rootElement  N2-RN-30: the local name of the root element when it is a plain schema name, else null
 * @param rootNamespace the namespace URI of the root, truncated (identifies the municipal layout of an unread NFS-e)
 * @param cteOs       N2-RN-42: an {@code UNSUPPORTED} CT-e of model 67 (CT-e OS), counted apart from the other models
 */
public record FiscalXmlEnvelope(FiscalXmlKind kind, String accessKey, Set<String> participants, Instant reference,
                                ReadFailureReason failure, String rootElement, String rootNamespace, boolean cteOs) {

    public static final FiscalXmlEnvelope UNREADABLE = unreadable(ReadFailureReason.NOT_XML, null);

    public FiscalXmlEnvelope {
        participants = participants == null ? Set.of() : Set.copyOf(participants);
        rootElement = ReadFailure.sanitizeRoot(rootElement);
        rootNamespace = ReadFailure.sanitizeNamespace(rootNamespace);
    }

    public FiscalXmlEnvelope(FiscalXmlKind kind, String accessKey, Set<String> participants, Instant reference,
                             ReadFailureReason failure, String rootElement, boolean cteOs) {
        this(kind, accessKey, participants, reference, failure, rootElement, null, cteOs);
    }

    public FiscalXmlEnvelope(FiscalXmlKind kind, String accessKey, Set<String> participants, Instant reference) {
        this(kind, accessKey, participants, reference, null, null, false);
    }

    public static FiscalXmlEnvelope of(FiscalXmlKind kind) {
        return new FiscalXmlEnvelope(kind, null, Set.of(), null);
    }

    /** A CT-e of model 67 (CT-e OS): unsupported like the other models, but counted apart (N2-RN-42). */
    public static FiscalXmlEnvelope unsupportedCteOs() {
        return new FiscalXmlEnvelope(FiscalXmlKind.UNSUPPORTED, null, Set.of(), null, null, null, true);
    }

    /** A file that was not read, with the reason and, when known, the root element (N2-RN-29). */
    public static FiscalXmlEnvelope unreadable(ReadFailureReason reason, String rootElement) {
        return new FiscalXmlEnvelope(FiscalXmlKind.UNREADABLE, null, Set.of(), null, reason, rootElement, false);
    }

    /** The same envelope with the root element it came from. */
    public FiscalXmlEnvelope withRoot(String root) {
        return new FiscalXmlEnvelope(kind, accessKey, participants, reference, failure, root, rootNamespace, cteOs);
    }

    /** The same envelope with the root element and its namespace URI. */
    public FiscalXmlEnvelope withRoot(String root, String namespace) {
        return new FiscalXmlEnvelope(kind, accessKey, participants, reference, failure, root, namespace, cteOs);
    }

    /**
     * The CNPJ of the issuer embedded in an NF-e/NFC-e/CT-e access key (positions 7 to 20) - how an event, which only
     * carries the key and its author, still reaches the issuer company. Null for anything that is not a 44-digit key.
     */
    public String keyIssuerCnpj() {
        if (accessKey == null || accessKey.length() != 44 || !accessKey.chars().allMatch(Character::isDigit)) {
            return null;
        }
        return accessKey.substring(6, 20);
    }
}
