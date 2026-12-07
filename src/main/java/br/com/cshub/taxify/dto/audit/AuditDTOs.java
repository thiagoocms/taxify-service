package br.com.cshub.taxify.dto.audit;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** The Auditoria tipo malha screen (roadmap M9). */
public final class AuditDTOs {

    private AuditDTOs() {
    }

    /**
     * @param reviewed the fiscal team checked the rule - otherwise the finding is "a conferir"
     */
    public record Rule(String code, String title, String group, String severity, String legalBasis, String link,
                       LocalDate validFrom, LocalDate validUntil, boolean enabled, boolean reviewed, String reviewedBy,
                       @StoredIn(StoredZone.UTC) LocalDateTime reviewedAt) {
    }

    /** One finding of the month (a pendency of type AUDIT_FINDING). */
    public record Finding(UUID pendencyId, String ruleCode, String ruleTitle, String group, String severity,
                          boolean ruleReviewed, String title, String detail, String objectType, String objectId, String status,
                          @StoredIn(StoredZone.UTC) LocalDateTime firstSeenAt, @StoredIn(StoredZone.UTC) LocalDateTime closedAt, String closedBy, String closeComment,
                          boolean autoClosed) {
    }

    public record Run(@StoredIn(StoredZone.UTC) LocalDateTime ranAt, String ranBy, int findings, int notesChecked) {
    }

    /** @param run null = the month was never audited */
    public record Report(UUID companyId, String companyName, String companyDocument, String competence, Run run,
                         List<Finding> findings) {
    }
}
