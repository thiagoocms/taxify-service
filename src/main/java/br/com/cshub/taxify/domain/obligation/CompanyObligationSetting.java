package br.com.cshub.taxify.domain.obligation;

import br.com.cshub.taxify.domain.AbstractAuditingEntity;
import br.com.cshub.taxify.enumerated.ObligationSettingMode;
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

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;

/**
 * The firm exception for one company and obligation (FM-RN-03): {@code ALWAYS} or {@code NEVER} from a competence on.
 * No marking already made is changed by it.
 */
@Entity
@Table(name = "company_obligation_settings",
        uniqueConstraints = @UniqueConstraint(name = "uk_company_obligation_settings",
                columnNames = {"company_id", "obligation_code", "from_competence"}))
public class CompanyObligationSetting extends AbstractAuditingEntity {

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

    @Column(name = "obligation_code", length = 40, nullable = false, updatable = false)
    private String obligationCode;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "mode", length = 10, nullable = false)
    private ObligationSettingMode mode;

    /** Day 1 of the first competence the setting is valid for. */
    @Column(name = "from_competence", nullable = false, updatable = false)
    private LocalDate fromCompetence;

    protected CompanyObligationSetting() {
    }

    public CompanyObligationSetting(UUID accountingFirmId, UUID companyId, String obligationCode, ObligationSettingMode mode,
                                    YearMonth fromCompetence) {
        this.accountingFirmId = accountingFirmId;
        this.companyId = companyId;
        this.obligationCode = obligationCode;
        this.mode = mode;
        this.fromCompetence = fromCompetence.atDay(1);
    }

    public void changeMode(ObligationSettingMode mode) {
        this.mode = mode;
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

    public ObligationSettingMode getMode() {
        return mode;
    }

    public YearMonth getFromCompetence() {
        return YearMonth.from(fromCompetence);
    }
}
