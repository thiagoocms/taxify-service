package br.com.cshub.taxify.domain.manualrectification;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.util.UUID;

/** One row of the trail of the manual rectification (MR-RN-31): written once, never changed or deleted. */
@Entity
@Table(name = "fiscal_document_manual_rect_events")
public class ManualRectificationEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "id", length = 36, updatable = false, nullable = false)
    private UUID id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "document_id", length = 36, nullable = false, updatable = false)
    private UUID documentId;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "company_id", length = 36, nullable = false, updatable = false)
    private UUID companyId;

    @Column(name = "item_number", nullable = false, updatable = false)
    private int itemNumber;

    @Column(name = "product_code", length = 60, updatable = false)
    private String productCode;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "field", length = 20, nullable = false, updatable = false)
    private RectifiableField field;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "action", length = 20, nullable = false, updatable = false)
    private ManualAction action;

    @Column(name = "issued_value", length = 20, updatable = false)
    private String issuedValue;

    @Column(name = "before_value", length = 20, updatable = false)
    private String beforeValue;

    @Column(name = "after_value", length = 20, updatable = false)
    private String afterValue;

    @Column(name = "rule_value", length = 20, updatable = false)
    private String ruleValue;

    @Column(name = "reason", length = 500, nullable = false, updatable = false)
    private String reason;

    @Column(name = "rule_updated", nullable = false, updatable = false)
    private boolean ruleUpdated;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "user_id", length = 36, updatable = false)
    private UUID userId;

    @Column(name = "user_name", length = 150, updatable = false)
    private String userName;

    /** UTC, like every stored instant. */
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    protected ManualRectificationEvent() {
    }

    public ManualRectificationEvent(UUID documentId, UUID companyId, int itemNumber, String productCode, RectifiableField field,
                                    ManualAction action, String issuedValue, String beforeValue, String afterValue,
                                    String ruleValue, String reason, boolean ruleUpdated, UUID userId, String userName,
                                    LocalDateTime createdAt) {
        this.documentId = documentId;
        this.companyId = companyId;
        this.itemNumber = itemNumber;
        this.productCode = productCode;
        this.field = field;
        this.action = action;
        this.issuedValue = issuedValue;
        this.beforeValue = beforeValue;
        this.afterValue = afterValue;
        this.ruleValue = ruleValue;
        this.reason = reason;
        this.ruleUpdated = ruleUpdated;
        this.userId = userId;
        this.userName = userName;
        this.createdAt = createdAt;
    }

    public UUID getId() { return id; }
    public UUID getDocumentId() { return documentId; }
    public UUID getCompanyId() { return companyId; }
    public int getItemNumber() { return itemNumber; }
    public String getProductCode() { return productCode; }
    public RectifiableField getField() { return field; }
    public ManualAction getAction() { return action; }
    public String getIssuedValue() { return issuedValue; }
    public String getBeforeValue() { return beforeValue; }
    public String getAfterValue() { return afterValue; }
    public String getRuleValue() { return ruleValue; }
    public String getReason() { return reason; }
    public boolean isRuleUpdated() { return ruleUpdated; }
    public UUID getUserId() { return userId; }
    public String getUserName() { return userName; }
    public LocalDateTime getCreatedAt() { return createdAt; }
}
