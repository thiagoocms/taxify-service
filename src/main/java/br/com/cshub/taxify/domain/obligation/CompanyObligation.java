package br.com.cshub.taxify.domain.obligation;

import br.com.cshub.taxify.domain.AbstractAuditingEntity;
import br.com.cshub.taxify.enumerated.ObligationStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;

/**
 * The user marking of one obligation of one company in one competence (FM-RN-06, FM-RN-08): the only thing stored of
 * the board - everything else is calculated at each reading. Keeps the catalog version and the deadline seen when it was
 * marked (a later version of the catalog does not move it). {@code version} is the optimistic lock.
 */
@Entity
@Table(name = "company_obligations",
        uniqueConstraints = @UniqueConstraint(name = "uk_company_obligations",
                columnNames = {"company_id", "obligation_code", "competence"}))
public class CompanyObligation extends AbstractAuditingEntity {

    public static final int AMOUNT_SCALE = 2;
    public static final int NOTES_MAX = 500;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "id", length = 36, updatable = false, nullable = false)
    private UUID id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "accounting_firm_id", length = 36, nullable = false, updatable = false)
    private UUID accountingFirmId;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "company_id", length = 36, nullable = false, updatable = false)
    private UUID companyId;

    /** The identity of the obligation across catalog versions (FM-RN-06). */
    @Column(name = "obligation_code", length = 40, nullable = false, updatable = false)
    private String obligationCode;

    /** The catalog row (version) seen at the last marking: a snapshot, not part of the key. */
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "obligation_type_id", length = 36, nullable = false)
    private UUID obligationTypeId;

    @Column(name = "obligation_version", nullable = false)
    private int obligationVersion;

    /** Day 1 of the competence. */
    @Column(name = "competence", nullable = false, updatable = false)
    private LocalDate competence;

    @Column(name = "due_date")
    private LocalDate dueDate;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", length = 15, nullable = false)
    private ObligationStatus status;

    @Column(name = "amount", precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(name = "done_at")
    private LocalDate doneAt;

    @Column(name = "notes", length = NOTES_MAX)
    private String notes;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    protected CompanyObligation() {
    }

    public CompanyObligation(UUID accountingFirmId, UUID companyId, String obligationCode, YearMonth competence) {
        this.accountingFirmId = accountingFirmId;
        this.companyId = companyId;
        this.obligationCode = obligationCode;
        this.competence = competence.atDay(1);
    }

    /** Records the marking with the catalog version and the deadline seen now (FM-RN-06). */
    public void mark(ObligationStatus status, BigDecimal amount, LocalDate doneAt, String notes, UUID obligationTypeId,
                     int obligationVersion, LocalDate dueDate) {
        this.obligationTypeId = obligationTypeId;
        this.status = status;
        this.amount = amount == null ? null : amount.setScale(AMOUNT_SCALE, RoundingMode.HALF_UP);
        this.doneAt = doneAt;
        this.notes = notes == null || notes.isBlank() ? null : notes.strip();
        this.obligationVersion = obligationVersion;
        this.dueDate = dueDate;
    }

    public UUID getId() {
        return id;
    }

    public UUID getAccountingFirmId() {
        return accountingFirmId;
    }

    public UUID getCompanyId() {
        return companyId;
    }

    public String getObligationCode() {
        return obligationCode;
    }

    public UUID getObligationTypeId() {
        return obligationTypeId;
    }

    public int getObligationVersion() {
        return obligationVersion;
    }

    public YearMonth getCompetence() {
        return YearMonth.from(competence);
    }

    public LocalDate getDueDate() {
        return dueDate;
    }

    public ObligationStatus getStatus() {
        return status;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public LocalDate getDoneAt() {
        return doneAt;
    }

    public String getNotes() {
        return notes;
    }

    public long getVersion() {
        return version;
    }
}
