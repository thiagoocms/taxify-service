package br.com.cshub.taxify.domain.platformplan;

import br.com.cshub.taxify.domain.AbstractAuditingEntity;
import br.com.cshub.taxify.enumerated.PlanVisibility;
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

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * A Taxify plan the CS Hub sells to the firms (CC-RN-01), edited in the platform console. {@code code} is unique and
 * never changes; the showcase always shows the current name and description. What goes to the contract (price,
 * limits, modules) lives in its versions ({@link PlatformPlanVersion}). {@code active = false} takes it off sale, and
 * the subscriptions in course go on.
 */
@Entity
@Table(name = "platform_plans")
public class PlatformPlan extends AbstractAuditingEntity {

    public static final int CODE_MAX = 40;
    public static final int NAME_MAX = 150;
    public static final int DESCRIPTION_MAX = 1000;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "id", length = 36, updatable = false, nullable = false)
    private UUID id;

    @Column(name = "code", length = CODE_MAX, nullable = false, updatable = false)
    private String code;

    @Column(name = "name", length = NAME_MAX, nullable = false)
    private String name;

    @Column(name = "description", length = DESCRIPTION_MAX)
    private String description;

    @Column(name = "display_order", nullable = false)
    private int displayOrder;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "visibility", length = 10, nullable = false)
    private PlanVisibility visibility;

    @Column(name = "active", nullable = false)
    private boolean active = true;

    public PlatformPlan() {
    }

    public PlatformPlan(UUID id, String code, String name, String description, Integer displayOrder,
                        PlanVisibility visibility, Boolean active) {
        this.id = id;
        this.code = code;
        this.name = name;
        this.description = description;
        this.displayOrder = displayOrder == null ? 0 : displayOrder;
        this.visibility = visibility;
        this.active = active == null || active;
    }

    /** The editable fields of another (the console's body): everything but the code, which never changes. */
    public void mergeEditable(PlatformPlan source) {
        this.name = source.name;
        this.description = source.description;
        this.displayOrder = source.displayOrder;
        this.visibility = source.visibility;
        this.active = source.active;
    }

    /** The fields of the trail (CC-RN-01e), in a fixed order. */
    public Map<String, Object> snapshot() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("code", code);
        fields.put("name", name);
        fields.put("description", description);
        fields.put("displayOrder", displayOrder);
        fields.put("visibility", visibility == null ? null : visibility.name());
        fields.put("active", active);
        return fields;
    }

    public UUID getId() {
        return id;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public int getDisplayOrder() {
        return displayOrder;
    }

    public PlanVisibility getVisibility() {
        return visibility;
    }

    public boolean isActive() {
        return active;
    }

    public boolean isPublic() {
        return visibility == PlanVisibility.PUBLIC;
    }
}
