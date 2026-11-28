package br.com.cshub.taxify.domain.reform.simulation;

import br.com.cshub.taxify.domain.reform.IbsCbsMath;
import br.com.cshub.taxify.domain.reform.IbsCbsRateValues;
import br.com.cshub.taxify.domain.reform.simulation.IbsCbsSimulation.TaxLine;
import br.com.cshub.taxify.domain.reform.simulation.IbsCbsSimulation.Totals;
import br.com.cshub.taxify.enumerated.ClassCodeSituation;
import br.com.cshub.taxify.enumerated.IbsCbsRateStatus;
import br.com.cshub.taxify.enumerated.IbsCbsSimulatedTax;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationOutcome;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationReason;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationResultType;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationWarning;
import br.com.cshub.taxify.enumerated.NcmSituation;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The Calculadora de IBS/CBS (spec 2026-11-28), pure and without I/O: from the checked input, the year's rate row, the
 * evaluated cClassTrib and the NCM lookup, decides the outcome and computes each tax.
 * <ul>
 *   <li>CA-RN-03: no row, {@code NO_RATE_FOR_YEAR}; a rate missing, {@code RATE_INCOMPLETE}; {@code LAW} gives
 *       {@code OFFICIAL}, {@code PENDING}/{@code ESTIMATE} give {@code REFERENCE} with {@code RATE_NOT_LAW};</li>
 *   <li>CA-RN-04/05: the code's situation; CST {@code 000} has no reduction ({@code REDUCTION_IGNORED} if the row has
 *       one), CST {@code 200} takes {@code pRedIBS} (IBS UF and municipal) and {@code pRedCBS} (CBS) from the row
 *       ({@code REDUCTION_MISSING} if either is empty), any other CST is {@code CST_NOT_SIMULATED} - the CSTs are the
 *       engine's ({@link IbsCbsMath#TAXED_CSTS});</li>
 *   <li>CA-RN-06: no cClassTrib, full taxation (CST 000) with {@code NO_CLASS_CODE}; the NCM is only a warning;</li>
 *   <li>CA-RN-07: base = amount informed (P-CA-01, "por fora"); each tax by {@link IbsCbsMath#tax} (the engine's
 *       formula, P-CA-06); IBS = UF + municipal of the rounded amounts; total = IBS + CBS;</li>
 *   <li>CA-RN-09: {@code TEST_YEAR} in 2026 and {@code SIMULATION_ONLY} always.</li>
 * </ul>
 */
public final class IbsCbsSimulator {

    /** 2026, the test year of the Reforma (P-CA-04). */
    public static final int TEST_YEAR = 2026;

    private IbsCbsSimulator() {
    }

    public static IbsCbsSimulation simulate(IbsCbsSimulationInput input, IbsCbsRateValues rate,
                                            ClassCodeEvaluation classification, NcmLookup ncm) {
        if (classification.requiresDate()) {
            throw new IllegalArgumentException("the cClassTrib needs the operation date (CA-RN-04): ask for it first");
        }
        List<IbsCbsSimulationReason> reasons = new ArrayList<>();
        Set<IbsCbsSimulationWarning> warnings = EnumSet.of(IbsCbsSimulationWarning.SIMULATION_ONLY);

        checkRate(rate, reasons, warnings);
        Reductions reductions = reductionsOf(classification, reasons, warnings);
        if (classification.activeTable() != null && classification.activeTable().isStale()) {
            warnings.add(IbsCbsSimulationWarning.CLASS_TABLE_STALE);
        }
        if (ncm.situation() == NcmSituation.UNKNOWN) {
            warnings.add(IbsCbsSimulationWarning.NCM_UNKNOWN);
        } else if (ncm.situation() == NcmSituation.NOT_IN_FORCE) {
            warnings.add(IbsCbsSimulationWarning.NCM_NOT_IN_FORCE);
        }
        if (input.year() == TEST_YEAR) {
            warnings.add(IbsCbsSimulationWarning.TEST_YEAR);
        }

        List<IbsCbsSimulationWarning> orderedWarnings = List.copyOf(warnings); // EnumSet iterates in declaration order
        if (!reasons.isEmpty()) {
            return new IbsCbsSimulation(input, IbsCbsSimulationOutcome.NOT_CALCULATED, reasons, null, rate, classification,
                    ncm, reductions.cst(), reductions.ibs(), reductions.cbs(), List.of(), null, orderedWarnings);
        }
        List<TaxLine> taxes = List.of(
                line(IbsCbsSimulatedTax.CBS, input.amount(), rate.cbsRate(), reductions.cbs()),
                line(IbsCbsSimulatedTax.IBS_STATE, input.amount(), rate.ibsStateRate(), reductions.ibs()),
                line(IbsCbsSimulatedTax.IBS_MUNICIPAL, input.amount(), rate.ibsMunicipalRate(), reductions.ibs()));
        IbsCbsSimulationResultType type = rate.status() == IbsCbsRateStatus.LAW
                ? IbsCbsSimulationResultType.OFFICIAL : IbsCbsSimulationResultType.REFERENCE;
        return new IbsCbsSimulation(input, IbsCbsSimulationOutcome.CALCULATED, List.of(), type, rate, classification, ncm,
                reductions.cst(), reductions.ibs(), reductions.cbs(), taxes, totalsOf(taxes), orderedWarnings);
    }

    /** CA-RN-03. */
    private static void checkRate(IbsCbsRateValues rate, List<IbsCbsSimulationReason> reasons,
                                  Set<IbsCbsSimulationWarning> warnings) {
        if (rate == null) {
            reasons.add(IbsCbsSimulationReason.NO_RATE_FOR_YEAR);
        } else if (rate.cbsRate() == null || rate.ibsStateRate() == null || rate.ibsMunicipalRate() == null) {
            reasons.add(IbsCbsSimulationReason.RATE_INCOMPLETE);
        } else if (rate.status() != IbsCbsRateStatus.LAW) {
            warnings.add(IbsCbsSimulationWarning.RATE_NOT_LAW);
        }
    }

    /** CA-RN-04, 05 and 06: the CST and the two reductions applied; null reductions when nothing can be applied. */
    private static Reductions reductionsOf(ClassCodeEvaluation classification, List<IbsCbsSimulationReason> reasons,
                                           Set<IbsCbsSimulationWarning> warnings) {
        ClassCodeSituation situation = classification.situation();
        switch (situation) {
            case NOT_INFORMED -> {
                warnings.add(IbsCbsSimulationWarning.NO_CLASS_CODE);
                return Reductions.full();
            }
            case NO_TABLE -> reasons.add(IbsCbsSimulationReason.CLASS_TABLE_MISSING);
            case UNKNOWN -> reasons.add(IbsCbsSimulationReason.CLASS_CODE_UNKNOWN);
            case NOT_IN_FORCE -> reasons.add(IbsCbsSimulationReason.CLASS_CODE_NOT_IN_FORCE);
            case IN_FORCE -> {
                return reductionsOfRow(classification.row(), reasons, warnings);
            }
        }
        return new Reductions(null, null, null);
    }

    private static Reductions reductionsOfRow(ClassCodeRow row, List<IbsCbsSimulationReason> reasons,
                                              Set<IbsCbsSimulationWarning> warnings) {
        String cst = row.cst() == null ? null : row.cst().trim();
        if (!IbsCbsMath.isTaxedCst(cst)) {
            reasons.add(IbsCbsSimulationReason.CST_NOT_SIMULATED);
            return new Reductions(cst, null, null);
        }
        if (IbsCbsMath.FULL_CST.equals(cst)) {
            if (row.hasReduction()) {
                warnings.add(IbsCbsSimulationWarning.REDUCTION_IGNORED);
            }
            return Reductions.full();
        }
        if (row.ibsReduction() == null || row.cbsReduction() == null) {
            reasons.add(IbsCbsSimulationReason.REDUCTION_MISSING);
        }
        return new Reductions(cst, row.ibsReduction(), row.cbsReduction());
    }

    private static TaxLine line(IbsCbsSimulatedTax tax, BigDecimal base, BigDecimal rate, BigDecimal reduction) {
        return new TaxLine(tax, base, rate, reduction, IbsCbsMath.effectiveRate(rate, reduction),
                IbsCbsMath.tax(base, rate, reduction));
    }

    private static Totals totalsOf(List<TaxLine> taxes) {
        BigDecimal cbs = taxes.get(0).amount();
        BigDecimal state = taxes.get(1).amount();
        BigDecimal municipal = taxes.get(2).amount();
        BigDecimal ibs = state.add(municipal);
        return new Totals(cbs, state, municipal, ibs, ibs.add(cbs));
    }

    /** The CST applied and the reductions in percent (IBS for UF and municipal, CBS). */
    private record Reductions(String cst, BigDecimal ibs, BigDecimal cbs) {

        static Reductions full() {
            return new Reductions(IbsCbsMath.FULL_CST, BigDecimal.ZERO, BigDecimal.ZERO);
        }
    }
}
