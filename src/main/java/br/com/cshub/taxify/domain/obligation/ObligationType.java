package br.com.cshub.taxify.domain.obligation;

import br.com.cshub.taxify.domain.AbstractAuditingEntity;
import br.com.cshub.taxify.enumerated.DueRule;
import br.com.cshub.taxify.enumerated.NonBusinessDayRule;
import br.com.cshub.taxify.enumerated.ObligationKind;
import br.com.cshub.taxify.enumerated.ObligationMode;
import br.com.cshub.taxify.enumerated.ObligationTypeStatus;
import br.com.cshub.taxify.enumerated.Periodicity;
import br.com.cshub.taxify.enumerated.TaxRegime;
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
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * An obligation of the global catalog, in one version (FM-RN-01): what it is, who it applies to, how its deadline is
 * found and where that comes from ({@code sourceReference}, mandatory). Changing a {@code CONFIRMED} entry creates a new
 * version in {@code DRAFT}; the older one keeps valid until the new one is confirmed and then ends the month before.
 * Only a {@code CONFIRMED} entry reaches the firms.
 */
@Entity
@Table(name = "obligation_types",
        uniqueConstraints = @UniqueConstraint(name = "uk_obligation_types_code_version", columnNames = {"code", "version"}))
public class ObligationType extends AbstractAuditingEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "id", length = 36, updatable = false, nullable = false)
    private UUID id;

    @Column(name = "code", length = 40, nullable = false, updatable = false)
    private String code;

    /** The catalog version of the code (1, 2, ...), not a lock. */
    @Column(name = "version", nullable = false, updatable = false)
    private int version;

    @Column(name = "name", length = 120, nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "kind", length = 15, nullable = false)
    private ObligationKind kind;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "periodicity", length = 15, nullable = false)
    private Periodicity periodicity;

    @Column(name = "annual_month")
    private Integer annualMonth;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "due_rule", length = 25, nullable = false)
    private DueRule dueRule;

    @Column(name = "due_day")
    private Integer dueDay;

    @Column(name = "due_month_offset", nullable = false)
    private int dueMonthOffset = 1;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "non_business_day_rule", length = 15, nullable = false)
    private NonBusinessDayRule nonBusinessDayRule = NonBusinessDayRule.NONE;

    /** {@code TaxRegime} names separated by commas; empty = no filter. */
    @Column(name = "regimes", length = 200)
    private String regimes;

    @Column(name = "uf", length = 2)
    private String uf;

    @Column(name = "city_code", length = 7)
    private String cityCode;

    @Column(name = "requires_state_registration_uf", length = 2)
    private String requiresStateRegistrationUf;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "default_mode", length = 10, nullable = false)
    private ObligationMode defaultMode = ObligationMode.AUTO;

    @Column(name = "revenue_code", length = 20)
    private String revenueCode;

    @Column(name = "source_reference", length = 500, nullable = false)
    private String sourceReference;

    @Column(name = "source_url", length = 500)
    private String sourceUrl;

    /** First competence (day 1 of the month) the entry is valid for. */
    @Column(name = "valid_from", nullable = false)
    private LocalDate validFrom;

    /** Last competence (day 1 of the month) the entry is valid for; null = open. */
    @Column(name = "valid_to")
    private LocalDate validTo;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", length = 15, nullable = false)
    private ObligationTypeStatus status = ObligationTypeStatus.DRAFT;

    @Column(name = "confirmed_by", length = 50)
    private String confirmedBy;

    @Column(name = "confirmed_at")
    private LocalDateTime confirmedAt;

    protected ObligationType() {
    }

    public ObligationType(String code, int version) {
        this.code = code;
        this.version = version;
    }

    // ------------------------------------------------------------------ behaviour

    public DueTerms terms() {
        return new DueTerms(periodicity, annualMonth, dueRule, dueDay, dueMonthOffset, nonBusinessDayRule);
    }

    public ObligationApplicability.Filters filters() {
        return new ObligationApplicability.Filters(regimeSet(), uf, cityCode, requiresStateRegistrationUf, defaultMode);
    }

    public Set<TaxRegime> regimeSet() {
        if (regimes == null || regimes.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(regimes.split(",")).map(String::strip).filter(text -> !text.isEmpty()).map(TaxRegime::valueOf)
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(TaxRegime.class)));
    }

    public void setRegimeSet(Set<TaxRegime> set) {
        this.regimes = set == null || set.isEmpty() ? null
                : set.stream().map(Enum::name).sorted().collect(Collectors.joining(","));
    }

    /** Whether the entry is confirmed and its validity covers the competence (the whole month counts). */
    public boolean isInForceIn(YearMonth competence) {
        return status == ObligationTypeStatus.CONFIRMED && !competence.isBefore(YearMonth.from(validFrom))
                && (validTo == null || !competence.isAfter(YearMonth.from(validTo)));
    }

    public boolean isConfirmed() {
        return status == ObligationTypeStatus.CONFIRMED;
    }

    /** DRAFT to CONFIRMED (FM-RN-01). */
    public void confirm(String by, LocalDateTime at) {
        this.status = ObligationTypeStatus.CONFIRMED;
        this.confirmedBy = by;
        this.confirmedAt = at;
    }

    public void retire() {
        this.status = ObligationTypeStatus.RETIRED;
    }

    /** Ends the validity at the competence (the month before the next version starts). */
    public void endAt(YearMonth lastCompetence) {
        this.validTo = lastCompetence.atDay(1);
    }

    // ------------------------------------------------------------------ accessors

    public UUID getId() {
        return id;
    }

    public String getCode() {
        return code;
    }

    public int getVersion() {
        return version;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public ObligationKind getKind() {
        return kind;
    }

    public void setKind(ObligationKind kind) {
        this.kind = kind;
    }

    public Periodicity getPeriodicity() {
        return periodicity;
    }

    public void setPeriodicity(Periodicity periodicity) {
        this.periodicity = periodicity;
    }

    public Integer getAnnualMonth() {
        return annualMonth;
    }

    public void setAnnualMonth(Integer annualMonth) {
        this.annualMonth = annualMonth;
    }

    public DueRule getDueRule() {
        return dueRule;
    }

    public void setDueRule(DueRule dueRule) {
        this.dueRule = dueRule;
    }

    public Integer getDueDay() {
        return dueDay;
    }

    public void setDueDay(Integer dueDay) {
        this.dueDay = dueDay;
    }

    public int getDueMonthOffset() {
        return dueMonthOffset;
    }

    public void setDueMonthOffset(int dueMonthOffset) {
        this.dueMonthOffset = dueMonthOffset;
    }

    public NonBusinessDayRule getNonBusinessDayRule() {
        return nonBusinessDayRule;
    }

    public void setNonBusinessDayRule(NonBusinessDayRule nonBusinessDayRule) {
        this.nonBusinessDayRule = nonBusinessDayRule;
    }

    public String getUf() {
        return uf;
    }

    public void setUf(String uf) {
        this.uf = uf;
    }

    public String getCityCode() {
        return cityCode;
    }

    public void setCityCode(String cityCode) {
        this.cityCode = cityCode;
    }

    public String getRequiresStateRegistrationUf() {
        return requiresStateRegistrationUf;
    }

    public void setRequiresStateRegistrationUf(String requiresStateRegistrationUf) {
        this.requiresStateRegistrationUf = requiresStateRegistrationUf;
    }

    public ObligationMode getDefaultMode() {
        return defaultMode;
    }

    public void setDefaultMode(ObligationMode defaultMode) {
        this.defaultMode = defaultMode;
    }

    public String getRevenueCode() {
        return revenueCode;
    }

    public void setRevenueCode(String revenueCode) {
        this.revenueCode = revenueCode;
    }

    public String getSourceReference() {
        return sourceReference;
    }

    public void setSourceReference(String sourceReference) {
        this.sourceReference = sourceReference;
    }

    public String getSourceUrl() {
        return sourceUrl;
    }

    public void setSourceUrl(String sourceUrl) {
        this.sourceUrl = sourceUrl;
    }

    public LocalDate getValidFrom() {
        return validFrom;
    }

    public void setValidFrom(LocalDate validFrom) {
        this.validFrom = validFrom;
    }

    public LocalDate getValidTo() {
        return validTo;
    }

    public void setValidTo(LocalDate validTo) {
        this.validTo = validTo;
    }

    public ObligationTypeStatus getStatus() {
        return status;
    }

    public String getConfirmedBy() {
        return confirmedBy;
    }

    public LocalDateTime getConfirmedAt() {
        return confirmedAt;
    }
}
