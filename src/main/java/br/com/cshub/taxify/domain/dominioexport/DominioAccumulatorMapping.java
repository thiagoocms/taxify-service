package br.com.cshub.taxify.domain.dominioexport;

import br.com.cshub.taxify.domain.AbstractAuditingEntity;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.company.Company;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.UUID;

/**
 * The Domínio accumulator of one entry CFOP (DOM-RN-28), for the whole firm ({@code company} null) or for one company,
 * which prevails. One per CFOP and scope: the unique key is {@code (firm, scopeKey, entryCfop, deletedMarker)} - the
 * marker is empty while the mapping is in force and holds the id once it is deleted, so the CFOP can be mapped again.
 */
@Entity
@Table(name = "dominio_accumulator_mappings")
public class DominioAccumulatorMapping extends AbstractAuditingEntity {

    public static final String FIRM_SCOPE_KEY = "FIRM";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "id", length = 36, updatable = false, nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "accounting_firm_id", nullable = false)
    private AccountingFirm accountingFirm;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "company_id")
    private Company company;

    @Column(name = "scope_key", length = 36, nullable = false)
    private String scopeKey;

    @Column(name = "entry_cfop", columnDefinition = "char(4)", length = 4, nullable = false)
    private String entryCfop;

    @Column(name = "accumulator_code", length = 10, nullable = false)
    private String accumulatorCode;

    @Column(name = "deleted_marker", length = 36, nullable = false)
    private String deletedMarker = "";

    protected DominioAccumulatorMapping() {
    }

    public DominioAccumulatorMapping(AccountingFirm firm, Company company, String entryCfop, String accumulatorCode) {
        this.accountingFirm = firm;
        this.company = company;
        this.scopeKey = company == null ? FIRM_SCOPE_KEY : company.getId().toString();
        this.entryCfop = entryCfop;
        this.accumulatorCode = accumulatorCode;
    }

    public UUID getId() {
        return id;
    }

    public AccountingFirm getAccountingFirm() {
        return accountingFirm;
    }

    /** Null = the firm's mapping. */
    public Company getCompany() {
        return company;
    }

    public AccumulatorScope getScope() {
        return company == null ? AccumulatorScope.FIRM : AccumulatorScope.COMPANY;
    }

    public String getScopeKey() {
        return scopeKey;
    }

    public String getEntryCfop() {
        return entryCfop;
    }

    public String getAccumulatorCode() {
        return accumulatorCode;
    }

    public void changeCode(String accumulatorCode) {
        this.accumulatorCode = accumulatorCode;
    }

    /** Logical delete; the id in the marker frees the CFOP of this scope for a new mapping. */
    public void remove() {
        setDeleted(true);
        this.deletedMarker = id.toString();
    }
}
