package br.com.cshub.taxify.domain.platformplan;

import br.com.cshub.taxify.enumerated.PlatformPlanEventType;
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

import java.time.LocalDateTime;
import java.util.UUID;

/** One action on the Taxify plan catalog (CC-RN-01e): never updated nor deleted by the application. */
@Entity
@Table(name = "platform_plan_events")
public class PlatformPlanEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "id", length = 36, updatable = false, nullable = false)
    private UUID id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "platform_plan_id", length = 36, nullable = false, updatable = false)
    private UUID planId;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "plan_version_id", length = 36, updatable = false)
    private UUID versionId;

    @Column(name = "version_number", updatable = false)
    private Integer versionNumber;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "type", length = 30, nullable = false, updatable = false)
    private PlatformPlanEventType type;

    @Column(name = "before_json", columnDefinition = "text", updatable = false)
    private String beforeJson;

    @Column(name = "after_json", columnDefinition = "text", updatable = false)
    private String afterJson;

    @Column(name = "reason", length = 500, updatable = false)
    private String reason;

    @Column(name = "actor", length = 50, nullable = false, updatable = false)
    private String actor;

    /** America/Recife. */
    @Column(name = "created_date", nullable = false, updatable = false)
    private LocalDateTime createdDate;

    protected PlatformPlanEvent() {
    }

    public PlatformPlanEvent(UUID planId, UUID versionId, Integer versionNumber, PlatformPlanEventType type,
                             String beforeJson, String afterJson, String reason, String actor, LocalDateTime createdDate) {
        this.planId = planId;
        this.versionId = versionId;
        this.versionNumber = versionNumber;
        this.type = type;
        this.beforeJson = beforeJson;
        this.afterJson = afterJson;
        this.reason = reason;
        this.actor = actor;
        this.createdDate = createdDate;
    }

    public UUID getId() {
        return id;
    }

    public UUID getPlanId() {
        return planId;
    }

    public Integer getVersionNumber() {
        return versionNumber;
    }

    public PlatformPlanEventType getType() {
        return type;
    }

    public String getBeforeJson() {
        return beforeJson;
    }

    public String getAfterJson() {
        return afterJson;
    }

    public String getReason() {
        return reason;
    }

    public String getActor() {
        return actor;
    }

    public LocalDateTime getCreatedDate() {
        return createdDate;
    }
}
