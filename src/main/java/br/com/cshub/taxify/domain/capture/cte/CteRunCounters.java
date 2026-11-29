package br.com.cshub.taxify.domain.capture.cte;

/**
 * What one company's run of the CT-e distribution did (CTD-RN-10, 11, 20): only counts, never a key, document or text of
 * SEFAZ (CTD-RN-24).
 *
 * @param newDocuments   CT-e stored new
 * @param knownDocuments CT-e already stored (another source, or read again): only the origin was added (CTD-RN-12)
 * @param events         events stored new
 * @param unsupported    CT-e OS, GTV-e, CT-e Simplificado, events of another model, unknown roots - discarded
 * @param notParticipant CT-e in which the company is in no group (only {@code autXML}) - discarded
 * @param parseErrors    XML that does not open, or a CT-e the model refuses
 * @param nsuJumped      CTD-RN-08: a 656 moved the NSU forward
 * @param lostLease      CTD-RN-11: a batch was rolled back (lease lost or another instance moved the NSU)
 */
public record CteRunCounters(int newDocuments, int knownDocuments, int events, int unsupported, int notParticipant,
                             int parseErrors, boolean nsuJumped, int lostLease) {

    public static final CteRunCounters NONE = new CteRunCounters(0, 0, 0, 0, 0, 0, false, 0);

    public CteRunCounters plus(CteRunCounters other) {
        return new CteRunCounters(newDocuments + other.newDocuments, knownDocuments + other.knownDocuments,
                events + other.events, unsupported + other.unsupported, notParticipant + other.notParticipant,
                parseErrors + other.parseErrors, nsuJumped || other.nsuJumped, lostLease + other.lostLease);
    }

    public CteRunCounters withNsuJumped() {
        return new CteRunCounters(newDocuments, knownDocuments, events, unsupported, notParticipant, parseErrors, true,
                lostLease);
    }

    public CteRunCounters withLostLease() {
        return new CteRunCounters(newDocuments, knownDocuments, events, unsupported, notParticipant, parseErrors, nsuJumped,
                lostLease + 1);
    }

    /** CTD-RN-20: OK = some CT-e or event came (new or known); otherwise no movement. */
    public boolean moved() {
        return newDocuments + knownDocuments + events > 0;
    }
}
