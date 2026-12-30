package br.com.cshub.taxify.domain.fronteira;

import br.com.cshub.taxify.domain.AbstractAuditingEntity;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.enumerated.FronteiraAdjustmentLevel;
import br.com.cshub.taxify.enumerated.FronteiraAdjustmentMode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * The ICMS the fiscal set by hand for one note ({@code itemNumber} 0) or one item of a note, in one period of the
 * Fronteira PE report (spec 2026-12-30, AJ-RN-01 to 17). It is not a rule: it never touches another note, item or
 * period. One row per active target; undoing it deletes the row. {@code version} is kept by the service under the lock of
 * the document, so even saving the same value again counts as a new version.
 */
@Entity
@Table(name = "fronteira_icms_adjustments",
        uniqueConstraints = @UniqueConstraint(name = "uk_fia_target", columnNames = {"company_id", "period", "document_id", "item_number"}))
public class FronteiraAdjustment extends AbstractAuditingEntity {

    /** {@code itemNumber} of an adjustment of the whole note (a unique key does not take NULL). */
    public static final int NOTE_LEVEL = 0;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "id", length = 36, updatable = false, nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "company_id", nullable = false, updatable = false)
    private Company company;

    /** "2026-12". */
    @Column(name = "period", length = 7, nullable = false, updatable = false)
    private String period;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "document_id", length = 36, nullable = false, updatable = false)
    private UUID documentId;

    @Column(name = "item_number", nullable = false, updatable = false)
    private int itemNumber = NOTE_LEVEL;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "mode", length = 10, nullable = false)
    private FronteiraAdjustmentMode mode;

    @Column(name = "adjusted_value", precision = 15, scale = 2, nullable = false)
    private BigDecimal adjustedValue;

    /** Taxify's own calculation of the target when the adjustment was saved (AJ-RN-14). */
    @Column(name = "calculated_value", precision = 15, scale = 2)
    private BigDecimal calculatedValue;

    @Column(name = "reason", length = 500, nullable = false)
    private String reason;

    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "created_by_name", length = 150)
    private String createdByName;

    @Column(name = "modified_by_name", length = 150)
    private String modifiedByName;

    public FronteiraAdjustmentLevel level() {
        return itemNumber == NOTE_LEVEL ? FronteiraAdjustmentLevel.NOTA : FronteiraAdjustmentLevel.ITEM;
    }

    public boolean isNoteLevel() {
        return itemNumber == NOTE_LEVEL;
    }

    /** The next version, counted when the row is changed - also by a save with the same values. */
    public void nextVersion() {
        version++;
    }

    public UUID getId() { return id; }
    public Company getCompany() { return company; }
    public void setCompany(Company company) { this.company = company; }
    public String getPeriod() { return period; }
    public void setPeriod(String period) { this.period = period; }
    public UUID getDocumentId() { return documentId; }
    public void setDocumentId(UUID documentId) { this.documentId = documentId; }
    public int getItemNumber() { return itemNumber; }
    public void setItemNumber(int itemNumber) { this.itemNumber = itemNumber; }
    public FronteiraAdjustmentMode getMode() { return mode; }
    public void setMode(FronteiraAdjustmentMode mode) { this.mode = mode; }
    public BigDecimal getAdjustedValue() { return adjustedValue; }
    public void setAdjustedValue(BigDecimal adjustedValue) { this.adjustedValue = adjustedValue; }
    public BigDecimal getCalculatedValue() { return calculatedValue; }
    public void setCalculatedValue(BigDecimal calculatedValue) { this.calculatedValue = calculatedValue; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public long getVersion() { return version; }
    public String getCreatedByName() { return createdByName; }
    public void setCreatedByName(String createdByName) { this.createdByName = createdByName; }
    public String getModifiedByName() { return modifiedByName; }
    public void setModifiedByName(String modifiedByName) { this.modifiedByName = modifiedByName; }
}
