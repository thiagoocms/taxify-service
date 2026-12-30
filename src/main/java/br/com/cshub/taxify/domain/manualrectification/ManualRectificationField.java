package br.com.cshub.taxify.domain.manualrectification;

import br.com.cshub.taxify.domain.AbstractAuditingEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One active manual correction: the value of one field of one item of one note (MR-RN-02), with the reason and the
 * "ciência" of the rule (MR-RN-21). Undoing the field deletes the row; the trail is in {@link ManualRectificationEvent}.
 */
@Entity
@Table(name = "fiscal_document_manual_rect_fields",
        uniqueConstraints = @UniqueConstraint(name = "uk_fdmrf_target", columnNames = {"document_id", "item_number", "field"}))
public class ManualRectificationField extends AbstractAuditingEntity {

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

    @Column(name = "product_code", length = 60)
    private String productCode;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "field", length = 20, nullable = false, updatable = false)
    private RectifiableField field;

    @Column(name = "issued_value", length = 20)
    private String issuedValue;

    @Column(name = "manual_value", length = 20, nullable = false)
    private String manualValue;

    @Column(name = "reason", length = 500, nullable = false)
    private String reason;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "rule_ack_rule_id", length = 36)
    private UUID ruleAckRuleId;

    @Column(name = "rule_ack_modified_at")
    private LocalDateTime ruleAckModifiedAt;

    @Column(name = "modified_by_name", length = 150)
    private String modifiedByName;

    protected ManualRectificationField() {
    }

    public ManualRectificationField(UUID documentId, UUID companyId, int itemNumber, String productCode, RectifiableField field,
                                    String issuedValue) {
        this.documentId = documentId;
        this.companyId = companyId;
        this.itemNumber = itemNumber;
        this.productCode = productCode;
        this.field = field;
        this.issuedValue = issuedValue;
    }

    /** The "ciência" of the rule (MR-RN-21): the rule the analyst knew when writing - nulls when there was none. */
    public void acknowledge(UUID ruleId, LocalDateTime ruleModifiedAt) {
        this.ruleAckRuleId = ruleId;
        this.ruleAckModifiedAt = ruleModifiedAt;
    }

    public ManualFieldValue toValue() {
        return new ManualFieldValue(documentId, itemNumber, productCode, field, issuedValue, manualValue, reason, ruleAckRuleId,
                ruleAckModifiedAt, modifiedByName, getLastModifiedDate() != null ? getLastModifiedDate() : getCreatedDate());
    }

    public UUID getId() { return id; }
    public UUID getDocumentId() { return documentId; }
    public UUID getCompanyId() { return companyId; }
    public int getItemNumber() { return itemNumber; }
    public String getProductCode() { return productCode; }
    public RectifiableField getField() { return field; }
    public String getIssuedValue() { return issuedValue; }
    public String getManualValue() { return manualValue; }
    public void setManualValue(String manualValue) { this.manualValue = manualValue; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public UUID getRuleAckRuleId() { return ruleAckRuleId; }
    public LocalDateTime getRuleAckModifiedAt() { return ruleAckModifiedAt; }
    public String getModifiedByName() { return modifiedByName; }
    public void setModifiedByName(String modifiedByName) { this.modifiedByName = modifiedByName; }
}
