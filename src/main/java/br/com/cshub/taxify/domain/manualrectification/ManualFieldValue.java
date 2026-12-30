package br.com.cshub.taxify.domain.manualrectification;

import br.com.cshub.taxify.domain.fiscalrule.ProductFiscalRule;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * An active manual correction (immutable view of one row of the state): the value the analyst wrote for one field of one
 * item, why, and the rule the analyst knew when saving it (the "ciência", MR-RN-21).
 */
public record ManualFieldValue(UUID documentId, int itemNumber, String productCode, RectifiableField field, String issuedValue,
                               String value, String reason, UUID ackRuleId, LocalDateTime ackRuleModifiedAt, String userName,
                               LocalDateTime changedAt) {

    /** The instant of the last change of a rule as a DATETIME(6) keeps it (rounded to the microsecond). */
    public static LocalDateTime ruleChangedAt(ProductFiscalRule rule) {
        if (rule == null) {
            return null;
        }
        LocalDateTime at = rule.getLastModifiedDate() != null ? rule.getLastModifiedDate() : rule.getCreatedDate();
        return at == null ? null : at.plusNanos(500).truncatedTo(ChronoUnit.MICROS);
    }

    /**
     * MR-RN-22: the rule of now fixes the field with another value than the manual one, and it is not the rule the analyst
     * knew (another rule, or the same one changed after the "ciência"). A rule that was deleted or no longer fixes the
     * field is no conflict.
     */
    public boolean conflictsWith(ProductFiscalRule rule, String idDest) {
        String ruleValue = field.valueOf(rule, idDest);
        if (ruleValue == null || ruleValue.equals(value.strip())) {
            return false;
        }
        if (!rule.getId().equals(ackRuleId)) {
            return true;
        }
        LocalDateTime changed = ruleChangedAt(rule);
        return changed != null && (ackRuleModifiedAt == null || changed.isAfter(ackRuleModifiedAt));
    }
}
