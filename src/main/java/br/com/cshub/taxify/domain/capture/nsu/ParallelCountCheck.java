package br.com.cshub.taxify.domain.capture.nsu;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * C2 of the exit criterion (N2-RN-05, 06), pure: for each company, side and month of the window, the provider's count
 * against what the NSU delivered - {@code shortfall = provider_total - known_gap - delivered by the NSU} (never below
 * 0). NF-e always, NFC-e when there is a count; the CT-e is informative only (P-N2-09). A count is recent when it was
 * taken in the last 24 h - for a closed month, the last count taken after the month ended. A company without a recent
 * NF-e count on some side and month of the window is "no data" ({@code countsMissing}), never a failure.
 */
public final class ParallelCountCheck {

    /** One row of {@code capture_period_counts}. {@code knownGap} null = 0. */
    public record Count(UUID companyId, String documentType, String side, YearMonth month, int providerTotal, Integer knownGap,
                        LocalDateTime countedAt) {
    }

    /** The NSU's documents of a company, type, side and month. */
    public record DeliveredKey(UUID companyId, String documentType, String side, YearMonth month) {
    }

    /** The result of C2: {@code total} = NF-e + NFC-e shortfalls (fails when &gt; 0). */
    public record Shortfall(int nfe, int nfce, int countsMissing, int cteDiff) {

        public static final Shortfall NONE = new Shortfall(0, 0, 0, 0);

        public int total() {
            return nfe + nfce;
        }
    }

    private static final Set<String> SIDES = Set.of("RECEIVED", "ISSUED");

    private ParallelCountCheck() {
    }

    /**
     * @param companies the companies of the window (each one needs an NF-e count per side and month)
     * @param runAt     the start of the routine's run (Recife)
     */
    public static Shortfall evaluate(Collection<UUID> companies, Collection<YearMonth> months, Collection<Count> counts,
                                     Map<DeliveredKey, Integer> delivered, LocalDateTime runAt) {
        YearMonth current = YearMonth.from(runAt);
        Map<DeliveredKey, Count> recent = new HashMap<>();
        for (Count count : counts) {
            if (isRecent(count, current, runAt)) {
                recent.put(new DeliveredKey(count.companyId(), count.documentType(), count.side(), count.month()), count);
            }
        }
        int nfe = 0;
        int nfce = 0;
        int cte = 0;
        Set<UUID> missing = new HashSet<>();
        for (UUID company : companies) {
            for (YearMonth month : months) {
                for (String side : SIDES) {
                    Count nfeCount = recent.get(new DeliveredKey(company, "NFE", side, month));
                    if (nfeCount == null) {
                        missing.add(company);
                    } else {
                        nfe += shortfall(nfeCount, delivered);
                    }
                    Count nfceCount = recent.get(new DeliveredKey(company, "NFCE", side, month));
                    if (nfceCount != null) {
                        nfce += shortfall(nfceCount, delivered);
                    }
                    Count cteCount = recent.get(new DeliveredKey(company, "CTE", side, month));
                    if (cteCount != null) {
                        cte += shortfall(cteCount, delivered);
                    }
                }
            }
        }
        return new Shortfall(nfe, nfce, missing.size(), cte);
    }

    static boolean isRecent(Count count, YearMonth current, LocalDateTime runAt) {
        if (count.countedAt() == null) {
            return false;
        }
        if (count.month().isBefore(current)) {
            return !count.countedAt().isBefore(count.month().plusMonths(1).atDay(1).atStartOfDay());
        }
        return !count.countedAt().isBefore(runAt.minusHours(24));
    }

    private static int shortfall(Count count, Map<DeliveredKey, Integer> delivered) {
        int nsu = delivered.getOrDefault(new DeliveredKey(count.companyId(), count.documentType(), count.side(), count.month()), 0);
        int gap = count.knownGap() == null ? 0 : count.knownGap();
        return Math.max(0, count.providerTotal() - gap - nsu);
    }
}
