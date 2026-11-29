package br.com.cshub.taxify.domain.taxifybilling;

import br.com.cshub.taxify.domain.AbstractAuditingEntity;
import br.com.cshub.taxify.enumerated.ContactRequestStatus;
import br.com.cshub.taxify.enumerated.FirmSubscriptionStatus;
import br.com.cshub.taxify.enumerated.PlanCycle;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A contracting request (CC-RN-04): the checkout is off, so the final button records who asked and what was shown.
 * <ul>
 *   <li>One OPEN request per firm: {@code openFirmId} carries the firm's id while OPEN and null once HANDLED (unique
 *       key). Asking again while OPEN updates the chosen plan, version, cycle and quote.</li>
 *   <li>The version and the quoted amount are the ones shown at the time: a newer published version doesn't change
 *       them (CA-02b).</li>
 * </ul>
 */
@Entity
@Table(name = "billing_contact_requests")
public class BillingContactRequest extends AbstractAuditingEntity {

    public static final int NOTE_MAX = 300;

    @Id
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "id", length = 36, updatable = false, nullable = false)
    private UUID id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "accounting_firm_id", length = 36, nullable = false, updatable = false)
    private UUID accountingFirmId;

    /** The user who asked (the ADMIN); the latest one when asked again. */
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "user_id", length = 36, nullable = false)
    private UUID userId;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "platform_plan_id", length = 36)
    private UUID planId;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "plan_version_id", length = 36)
    private UUID planVersionId;

    @Column(name = "quoted_amount", precision = 15, scale = 2)
    private BigDecimal quotedAmount;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "cycle", length = 10)
    private PlanCycle cycle;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "firm_status", length = 24, nullable = false)
    private FirmSubscriptionStatus firmStatus;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", length = 10, nullable = false)
    private ContactRequestStatus status;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "open_firm_id", length = 36)
    private UUID openFirmId;

    /** America/Recife. */
    @Column(name = "requested_at", nullable = false)
    private LocalDateTime requestedAt;

    @Column(name = "handled_by", length = 50)
    private String handledBy;

    @Column(name = "handled_at")
    private LocalDateTime handledAt;

    @Column(name = "note", length = NOTE_MAX)
    private String note;

    protected BillingContactRequest() {
    }

    /** What the firm chose and was shown: no plan at all is a valid request ("quero conversar", CT-01). */
    public record Choice(UUID planId, UUID planVersionId, PlanCycle cycle, BigDecimal quotedAmount) {

        public static final Choice NONE = new Choice(null, null, null, null);
    }

    public static BillingContactRequest open(UUID firmId, UUID userId, Choice choice, FirmSubscriptionStatus firmStatus,
                                             LocalDateTime at) {
        BillingContactRequest request = new BillingContactRequest();
        request.id = UUID.randomUUID();
        request.accountingFirmId = firmId;
        request.status = ContactRequestStatus.OPEN;
        request.openFirmId = firmId;
        request.requestedAt = at;
        request.setDeleted(false);
        request.choose(userId, choice, firmStatus);
        return request;
    }

    /** Asked again while OPEN (CA-04): the new choice replaces the previous one; the request date is kept. */
    public void choose(UUID userId, Choice choice, FirmSubscriptionStatus firmStatus) {
        if (status != ContactRequestStatus.OPEN) {
            throw new IllegalStateException("a handled contracting request does not change");
        }
        this.userId = userId;
        this.planId = choice.planId();
        this.planVersionId = choice.planVersionId();
        this.cycle = choice.cycle();
        this.quotedAmount = choice.quotedAmount();
        this.firmStatus = firmStatus;
    }

    /** OPEN → HANDLED by the platform; handling again keeps the first handling. */
    public boolean handle(String by, LocalDateTime at, String note) {
        if (status != ContactRequestStatus.OPEN) {
            return false;
        }
        this.status = ContactRequestStatus.HANDLED;
        this.openFirmId = null;
        this.handledBy = by;
        this.handledAt = at;
        this.note = note;
        return true;
    }

    public UUID getId() {
        return id;
    }

    public UUID getAccountingFirmId() {
        return accountingFirmId;
    }

    public UUID getUserId() {
        return userId;
    }

    public UUID getPlanId() {
        return planId;
    }

    public UUID getPlanVersionId() {
        return planVersionId;
    }

    public BigDecimal getQuotedAmount() {
        return quotedAmount;
    }

    public PlanCycle getCycle() {
        return cycle;
    }

    public FirmSubscriptionStatus getFirmStatus() {
        return firmStatus;
    }

    public ContactRequestStatus getStatus() {
        return status;
    }

    public LocalDateTime getRequestedAt() {
        return requestedAt;
    }
}
