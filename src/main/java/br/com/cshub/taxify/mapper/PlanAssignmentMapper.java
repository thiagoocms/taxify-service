package br.com.cshub.taxify.mapper;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.platformplan.FirmPlanAssignment;
import br.com.cshub.taxify.dto.platformplan.PlanAssignmentDTO;
import br.com.cshub.taxify.dto.platformplan.PlanLimitsDTO;
import br.com.cshub.taxify.enumerated.PlanFeature;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;

/**
 * A plan assignment for the platform console (VP-RN-16). Read only: an assignment is never created or edited from a
 * DTO (the service calculates it), so this is not an AbstractMapper. Module labels in the request's language.
 */
@Component
public class PlanAssignmentMapper {

    private final MessageService messageService;

    public PlanAssignmentMapper(MessageService messageService) {
        this.messageService = messageService;
    }

    /** A written assignment. */
    public PlanAssignmentDTO toModel(FirmPlanAssignment assignment, String currentPlanName) {
        return map(assignment, currentPlanName, true);
    }

    /** An assignment that was calculated and not written (the quote): no id, no recording time, no author. */
    public PlanAssignmentDTO toQuote(FirmPlanAssignment assignment, String currentPlanName) {
        return map(assignment, currentPlanName, false);
    }

    private PlanAssignmentDTO map(FirmPlanAssignment a, String currentPlanName, boolean written) {
        return new PlanAssignmentDTO(written ? a.getId() : null, a.getPlanId(), a.getPlanCode(), a.getPlanName(),
                currentPlanName == null ? a.getPlanName() : currentPlanName, a.getVersionId(), a.getVersionNumber(),
                a.getPriceStatus(), a.getPricingModel(), a.getCycle(), a.getStartsOn(), a.getEndsOn(),
                written ? PlatformPlanMapper.recife(a.getRecordedAt()) : null, PlatformPlanMapper.recife(a.getEndedAt()),
                a.getEndReason(), a.getKind(), a.getDirection(), range(a.getTierFrom(), a.getTierTo()), a.isTierChosen(),
                range(a.getCalculatedTierFrom(), a.getCalculatedTierTo()), a.getMonthlyAmount(), a.getAnnualGross(),
                a.getAnnualDiscountPercent(), a.getCycleAmount(), new PlanLimitsDTO(a.getMaxCompanies(), a.getMaxUsers()),
                modules(a), a.getCompaniesCounted(), a.getUsersCounted(), a.isOverLimitAtAssignment(), a.memoryLines(),
                a.getNote(), a.getReason(), a.getContactRequestId(), written ? a.getCreatedBy() : null);
    }

    public List<PlanAssignmentDTO.Module> modules(FirmPlanAssignment assignment) {
        return assignment.moduleSet().stream()
                .sorted(Comparator.comparingInt(Enum::ordinal))
                .map(module -> new PlanAssignmentDTO.Module(module.name(), label(module)))
                .toList();
    }

    public static PlanAssignmentDTO.Range range(Integer from, Integer to) {
        return from == null ? null : new PlanAssignmentDTO.Range(from, to);
    }

    private String label(PlanFeature feature) {
        return messageService.getMessage("plan.feature." + feature.name());
    }
}
