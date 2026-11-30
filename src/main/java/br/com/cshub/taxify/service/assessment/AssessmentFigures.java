package br.com.cshub.taxify.service.assessment;

import br.com.cshub.taxify.service.assessment.TaxAssessmentCalculator.MonthRevenue;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * What the period assessment reads from the notes, per company - the same numbers whether they come from the notes
 * themselves ({@link LiveAssessmentFigures}) or from the monthly summary kept beside them
 * ({@link br.com.cshub.taxify.service.assessment.summary.MonthlySummaryFigures}).
 *
 * @param revenue          item values of the non-canceled notes classified by CFOP ({@link RevenueCfops}), per month
 * @param outboundInvoices non-canceled outbound NF-e/NFC-e of the month
 * @param nfceMonths       months with a non-canceled outbound NFC-e (NSU-RN-37)
 * @param firstSales       month of the first non-canceled outbound note, only of the companies asked for
 * @param ibsCbs           IBS/CBS of the items with the group in the month, per direction (only companies with any)
 */
public record AssessmentFigures(Map<UUID, Map<YearMonth, MonthRevenue>> revenue, Map<UUID, Long> outboundInvoices,
                                Map<UUID, Set<YearMonth>> nfceMonths, Map<UUID, YearMonth> firstSales,
                                Map<UUID, IbsCbsSums> ibsCbs) {

    /**
     * What to load.
     *
     * @param companyIds      the companies
     * @param firstMonth      first month of the revenue and NFC-e window (inclusive)
     * @param month           the assessed month - last of the window, and the month of the counts and IBS/CBS
     * @param firstSaleOf     companies whose first sale is needed (the ones without an opening date)
     * @param revenueOnly     only {@code revenue} and {@code firstSales} (the regimes simulation)
     */
    public record Request(Collection<UUID> companyIds, YearMonth firstMonth, YearMonth month, Collection<UUID> firstSaleOf,
                          boolean revenueOnly) {
    }

    /** Sums of one direction: IBS (vIBS, else vIBSUF + vIBSMun), CBS and the number of notes with the group. */
    public record DirectionSums(BigDecimal ibs, BigDecimal cbs, long documents) {
    }

    /** Either side may be missing (no item with the group in that direction). */
    public record IbsCbsSums(DirectionSums outbound, DirectionSums inbound) {
    }

    public static AssessmentFigures empty() {
        return new AssessmentFigures(new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>());
    }

    /** These figures plus the ones of other companies (the maps are disjoint by company). */
    public AssessmentFigures with(AssessmentFigures others) {
        AssessmentFigures merged = empty();
        for (AssessmentFigures figures : new AssessmentFigures[]{this, others}) {
            merged.revenue.putAll(figures.revenue);
            merged.outboundInvoices.putAll(figures.outboundInvoices);
            merged.nfceMonths.putAll(figures.nfceMonths);
            merged.firstSales.putAll(figures.firstSales);
            merged.ibsCbs.putAll(figures.ibsCbs);
        }
        return merged;
    }
}
