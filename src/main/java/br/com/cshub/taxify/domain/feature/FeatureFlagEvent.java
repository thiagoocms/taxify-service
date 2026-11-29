package br.com.cshub.taxify.domain.feature;

import br.com.cshub.taxify.enumerated.FeatureEventType;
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

/**
 * One change of the feature catalog (ROM-RN-11): never updated nor deleted by the application. Before and after are
 * JSON objects ({@code {stage}}, {@code {killSwitch}}, {@code {added, removed}}) with ids only, never names; the reason
 * is required (10 to 500 characters).
 */
@Entity
@Table(name = "feature_flag_events")
public class FeatureFlagEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "id", length = 36, updatable = false, nullable = false)
    private UUID id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "feature_flag_id", length = 36, nullable = false, updatable = false)
    private UUID flagId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "event_type", length = 20, nullable = false, updatable = false)
    private FeatureEventType type;

    @Column(name = "before_value", columnDefinition = "text", updatable = false)
    private String beforeJson;

    @Column(name = "after_value", columnDefinition = "text", updatable = false)
    private String afterJson;

    @Column(name = "reason", length = 500, nullable = false, updatable = false)
    private String reason;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "actor_user_id", length = 36, updatable = false)
    private UUID actorUserId;

    @Column(name = "actor_login", length = 50, nullable = false, updatable = false)
    private String actorLogin;

    @Column(name = "actor_owner", nullable = false, updatable = false)
    private boolean actorOwner;

    /** America/Recife. */
    @Column(name = "created_date", nullable = false, updatable = false)
    private LocalDateTime createdDate;

    protected FeatureFlagEvent() {
    }

    public FeatureFlagEvent(UUID flagId, FeatureEventType type, String beforeJson, String afterJson, String reason,
                            UUID actorUserId, String actorLogin, boolean actorOwner, LocalDateTime createdDate) {
        this.flagId = flagId;
        this.type = type;
        this.beforeJson = beforeJson;
        this.afterJson = afterJson;
        this.reason = reason;
        this.actorUserId = actorUserId;
        this.actorLogin = actorLogin;
        this.actorOwner = actorOwner;
        this.createdDate = createdDate;
    }

    public UUID getId() {
        return id;
    }

    public UUID getFlagId() {
        return flagId;
    }

    public FeatureEventType getType() {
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

    public UUID getActorUserId() {
        return actorUserId;
    }

    public String getActorLogin() {
        return actorLogin;
    }

    public boolean isActorOwner() {
        return actorOwner;
    }

    public LocalDateTime getCreatedDate() {
        return createdDate;
    }
}
