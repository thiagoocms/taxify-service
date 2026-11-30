package br.com.cshub.taxify.mapper;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.obligation.CompanyObligation;
import br.com.cshub.taxify.domain.obligation.ObligationType;
import br.com.cshub.taxify.dto.obligation.MonthClosingDTOs;
import br.com.cshub.taxify.enumerated.DueRule;
import br.com.cshub.taxify.enumerated.NonBusinessDayRule;
import br.com.cshub.taxify.service.obligation.ObligationLineService;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;

import static br.com.cshub.taxify.mapper.PlatformFeatureMapper.recife;

/**
 * Obligation lines of the board and the sheet as DTOs (section 4.4): money as text with 2 places, the marking's author and
 * moment from the audit columns (Recife offset), and the deadline rule in words from the catalog data - the sentence comes
 * from the messages, never from code that knows a rule.
 */
@Component
public class MonthClosingMapper {

    private final MessageService messageService;

    public MonthClosingMapper(MessageService messageService) {
        this.messageService = messageService;
    }

    public MonthClosingDTOs.ObligationLine toLine(ObligationLineService.Line line) {
        ObligationType type = line.type();
        CompanyObligation marking = line.marking();
        return new MonthClosingDTOs.ObligationLine(type.getCode(), type.getName(), type.getKind(), line.dueDate(), line.status(),
                marking == null ? null : MonthClosingDTOs.money(marking.getAmount()), marking == null ? null : markedBy(marking),
                marking == null ? null : markedAt(marking), marking == null ? null : marking.getVersion());
    }

    public MonthClosingDTOs.SheetObligation toSheetObligation(ObligationLineService.Line line) {
        ObligationType type = line.type();
        CompanyObligation marking = line.marking();
        MonthClosingDTOs.ObligationLine base = toLine(line);
        return new MonthClosingDTOs.SheetObligation(base.code(), base.name(), base.kind(), base.dueDate(), base.status(),
                base.amount(), base.markedBy(), base.markedAt(), base.version(), type.getSourceReference(), type.getSourceUrl(),
                type.getRevenueCode(), dueRuleText(type), marking == null ? null : marking.getDoneAt(),
                marking == null ? null : marking.getNotes());
    }

    /** E.g. "Dia 20 do mês seguinte; dia não útil: próximo dia útil" - the rule as the catalog states it (FM-RN-04). */
    public String dueRuleText(ObligationType type) {
        String prefix = switch (type.getPeriodicity()) {
            case MONTHLY -> "";
            case QUARTERLY -> messageService.getMessage("obligation.rule.periodicity.QUARTERLY") + " ";
            case ANNUAL -> messageService.getMessage("obligation.rule.periodicity.ANNUAL", String.valueOf(type.getAnnualMonth())) + " ";
        };
        String month = monthText(type.getDueMonthOffset());
        String rule = switch (type.getDueRule()) {
            case FIXED_DAY -> messageService.getMessage("obligation.rule.FIXED_DAY", String.valueOf(type.getDueDay()), month)
                    + nonBusinessText(type.getNonBusinessDayRule());
            case LAST_BUSINESS_DAY -> messageService.getMessage("obligation.rule.LAST_BUSINESS_DAY", month);
            case FROM_SOURCE -> messageService.getMessage("obligation.rule." + DueRule.FROM_SOURCE.name());
        };
        return prefix + rule;
    }

    private String monthText(int offset) {
        return switch (offset) {
            case 0 -> messageService.getMessage("obligation.rule.month.0");
            case 1 -> messageService.getMessage("obligation.rule.month.1");
            default -> messageService.getMessage("obligation.rule.month.n", String.valueOf(offset));
        };
    }

    private String nonBusinessText(NonBusinessDayRule rule) {
        return "; " + messageService.getMessage("obligation.rule.nonBusiness." + rule.name());
    }

    private static String markedBy(CompanyObligation marking) {
        return marking.getLastModifiedBy() != null ? marking.getLastModifiedBy() : marking.getCreatedBy();
    }

    private static OffsetDateTime markedAt(CompanyObligation marking) {
        LocalDateTime at = marking.getLastModifiedDate() != null ? marking.getLastModifiedDate() : marking.getCreatedDate();
        return recife(at);
    }
}
