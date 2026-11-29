package br.com.cshub.taxify.domain.platformplan;

import br.com.cshub.taxify.domain.AbstractAuditingEntity;
import br.com.cshub.taxify.enumerated.PlanFeature;
import br.com.cshub.taxify.enumerated.PlanPriceStatus;
import br.com.cshub.taxify.enumerated.PlanPricingModel;
import br.com.cshub.taxify.enumerated.PlanVersionStatus;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import org.hibernate.annotations.Fetch;
import org.hibernate.annotations.FetchMode;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * A version of a Taxify plan (CC-RN-01): price, limits and modules - what goes to the contract.
 * <ul>
 *   <li>DRAFT → PUBLISHED → SUPERSEDED. Only a DRAFT changes ({@link #edit}); a published or superseded version is
 *       immutable, and so are its tiers and modules. To change the price, a new version is made from the published one
 *       ({@link #copyAsDraft}) and published.</li>
 *   <li>{@code publishedPlanId}/{@code draftPlanId} carry the plan's id while the version is PUBLISHED/DRAFT, null
 *       otherwise: their unique keys keep at most one of each per plan, also with two instances at once.</li>
 * </ul>
 * The tiers and modules load with one query for all the versions read together (SUBSELECT): a fixed number of queries
 * per screen.
 */
@Entity
@Table(name = "platform_plan_versions")
public class PlatformPlanVersion extends AbstractAuditingEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "id", length = 36, updatable = false, nullable = false)
    private UUID id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "platform_plan_id", length = 36, nullable = false, updatable = false)
    private UUID planId;

    @Column(name = "number", nullable = false, updatable = false)
    private int number;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", length = 12, nullable = false)
    private PlanVersionStatus status;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "price_status", length = 12, nullable = false)
    private PlanPriceStatus priceStatus;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "pricing_model", length = 24, nullable = false)
    private PlanPricingModel pricingModel;

    @Column(name = "monthly_amount", precision = 15, scale = 2)
    private BigDecimal monthlyAmount;

    @Column(name = "annual_enabled", nullable = false)
    private boolean annualEnabled;

    @Column(name = "annual_discount_percent", precision = 5, scale = 2)
    private BigDecimal annualDiscountPercent;

    @Column(name = "max_companies")
    private Integer maxCompanies;

    @Column(name = "max_users")
    private Integer maxUsers;

    @Column(name = "published_at")
    private LocalDateTime publishedAt;

    @Column(name = "published_by", length = 50)
    private String publishedBy;

    @Column(name = "superseded_at")
    private LocalDateTime supersededAt;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "published_plan_id", length = 36)
    private UUID publishedPlanId;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "draft_plan_id", length = 36)
    private UUID draftPlanId;

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(name = "platform_plan_version_tiers", joinColumns = @JoinColumn(name = "plan_version_id"))
    @OrderBy("fromCompanies ASC")
    @Fetch(FetchMode.SUBSELECT)
    private List<PlanTier> tiers = new ArrayList<>();

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(name = "platform_plan_version_modules", joinColumns = @JoinColumn(name = "plan_version_id"))
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "module", length = 40, nullable = false)
    @Fetch(FetchMode.SUBSELECT)
    private Set<PlanFeature> modules = new HashSet<>();

    protected PlatformPlanVersion() {
    }

    private PlatformPlanVersion(UUID planId, int number, PlanVersionTerms terms) {
        this.planId = planId;
        this.number = number;
        this.status = PlanVersionStatus.DRAFT;
        this.draftPlanId = planId;
        setDeleted(false);
        apply(terms);
    }

    /** A new DRAFT with these terms (the v1 of a new plan is {@link PlanVersionTerms#EMPTY}). */
    public static PlatformPlanVersion draft(UUID planId, int number, PlanVersionTerms terms) {
        return new PlatformPlanVersion(planId, number, terms);
    }

    /** The next version, a DRAFT copy of this one's terms (CC-RN-01: "cópia da atual em DRAFT"). */
    public PlatformPlanVersion copyAsDraft(int nextNumber) {
        return new PlatformPlanVersion(planId, nextNumber, terms());
    }

    /** Only a DRAFT changes: anything else is a bug of the caller, which checks it first (409 version.immutable). */
    public void edit(PlanVersionTerms terms) {
        requireDraft();
        apply(terms);
    }

    /** DRAFT → PUBLISHED: on sale and immutable from now on. */
    public void publish(String by, LocalDateTime at) {
        requireDraft();
        this.status = PlanVersionStatus.PUBLISHED;
        this.draftPlanId = null;
        this.publishedPlanId = planId;
        this.publishedBy = by;
        this.publishedAt = at;
    }

    /** PUBLISHED → SUPERSEDED, when a newer version is published. */
    public void supersede(LocalDateTime at) {
        if (status != PlanVersionStatus.PUBLISHED) {
            throw new IllegalStateException("only a published version is superseded");
        }
        this.status = PlanVersionStatus.SUPERSEDED;
        this.publishedPlanId = null;
        this.supersededAt = at;
    }

    public boolean isDraft() {
        return status == PlanVersionStatus.DRAFT;
    }

    public boolean isPublished() {
        return status == PlanVersionStatus.PUBLISHED;
    }

    private void requireDraft() {
        if (status != PlanVersionStatus.DRAFT) {
            throw new IllegalStateException("a " + status + " plan version is immutable");
        }
    }

    private void apply(PlanVersionTerms terms) {
        this.priceStatus = terms.priceStatus();
        this.pricingModel = terms.pricingModel();
        this.monthlyAmount = terms.monthlyAmount();
        this.annualEnabled = terms.annualEnabled();
        this.annualDiscountPercent = terms.annualDiscountPercent();
        this.maxCompanies = terms.maxCompanies();
        this.maxUsers = terms.maxUsers();
        this.tiers.clear();
        terms.tiers().forEach(tier -> this.tiers.add(new PlanTier(tier)));
        this.modules.clear();
        this.modules.addAll(terms.modules());
    }

    public PlanVersionTerms terms() {
        return new PlanVersionTerms(priceStatus, pricingModel, monthlyAmount, tiers.stream().map(PlanTier::toTerms).toList(),
                annualEnabled, annualDiscountPercent, maxCompanies, maxUsers,
                modules.isEmpty() ? Set.of() : EnumSet.copyOf(modules));
    }

    /** The fields of the trail (CC-RN-01e), in a fixed order; amounts as text, so the JSON never loses a decimal. */
    public Map<String, Object> snapshot() {
        PlanVersionTerms terms = terms();
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("number", number);
        fields.put("status", status.name());
        fields.put("priceStatus", terms.priceStatus().name());
        fields.put("pricingModel", terms.pricingModel().name());
        fields.put("monthlyAmount", plain(terms.monthlyAmount()));
        fields.put("tiers", terms.tiers().stream().map(tier -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("fromCompanies", tier.fromCompanies());
            row.put("toCompanies", tier.toCompanies());
            row.put("monthlyAmount", plain(tier.monthlyAmount()));
            return row;
        }).toList());
        fields.put("annualEnabled", terms.annualEnabled());
        fields.put("annualDiscountPercent", plain(terms.annualDiscountPercent()));
        fields.put("maxCompanies", terms.maxCompanies());
        fields.put("maxUsers", terms.maxUsers());
        fields.put("modules", terms.modules().stream().map(Enum::name).sorted().toList());
        return fields;
    }

    private static String plain(BigDecimal value) {
        return value == null ? null : value.toPlainString();
    }

    public UUID getId() {
        return id;
    }

    public UUID getPlanId() {
        return planId;
    }

    public int getNumber() {
        return number;
    }

    public PlanVersionStatus getStatus() {
        return status;
    }

    public PlanPriceStatus getPriceStatus() {
        return priceStatus;
    }

    public LocalDateTime getPublishedAt() {
        return publishedAt;
    }

    public String getPublishedBy() {
        return publishedBy;
    }

    public LocalDateTime getSupersededAt() {
        return supersededAt;
    }
}
