package br.com.cshub.taxify.domain.platformplan;

import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms.Tier;
import br.com.cshub.taxify.enumerated.PlanAssignmentDirection;
import br.com.cshub.taxify.enumerated.PlanAssignmentKind;
import br.com.cshub.taxify.enumerated.PlanCycle;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The rules of assigning a plan to a firm (spec 2026-11-29-vinculo-escritorio-plano), pure: no I/O, {@link BigDecimal}
 * only, the amounts from {@link PlanQuoteCalculator} (the same calculation as the showcase, CC-RN-01b/01c).
 * <ul>
 *   <li>VP-RN-03: no price (TO_DEFINE) is 400 {@code price.missing}; ANNUAL without the annual option 400
 *       {@code cycle.unavailable}.</li>
 *   <li>VP-RN-04: the calculated tier is the one of the companies in use (0 falls into the first; past the last tier,
 *       which ends at MAX_COMPANIES, the last one - the firm is then above the limit, VP-RN-10). The CS Hub may choose a
 *       tier at or above it (P-VP-01); below is 409 {@code tier.below.usage}, a tier the version doesn't have (or any
 *       tier on FIXED) 400 {@code tier.invalid}.</li>
 *   <li>VP-RN-05: {@code cycleAmount} = monthly (MONTHLY) or {@code round(monthly × 12 × (1 − discount/100), 2,
 *       HALF_UP)} (ANNUAL).</li>
 *   <li>VP-RN-06: the window of the commercial start.</li>
 *   <li>VP-RN-07: the kind and direction of a change; the same version, tier and cycle is 409 {@code unchanged}.</li>
 * </ul>
 */
public final class PlanAssignmentCalculator {

    static final String PREFIX = "error.platform.plan.assignment.";
    public static final String PRICE_MISSING = PREFIX + "price.missing";
    public static final String CYCLE_UNAVAILABLE = PREFIX + "cycle.unavailable";
    public static final String TIER_INVALID = PREFIX + "tier.invalid";
    public static final String TIER_BELOW_USAGE = PREFIX + "tier.below.usage";
    public static final String START_INVALID = PREFIX + "start.invalid";
    public static final String UNCHANGED = PREFIX + "unchanged";

    /** VP-RN-06: the first assignment may go back a year (a contract that already existed)... */
    static final int FIRST_START_DAYS_BACK = 365;
    /** ...and any start may be up to 60 days ahead (a contract that starts next month). */
    static final int START_DAYS_AHEAD = 60;
    private static final BigDecimal MONTHS = BigDecimal.valueOf(12);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private PlanAssignmentCalculator() {
    }

    /** The current assignment, as far as a change compares it (VP-RN-06, VP-RN-07). */
    public record Current(UUID planId, UUID versionId, Integer tierFrom, PlanCycle cycle, BigDecimal monthlyAmount,
                          LocalDate startsOn) {
    }

    /** What changes from the current assignment (VP-RN-07); {@code direction} null on INITIAL. */
    public record Change(PlanAssignmentKind kind, PlanAssignmentDirection direction) {
    }

    /** VP-RN-06: the dates a start may take, both inclusive. */
    public record StartWindow(LocalDate minDate, LocalDate maxDate) {

        public boolean contains(LocalDate date) {
            return !date.isBefore(minDate) && !date.isAfter(maxDate);
        }
    }

    /**
     * The quote of an assignment (VP-RN-03 to VP-RN-05).
     *
     * @param cycle             null = MONTHLY
     * @param tierFromCompanies the tier chosen by the CS Hub ({@code from_companies} of one of the version's tiers), or
     *                          null for the calculated one
     */
    public static PlanAssignmentQuote quote(int versionNumber, PlanVersionTerms terms, PlanCycle cycle,
                                            Integer tierFromCompanies, long companiesInUse, long usersInUse) {
        if (terms.priceStatus() == null || !terms.priceStatus().hasValues()) {
            throw PlanAssignmentRefusal.badRequest(PRICE_MISSING);
        }
        PlanCycle chosenCycle = cycle == null ? PlanCycle.MONTHLY : cycle;
        if (chosenCycle == PlanCycle.ANNUAL && !terms.annualEnabled()) {
            throw PlanAssignmentRefusal.badRequest(CYCLE_UNAVAILABLE);
        }
        long companies = Math.max(0, companiesInUse);
        Tier calculated = null;
        Tier contracted = null;
        if (terms.tiered()) {
            calculated = calculatedTier(terms, companies);
            contracted = tierFromCompanies == null ? calculated : chosenTier(terms, tierFromCompanies, calculated, companies);
        } else if (tierFromCompanies != null) {
            throw PlanAssignmentRefusal.badRequest(TIER_INVALID);
        }
        PlanQuote base = PlanQuoteCalculator.quoteForTier(versionNumber, terms, companies, contracted)
                .orElseThrow(() -> PlanAssignmentRefusal.badRequest(PRICE_MISSING));
        boolean annual = chosenCycle == PlanCycle.ANNUAL;
        return new PlanAssignmentQuote(chosenCycle, versionNumber, companies, Math.max(0, usersInUse), contracted, calculated,
                contracted != null && !contracted.equals(calculated), base.monthlyAmount(),
                annual ? base.annualGross() : null, annual ? base.annualDiscountPercent() : null,
                base.amountFor(annual), terms.maxCompanies(), terms.maxUsers());
    }

    /** VP-RN-04: the tier of the companies in use; past the last tier, the last one (null for FIXED or no tiers). */
    public static Tier calculatedTier(PlanVersionTerms terms, long companiesInUse) {
        if (!terms.tiered() || terms.tiers().isEmpty()) {
            return null;
        }
        return PlanQuoteCalculator.tierFor(terms, companiesInUse).orElse(terms.tiers().getLast());
    }

    private static Tier chosenTier(PlanVersionTerms terms, int fromCompanies, Tier calculated, long companies) {
        Tier chosen = terms.tiers().stream().filter(tier -> tier.fromCompanies() == fromCompanies).findFirst()
                .orElseThrow(() -> PlanAssignmentRefusal.badRequest(TIER_INVALID));
        if (calculated != null && chosen.fromCompanies() < calculated.fromCompanies()) {
            Map<String, Object> extras = new LinkedHashMap<>();
            extras.put("companiesInUse", companies);
            extras.put("calculatedTierFrom", calculated.fromCompanies());
            extras.put("calculatedTierTo", calculated.toCompanies());
            throw PlanAssignmentRefusal.conflict(TIER_BELOW_USAGE, extras, List.of(String.valueOf(companies),
                    String.valueOf(calculated.fromCompanies()),
                    calculated.toCompanies() == null ? "-" : String.valueOf(calculated.toCompanies())));
        }
        return chosen;
    }

    /**
     * VP-RN-14: the tier of the usage now, when it is above the contracted one (a tier chosen above the usage is no
     * mismatch). Empty for FIXED.
     */
    public static Optional<Tier> tierMismatch(PlanVersionTerms terms, Integer contractedTierFrom, long companiesInUse) {
        Tier now = calculatedTier(terms, companiesInUse);
        if (now == null || contractedTierFrom == null || now.fromCompanies() <= contractedTierFrom) {
            return Optional.empty();
        }
        return Optional.of(now);
    }

    /** VP-RN-07: what changes from the current one (null = the first assignment, INITIAL). */
    public static Change change(Current current, UUID planId, UUID versionId, PlanAssignmentQuote quote) {
        if (current == null) {
            return new Change(PlanAssignmentKind.INITIAL, null);
        }
        Integer tierFrom = quote.tier() == null ? null : quote.tier().fromCompanies();
        PlanAssignmentKind kind;
        if (!current.planId().equals(planId)) {
            kind = PlanAssignmentKind.PLAN_CHANGE;
        } else if (!current.versionId().equals(versionId)) {
            kind = PlanAssignmentKind.VERSION_MIGRATION;
        } else if (!Objects.equals(current.tierFrom(), tierFrom)) {
            kind = PlanAssignmentKind.TIER_CHANGE;
        } else if (current.cycle() != quote.cycle()) {
            kind = PlanAssignmentKind.CYCLE_CHANGE;
        } else {
            throw PlanAssignmentRefusal.conflict(UNCHANGED);
        }
        int comparison = quote.monthlyAmount().compareTo(current.monthlyAmount());
        PlanAssignmentDirection direction = comparison > 0 ? PlanAssignmentDirection.UP
                : comparison < 0 ? PlanAssignmentDirection.DOWN : PlanAssignmentDirection.LATERAL;
        return new Change(kind, direction);
    }

    /**
     * VP-RN-06: first assignment from {@code today − 365} to {@code today + 60}; a change from
     * {@code max(today, current start)} to {@code today + 60}.
     */
    public static StartWindow startWindow(LocalDate today, Current current) {
        LocalDate max = today.plusDays(START_DAYS_AHEAD);
        if (current == null) {
            return new StartWindow(today.minusDays(FIRST_START_DAYS_BACK), max);
        }
        LocalDate min = current.startsOn() != null && current.startsOn().isAfter(today) ? current.startsOn() : today;
        return new StartWindow(min, max);
    }

    /** The start of the assignment: null = today (Recife); outside the window 400 {@code start.invalid}. */
    public static LocalDate checkStart(LocalDate startsOn, LocalDate today, Current current) {
        LocalDate start = startsOn == null ? today : startsOn;
        StartWindow window = startWindow(today, current);
        if (!window.contains(start)) {
            Map<String, Object> extras = new LinkedHashMap<>();
            extras.put("minDate", window.minDate().toString());
            extras.put("maxDate", window.maxDate().toString());
            throw PlanAssignmentRefusal.badRequest(START_INVALID, extras,
                    List.of(DAY.format(window.minDate()), DAY.format(window.maxDate())));
        }
        return start;
    }

    /** VP-RN-15: the monthly equivalent of an annual amount, text only: {@code round(annual / 12, 2, HALF_UP)}. */
    public static BigDecimal monthlyEquivalent(BigDecimal annualAmount) {
        return annualAmount == null ? null
                : annualAmount.divide(MONTHS, PlanQuoteCalculator.MONEY_SCALE, PlanQuoteCalculator.ROUNDING);
    }
}
