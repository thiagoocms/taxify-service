package br.com.cshub.taxify.domain.manualrectification;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * The header of the manual rectification of one note (one row per note that ever had a manual correction): the version
 * every write of the three routes checks (MR-RN-30; kept under the lock of the note) and the fingerprint of the
 * corrections of the last assembled version (MR-RN-14).
 */
@Entity
@Table(name = "fiscal_document_manual_rects")
public class ManualRectification {

    @Id
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "document_id", length = 36, updatable = false, nullable = false)
    private UUID documentId;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "company_id", length = 36, nullable = false, updatable = false)
    private UUID companyId;

    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "fingerprint", length = 64)
    private String fingerprint;

    @Column(name = "last_modified_by", length = 150)
    private String lastModifiedBy;

    /** UTC, like every stored instant. */
    @Column(name = "last_modified_date")
    private LocalDateTime lastModifiedDate;

    @Column(name = "last_modified_by_name", length = 150)
    private String lastModifiedByName;

    protected ManualRectification() {
    }

    public ManualRectification(UUID documentId, UUID companyId) {
        this.documentId = documentId;
        this.companyId = companyId;
    }

    /** One more write of the manual state (even one that changes nothing visible counts). */
    public void nextVersion(String userId, String userName, LocalDateTime at) {
        this.version++;
        this.lastModifiedBy = userId;
        this.lastModifiedByName = userName;
        this.lastModifiedDate = at;
    }

    public UUID getDocumentId() { return documentId; }
    public UUID getCompanyId() { return companyId; }
    public long getVersion() { return version; }
    public String getFingerprint() { return fingerprint; }
    public void setFingerprint(String fingerprint) { this.fingerprint = fingerprint; }
    public String getLastModifiedBy() { return lastModifiedBy; }
    public LocalDateTime getLastModifiedDate() { return lastModifiedDate; }
    public String getLastModifiedByName() { return lastModifiedByName; }
}
