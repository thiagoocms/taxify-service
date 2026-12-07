package br.com.cshub.taxify.domain;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import jakarta.persistence.Column;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.MappedSuperclass;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedBy;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;


@MappedSuperclass
@EntityListeners(AuditingEntityListener.class)
public abstract class AbstractAuditingEntity {

    @CreatedBy
    @Column(name = "created_by", nullable = false, length = 50, updatable = false)
    private String createdBy;

    @CreatedDate
    @Column(name = "created_date", nullable = false, updatable = false)
    @StoredIn(StoredZone.UTC)
    private LocalDateTime createdDate;

    @LastModifiedBy
    @Column(name = "last_modified_by", length = 50)
    private String lastModifiedBy;

    @LastModifiedDate
    @Column(name = "last_modified_date")
    @StoredIn(StoredZone.UTC)
    private LocalDateTime lastModifiedDate;

    @Column(nullable = false)
    private boolean deleted;

    public String getCreatedBy() {
        return createdBy;
    }

    public LocalDateTime getCreatedDate() {
        return createdDate;
    }

    public String getLastModifiedBy() {
        return lastModifiedBy;
    }

    public LocalDateTime getLastModifiedDate() {
        return lastModifiedDate;
    }

    public boolean isDeleted() {
        return deleted;
    }

    public void setDeleted(boolean deleted) {
        this.deleted = deleted;
    }

    /**
     * Copies the auditing columns of another row, unchanged - for an entity that is a copy of a stored one (the legacy
     * fiscal documents copied to the new model keep who and when created them). Not for regular writes, whose auditing
     * is filled by the {@link AuditingEntityListener}.
     */
    protected final void restoreAuditingFrom(AbstractAuditingEntity source) {
        this.createdBy = source.createdBy;
        this.createdDate = source.createdDate;
        this.lastModifiedBy = source.lastModifiedBy;
        this.lastModifiedDate = source.lastModifiedDate;
        this.deleted = source.deleted;
    }
}
