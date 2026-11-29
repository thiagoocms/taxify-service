package br.com.cshub.taxify.domain.feature;

import br.com.cshub.taxify.common.ChangeStamps.Stamp;
import br.com.cshub.taxify.enumerated.FeatureStage;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A feature of the catalog (ROM-RN-01): created only by a migration from the code's {@code FeatureDefinition}. The
 * console changes only the stage and the kill switch (and the firm list, in {@code feature_flag_firms}); every change
 * bumps {@link #getVersion() version} (ROM-RN-08). Not on {@code AbstractAuditingEntity}: the table has no
 * {@code deleted} (a feature that is gone goes to {@code DEPRECATED}) and the audit columns come from the change's
 * {@link Stamp}.
 *
 * <p>The stage is kept as text: a value the code doesn't know reads as {@code null} and the feature is off, instead of
 * failing the load of the whole catalog.
 */
@Entity
@Table(name = "feature_flags")
public class FeatureFlag {

    @Id
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "id", length = 36, updatable = false, nullable = false)
    private UUID id;

    @Column(name = "application", length = 30, nullable = false, updatable = false)
    private String application;

    @Column(name = "flag_key", length = 100, nullable = false, updatable = false)
    private String key;

    @Column(name = "name", length = 120, nullable = false, updatable = false)
    private String name;

    @Column(name = "description", length = 500, nullable = false, updatable = false)
    private String description;

    @Column(name = "spec_ref", length = 200, updatable = false)
    private String specRef;

    @Column(name = "stage", length = 15, nullable = false)
    private String stage;

    @Column(name = "kill_switch", nullable = false)
    private boolean killSwitch;

    @Column(name = "requires_owner", nullable = false, updatable = false)
    private boolean requiresOwner;

    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "created_by", length = 50, nullable = false, updatable = false)
    private String createdBy;

    @Column(name = "created_date", nullable = false, updatable = false)
    private LocalDateTime createdDate;

    @Column(name = "last_modified_by", length = 50)
    private String lastModifiedBy;

    @Column(name = "last_modified_date")
    private LocalDateTime lastModifiedDate;

    protected FeatureFlag() {
    }

    /** {@code null} when the text in the database is no stage the code knows (always off). */
    public FeatureStage getStage() {
        return FeatureStage.parse(stage).orElse(null);
    }

    /** ROM-RN-02: any stage to any other; who may do it is {@link FeatureChangePolicy}'s. */
    public void changeStage(FeatureStage to, Stamp stamp) {
        this.stage = to.name();
        touch(stamp);
    }

    public void setKillSwitch(boolean active, Stamp stamp) {
        this.killSwitch = active;
        touch(stamp);
    }

    /** A change of the firm list: the flag's version moves too (ROM-RN-08), so two consoles never overwrite each other. */
    public void firmsChanged(Stamp stamp) {
        touch(stamp);
    }

    private void touch(Stamp stamp) {
        this.version++;
        this.lastModifiedBy = stamp.login();
        this.lastModifiedDate = stamp.at();
    }

    public UUID getId() {
        return id;
    }

    public String getApplication() {
        return application;
    }

    public String getKey() {
        return key;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public String getSpecRef() {
        return specRef;
    }

    public boolean isKillSwitch() {
        return killSwitch;
    }

    public boolean isRequiresOwner() {
        return requiresOwner;
    }

    public long getVersion() {
        return version;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public LocalDateTime getCreatedDate() {
        return createdDate;
    }

    /** The last change, or the creation when it never changed. */
    public String getUpdatedBy() {
        return lastModifiedBy == null ? createdBy : lastModifiedBy;
    }

    public LocalDateTime getUpdatedAt() {
        return lastModifiedDate == null ? createdDate : lastModifiedDate;
    }
}
