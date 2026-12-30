package br.com.cshub.taxify.domain.fronteira;

import br.com.cshub.taxify.enumerated.FronteiraAdjustmentAction;
import br.com.cshub.taxify.enumerated.FronteiraAdjustmentMode;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/** One row of the trail of the manual ICMS adjustments (AJ-RN-17): written once, never changed or deleted. */
@Entity
@Table(name = "fronteira_icms_adjustment_events")
public class FronteiraAdjustmentEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "id", length = 36, updatable = false, nullable = false)
    private UUID id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "adjustment_id", length = 36, nullable = false, updatable = false)
    private UUID adjustmentId;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "company_id", length = 36, nullable = false, updatable = false)
    private UUID companyId;

    @Column(name = "period", length = 7, nullable = false, updatable = false)
    private String period;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "document_id", length = 36, nullable = false, updatable = false)
    private UUID documentId;

    @Column(name = "item_number", nullable = false, updatable = false)
    private int itemNumber;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "action", length = 10, nullable = false, updatable = false)
    private FronteiraAdjustmentAction action;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "mode", length = 10, nullable = false, updatable = false)
    private FronteiraAdjustmentMode mode;

    @Column(name = "calculated_value", precision = 15, scale = 2, updatable = false)
    private BigDecimal calculatedValue;

    @Column(name = "adjusted_value", precision = 15, scale = 2, updatable = false)
    private BigDecimal adjustedValue;

    @Column(name = "previous_adjusted_value", precision = 15, scale = 2, updatable = false)
    private BigDecimal previousAdjustedValue;

    @Column(name = "reason", length = 500, nullable = false, updatable = false)
    private String reason;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "user_id", length = 36, updatable = false)
    private UUID userId;

    @Column(name = "user_name", length = 150, updatable = false)
    private String userName;

    /** UTC, like every stored instant. */
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    public UUID getId() { return id; }
    public UUID getAdjustmentId() { return adjustmentId; }
    public void setAdjustmentId(UUID adjustmentId) { this.adjustmentId = adjustmentId; }
    public UUID getCompanyId() { return companyId; }
    public void setCompanyId(UUID companyId) { this.companyId = companyId; }
    public String getPeriod() { return period; }
    public void setPeriod(String period) { this.period = period; }
    public UUID getDocumentId() { return documentId; }
    public void setDocumentId(UUID documentId) { this.documentId = documentId; }
    public int getItemNumber() { return itemNumber; }
    public void setItemNumber(int itemNumber) { this.itemNumber = itemNumber; }
    public FronteiraAdjustmentAction getAction() { return action; }
    public void setAction(FronteiraAdjustmentAction action) { this.action = action; }
    public FronteiraAdjustmentMode getMode() { return mode; }
    public void setMode(FronteiraAdjustmentMode mode) { this.mode = mode; }
    public BigDecimal getCalculatedValue() { return calculatedValue; }
    public void setCalculatedValue(BigDecimal calculatedValue) { this.calculatedValue = calculatedValue; }
    public BigDecimal getAdjustedValue() { return adjustedValue; }
    public void setAdjustedValue(BigDecimal adjustedValue) { this.adjustedValue = adjustedValue; }
    public BigDecimal getPreviousAdjustedValue() { return previousAdjustedValue; }
    public void setPreviousAdjustedValue(BigDecimal previousAdjustedValue) { this.previousAdjustedValue = previousAdjustedValue; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public UUID getUserId() { return userId; }
    public void setUserId(UUID userId) { this.userId = userId; }
    public String getUserName() { return userName; }
    public void setUserName(String userName) { this.userName = userName; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
