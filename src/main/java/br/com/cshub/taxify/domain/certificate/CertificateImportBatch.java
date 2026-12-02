package br.com.cshub.taxify.domain.certificate;

import br.com.cshub.taxify.domain.AbstractAuditingEntity;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.enumerated.CertificateImportResult;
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

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

/**
 * One bulk import of A1 certificates (CI-RN-17, CI-RN-18): who, when, how many files and how many of each result.
 * Instants are stored in UTC. The counters are read-only here: they are only ever changed by the incremental
 * {@code UPDATE} of {@code CertificateImportBatchCounters}, so two instances adding blocks never overwrite one another.
 */
@Entity
@Table(name = "certificate_import_batches")
public class CertificateImportBatch extends AbstractAuditingEntity {

    /** CI-RN-18: an open batch older than this takes no more items and shows as interrupted. */
    public static final Duration MAX_OPEN = Duration.ofHours(2);

    public enum Status { OPEN, FINISHED, INTERRUPTED }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "id", length = 36, updatable = false, nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "accounting_firm_id", nullable = false, updatable = false)
    private AccountingFirm accountingFirm;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false, updatable = false)
    private User user;

    @Column(name = "started_at", nullable = false, updatable = false)
    private LocalDateTime startedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;

    @Column(name = "expected_files", nullable = false, updatable = false)
    private int expectedFiles;

    @Column(name = "processed_files", insertable = false, updatable = false)
    private int processedFiles;

    @Column(name = "linked", insertable = false, updatable = false)
    private int linked;
    @Column(name = "replaced", insertable = false, updatable = false)
    private int replaced;
    @Column(name = "kept_current", insertable = false, updatable = false)
    private int keptCurrent;
    @Column(name = "already_current", insertable = false, updatable = false)
    private int alreadyCurrent;
    @Column(name = "duplicate", insertable = false, updatable = false)
    private int duplicate;
    @Column(name = "company_not_found", insertable = false, updatable = false)
    private int companyNotFound;
    @Column(name = "company_ambiguous", insertable = false, updatable = false)
    private int companyAmbiguous;
    @Column(name = "company_inactive", insertable = false, updatable = false)
    private int companyInactive;
    @Column(name = "wrong_password", insertable = false, updatable = false)
    private int wrongPassword;
    @Column(name = "invalid_file", insertable = false, updatable = false)
    private int invalidFile;
    @Column(name = "no_cnpj", insertable = false, updatable = false)
    private int noCnpj;
    @Column(name = "expired", insertable = false, updatable = false)
    private int expired;
    @Column(name = "batch_limit", insertable = false, updatable = false)
    private int batchLimit;
    @Column(name = "error", insertable = false, updatable = false)
    private int error;

    protected CertificateImportBatch() {
    }

    public CertificateImportBatch(AccountingFirm accountingFirm, User user, Instant startedAt, int expectedFiles) {
        this.accountingFirm = accountingFirm;
        this.user = user;
        this.startedAt = LocalDateTime.ofInstant(startedAt.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
        this.expectedFiles = expectedFiles;
    }

    public UUID getId() {
        return id;
    }

    public AccountingFirm getAccountingFirm() {
        return accountingFirm;
    }

    public User getUser() {
        return user;
    }

    public Instant startedAt() {
        return startedAt.toInstant(ZoneOffset.UTC);
    }

    public Instant finishedAt() {
        return finishedAt == null ? null : finishedAt.toInstant(ZoneOffset.UTC);
    }

    public void finish(Instant at) {
        this.finishedAt = LocalDateTime.ofInstant(at.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    public int getExpectedFiles() {
        return expectedFiles;
    }

    public int getProcessedFiles() {
        return processedFiles;
    }

    /** CI-RN-18: calculated on reading, no scheduler. */
    public Status status(Instant now) {
        if (finishedAt != null) {
            return Status.FINISHED;
        }
        return startedAt().plus(MAX_OPEN).isBefore(now) ? Status.INTERRUPTED : Status.OPEN;
    }

    /** The counters, every result present. */
    public Map<CertificateImportResult, Integer> summary() {
        Map<CertificateImportResult, Integer> summary = new EnumMap<>(CertificateImportResult.class);
        summary.put(CertificateImportResult.LINKED, linked);
        summary.put(CertificateImportResult.REPLACED, replaced);
        summary.put(CertificateImportResult.KEPT_CURRENT, keptCurrent);
        summary.put(CertificateImportResult.ALREADY_CURRENT, alreadyCurrent);
        summary.put(CertificateImportResult.DUPLICATE, duplicate);
        summary.put(CertificateImportResult.COMPANY_NOT_FOUND, companyNotFound);
        summary.put(CertificateImportResult.COMPANY_AMBIGUOUS, companyAmbiguous);
        summary.put(CertificateImportResult.COMPANY_INACTIVE, companyInactive);
        summary.put(CertificateImportResult.WRONG_PASSWORD, wrongPassword);
        summary.put(CertificateImportResult.INVALID_FILE, invalidFile);
        summary.put(CertificateImportResult.NO_CNPJ, noCnpj);
        summary.put(CertificateImportResult.EXPIRED, expired);
        summary.put(CertificateImportResult.BATCH_LIMIT, batchLimit);
        summary.put(CertificateImportResult.ERROR, error);
        return summary;
    }
}
