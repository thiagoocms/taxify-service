package br.com.cshub.taxify.domain.reform.simulation;

import br.com.cshub.taxify.domain.reform.IbsCbsRateValues;
import br.com.cshub.taxify.enumerated.IbsCbsSimulatedTax;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationOutcome;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationReason;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationResultType;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationWarning;

import java.math.BigDecimal;
import java.util.List;

/**
 * The result of one simulation (spec 2026-11-28) - also its memória de cálculo in numbers: the base, the year's rates
 * used ({@code rate}, null only with {@code NO_RATE_FOR_YEAR}), the classification, the CST and reductions applied
 * (CA-RN-05), one {@link TaxLine} per tax with the nominal rate, the reduction, the effective rate (10 places, the one
 * the amount used) and the amount, and the totals. With {@code NOT_CALCULATED}: the reasons, no taxes and no totals.
 */
public record IbsCbsSimulation(IbsCbsSimulationInput input, IbsCbsSimulationOutcome outcome,
                               List<IbsCbsSimulationReason> reasons, IbsCbsSimulationResultType resultType,
                               IbsCbsRateValues rate, ClassCodeEvaluation classification, NcmLookup ncm,
                               String appliedCst, BigDecimal ibsReduction, BigDecimal cbsReduction,
                               List<TaxLine> taxes, Totals totals, List<IbsCbsSimulationWarning> warnings) {

    public IbsCbsSimulation {
        reasons = List.copyOf(reasons);
        taxes = List.copyOf(taxes);
        warnings = List.copyOf(warnings);
    }

    public boolean calculated() {
        return outcome == IbsCbsSimulationOutcome.CALCULATED;
    }

    /** One tax: {@code amount = base x effectiveRate / 100} (cents HALF_UP), CA-RN-07. */
    public record TaxLine(IbsCbsSimulatedTax tax, BigDecimal base, BigDecimal nominalRate, BigDecimal reduction,
                          BigDecimal effectiveRate, BigDecimal amount) {
    }

    /** {@code ibsAmount = ibsStateAmount + ibsMunicipalAmount} (sum of the rounded ones); {@code total = ibs + cbs}. */
    public record Totals(BigDecimal cbsAmount, BigDecimal ibsStateAmount, BigDecimal ibsMunicipalAmount,
                         BigDecimal ibsAmount, BigDecimal totalAmount) {
    }
}
