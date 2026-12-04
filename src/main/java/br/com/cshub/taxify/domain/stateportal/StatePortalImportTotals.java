package br.com.cshub.taxify.domain.stateportal;

/**
 * The counts of a state portal import (spec 2026-12-04, 6.1). {@code xmlRead} is the sum of all the others except
 * {@code ufMismatch}, which is only a warning on notes already counted as stored or already present.
 */
public record StatePortalImportTotals(int xmlRead, int stored, int alreadyPresent, int events, int ignoredCteAuthorized,
                                      int ignoredPassageRecord, int unsupported, int parseErrors, int notNfe, int inactive,
                                      int notInPlan, int notInPortfolio, int notRegistered, int ufMismatch) {

    public static final StatePortalImportTotals ZERO = new StatePortalImportTotals(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);

    public StatePortalImportTotals plus(StatePortalImportTotals other) {
        return new StatePortalImportTotals(xmlRead + other.xmlRead, stored + other.stored,
                alreadyPresent + other.alreadyPresent, events + other.events, ignoredCteAuthorized + other.ignoredCteAuthorized,
                ignoredPassageRecord + other.ignoredPassageRecord, unsupported + other.unsupported,
                parseErrors + other.parseErrors, notNfe + other.notNfe, inactive + other.inactive, notInPlan + other.notInPlan,
                notInPortfolio + other.notInPortfolio, notRegistered + other.notRegistered, ufMismatch + other.ufMismatch);
    }

    /** A mutable tally while the package is read (one request, one thread). */
    public static final class Tally {
        public int stored;
        public int alreadyPresent;
        public int events;
        public int ignoredCteAuthorized;
        public int ignoredPassageRecord;
        public int unsupported;
        public int parseErrors;
        public int notNfe;
        public int inactive;
        public int notInPlan;
        public int notInPortfolio;
        public int notRegistered;
        public int ufMismatch;

        public StatePortalImportTotals toTotals() {
            int read = stored + alreadyPresent + events + ignoredCteAuthorized + ignoredPassageRecord + unsupported
                    + parseErrors + notNfe + inactive + notInPlan + notInPortfolio + notRegistered;
            return new StatePortalImportTotals(read, stored, alreadyPresent, events, ignoredCteAuthorized,
                    ignoredPassageRecord, unsupported, parseErrors, notNfe, inactive, notInPlan, notInPortfolio, notRegistered,
                    ufMismatch);
        }
    }
}
