package br.com.cshub.taxify.integration.fiscalxml;

import br.com.cshub.taxify.enumerated.FiscalXmlKind;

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
 */
public record FiscalXmlEnvelope(FiscalXmlKind kind, String accessKey, Set<String> participants, Instant reference) {

    public static final FiscalXmlEnvelope UNREADABLE = new FiscalXmlEnvelope(FiscalXmlKind.UNREADABLE, null, Set.of(), null);

    public FiscalXmlEnvelope {
        participants = participants == null ? Set.of() : Set.copyOf(participants);
    }

    public static FiscalXmlEnvelope of(FiscalXmlKind kind) {
        return new FiscalXmlEnvelope(kind, null, Set.of(), null);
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
