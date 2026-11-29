package br.com.cshub.taxify.domain.capture.cte;

import java.time.Instant;
import java.util.UUID;

/**
 * One company's row of {@code sefaz_cte_dist_control} (CTD-RN-04, 17): its own NSU of the CT-e distribution, SEFAZ's
 * wait, the reservation between instances and the counters of the last run - never a text of SEFAZ (CTD-RN-24).
 * Instants in UTC.
 */
public record SefazCteDistControl(String id, UUID companyId, CteNsu ultNsu, CteNsu maxNsu, Instant nextQueryAt,
                                  String leaseOwner, Instant leaseUntil, Instant lastRunAt, Status lastStatus,
                                  Integer lastNewDocuments, Integer lastKnownDocuments, Integer lastEvents,
                                  Integer lastUnsupported, Integer lastNotParticipant, Integer lastParseErrors,
                                  boolean lastNsuJumped) {

    /** CTD-RN-20: the outcome of a run, as {@code capture_runs.status}. */
    public enum Status {
        OK, SEM_MOVIMENTO, ERRO;

        public static Status parse(String value) {
            if (value == null) {
                return null;
            }
            try {
                return valueOf(value.strip());
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    /** CTD-RN-07: SEFAZ's wait is still on at {@code now}. */
    public boolean waitingAt(Instant now) {
        return nextQueryAt != null && nextQueryAt.isAfter(now);
    }

    /** CTD-RN-17: another run holds the company at {@code now}. */
    public boolean leasedAt(Instant now) {
        return leaseUntil != null && !leaseUntil.isBefore(now);
    }
}
