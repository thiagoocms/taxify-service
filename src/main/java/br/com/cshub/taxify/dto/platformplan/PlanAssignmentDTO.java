package br.com.cshub.taxify.dto.platformplan;

import br.com.cshub.taxify.enumerated.PlanAssignmentDirection;
import br.com.cshub.taxify.enumerated.PlanAssignmentEndReason;
import br.com.cshub.taxify.enumerated.PlanAssignmentKind;
import br.com.cshub.taxify.enumerated.PlanCycle;
import br.com.cshub.taxify.enumerated.PlanPriceStatus;
import br.com.cshub.taxify.enumerated.PlanPricingModel;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * A plan assignment in the platform console (VP-RN-05, VP-RN-16): the snapshot of the version, the amounts, the memory
 * and the internal note. {@code id}, {@code recordedAt} and {@code createdBy} are null in a quote (nothing written).
 *
 * @param planName        the plan's name when it was assigned (snapshot)
 * @param currentPlanName the plan's name now
 * @param tier            the contracted tier (null for FIXED)
 * @param calculatedTier  the tier of the companies counted (null for FIXED)
 */
public record PlanAssignmentDTO(UUID id,
                                UUID planId,
                                String planCode,
                                String planName,
                                String currentPlanName,
                                UUID versionId,
                                int versionNumber,
                                PlanPriceStatus priceStatus,
                                PlanPricingModel pricingModel,
                                PlanCycle cycle,
                                LocalDate startsOn,
                                LocalDate endsOn,
                                OffsetDateTime recordedAt,
                                OffsetDateTime endedAt,
                                PlanAssignmentEndReason endReason,
                                PlanAssignmentKind kind,
                                PlanAssignmentDirection direction,
                                Range tier,
                                boolean tierChosen,
                                Range calculatedTier,
                                BigDecimal monthlyAmount,
                                BigDecimal annualGross,
                                BigDecimal annualDiscountPercent,
                                BigDecimal cycleAmount,
                                PlanLimitsDTO limits,
                                List<Module> modules,
                                long companiesCounted,
                                long usersCounted,
                                boolean overLimitAtAssignment,
                                List<String> memory,
                                String note,
                                String reason,
                                UUID contactRequestId,
                                String createdBy) {

    /** {@code to} null = no ceiling. */
    public record Range(int from, Integer to) {
    }

    public record Module(String code, String label) {
    }
}
