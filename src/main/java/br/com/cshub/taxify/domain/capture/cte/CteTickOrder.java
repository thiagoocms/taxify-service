package br.com.cshub.taxify.domain.capture.cte;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * CTD-RN-16: which eligible companies a round of the CT-e serves, and in which order - those whose SEFAZ wait is over
 * (or that were never read), the oldest {@code next_query_at} first, nulls first; a tie by the oldest last run, then by
 * the id (stable). What the round's budget leaves keeps its place: a company served without getting up to date is due
 * again at the end of its run ({@code next_query_at} = that moment), behind the ones left over. Pure.
 */
public final class CteTickOrder {

    /** The round's companies in order, and how many are still in SEFAZ's wait. */
    public record Plan(List<UUID> due, int waiting) {
        public Plan {
            due = List.copyOf(due);
        }
    }

    private CteTickOrder() {
    }

    public static Plan of(List<UUID> eligible, Map<UUID, SefazCteDistControl> controls, Instant now) {
        List<UUID> due = new ArrayList<>();
        int waiting = 0;
        for (UUID company : eligible) {
            SefazCteDistControl control = controls.get(company);
            if (control != null && control.waitingAt(now)) {
                waiting++;
            } else {
                due.add(company);
            }
        }
        Comparator<UUID> order = Comparator
                .comparing((UUID company) -> nextQueryAt(controls.get(company)), Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(company -> lastRunAt(controls.get(company)), Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(UUID::toString);
        due.sort(order);
        return new Plan(due, waiting);
    }

    private static Instant nextQueryAt(SefazCteDistControl control) {
        return control == null ? null : control.nextQueryAt();
    }

    private static Instant lastRunAt(SefazCteDistControl control) {
        return control == null ? null : control.lastRunAt();
    }
}
