package br.com.cshub.taxify.dto.reform;

import br.com.cshub.taxify.enumerated.ClassCodeSituation;
import br.com.cshub.taxify.enumerated.IbsCbsRateStatus;
import br.com.cshub.taxify.enumerated.IbsCbsSimulatedTax;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationOutcome;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationResultType;
import br.com.cshub.taxify.enumerated.NcmSituation;
import br.com.cshub.taxify.enumerated.OfficialTableSituation;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * Answer of {@code POST /reform/ibs-cbs-simulations} (spec 2026-11-28, section 5): the normalized input, the outcome
 * with its reasons, the rate row used, the classification, the NCM, the taxes, the totals, the memória de cálculo
 * ({@code calculationSteps}, texts already formatted by the backend) and the warnings. Rates and reductions with 4
 * places, amounts with 2; {@code calculatedAt} with Recife's offset. Nothing here is computed by the front.
 */
public record IbsCbsSimulationDTO(int year, BigDecimal amount, String classCode, String ncm, LocalDate operationDate,
                                  IbsCbsSimulationOutcome outcome, List<Message> reasons,
                                  IbsCbsSimulationResultType resultType, Rate rate, Classification classification,
                                  NcmInfo ncmInfo, List<Tax> taxes, Totals totals, List<Step> calculationSteps,
                                  List<Message> warnings, OffsetDateTime calculatedAt) {

    /** A reason or a warning: the code of the closed list and its text. */
    public record Message(String code, String text) {
    }

    public record Rate(int year, IbsCbsRateStatus status, BigDecimal cbsRate, BigDecimal ibsStateRate,
                       BigDecimal ibsMunicipalRate, String legalBasis, String sourceUrl) {
    }

    public record Classification(ClassCodeSituation situation, String classCode, String cst, String cstDescription,
                                 String description, LocalDate validFrom, LocalDate validTo, BigDecimal ibsReduction,
                                 BigDecimal cbsReduction, String tableVersionLabel, LocalDate tablePublishedOn,
                                 String tableSourceUrl, OfficialTableSituation tableSituation) {
    }

    public record NcmInfo(NcmSituation situation, String code, String description, String tableVersionLabel) {
    }

    public record Tax(IbsCbsSimulatedTax tax, BigDecimal base, BigDecimal nominalRate, BigDecimal reduction,
                      BigDecimal effectiveRate, BigDecimal amount) {
    }

    public record Totals(BigDecimal cbsAmount, BigDecimal ibsStateAmount, BigDecimal ibsMunicipalAmount,
                         BigDecimal ibsAmount, BigDecimal totalAmount) {
    }

    public record Step(int order, String label, String formula, String value) {
    }
}
