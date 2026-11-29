package br.com.cshub.taxify.mapper;

import br.com.cshub.taxify.common.AbstractMapper;
import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.domain.platformplan.PlatformPlan;
import br.com.cshub.taxify.domain.platformplan.PlatformPlanEvent;
import br.com.cshub.taxify.domain.platformplan.PlatformPlanVersion;
import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms;
import br.com.cshub.taxify.dto.platformplan.PlanEventDTO;
import br.com.cshub.taxify.dto.platformplan.PlanLimitsDTO;
import br.com.cshub.taxify.dto.platformplan.PlanTierDTO;
import br.com.cshub.taxify.dto.platformplan.PlanVersionDTO;
import br.com.cshub.taxify.dto.platformplan.PlatformPlanDTO;
import br.com.cshub.taxify.dto.platformplan.PlatformPlanDetailDTO;
import br.com.cshub.taxify.dto.platformplan.PlatformPlanSummaryDTO;
import br.com.cshub.taxify.enumerated.PlanFeature;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The Taxify plan catalog between entities and the console's JSON (CC-RN-01). */
@Component
public class PlatformPlanMapper extends AbstractMapper<PlatformPlan, PlatformPlanDTO> {

    private final ObjectMapper objectMapper;

    public PlatformPlanMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /** The console's body: code, name and description stripped; a blank description is none. */
    @Override
    public PlatformPlan toEntity(PlatformPlanDTO source) {
        return new PlatformPlan(null, strip(source.code()), strip(source.name()), blankToNull(source.description()),
                source.displayOrder(), source.visibility(), source.active());
    }

    @Override
    public PlatformPlanDTO toModel(PlatformPlan source) {
        return new PlatformPlanDTO(source.getId(), source.getCode(), source.getName(), source.getDescription(),
                source.getDisplayOrder(), source.getVisibility(), source.isActive());
    }

    /** Everything editable, never the code (CC-RN-01: {@code code} is immutable). */
    @Override
    public void merge(PlatformPlan source, PlatformPlan target) {
        target.mergeEditable(source);
    }

    public PlatformPlanDetailDTO toDetail(PlatformPlan plan, List<UUID> firmIds, List<PlatformPlanVersion> versions) {
        return new PlatformPlanDetailDTO(plan.getId(), plan.getCode(), plan.getName(), plan.getDescription(),
                plan.getDisplayOrder(), plan.getVisibility(), plan.isActive(), List.copyOf(firmIds),
                versions.stream().map(this::toVersion).toList());
    }

    public PlatformPlanSummaryDTO toSummary(PlatformPlan plan, int privateFirms, PlatformPlanVersion published,
                                            PlatformPlanVersion draft, long subscriptions) {
        return new PlatformPlanSummaryDTO(plan.getId(), plan.getCode(), plan.getName(), plan.getVisibility(), plan.isActive(),
                privateFirms,
                published == null ? null : new PlatformPlanSummaryDTO.PublishedVersion(published.getId(),
                        published.getNumber(), published.getPriceStatus(), recife(published.getPublishedAt())),
                draft == null ? null : new PlatformPlanSummaryDTO.DraftVersion(draft.getId(), draft.getNumber()),
                subscriptions);
    }

    public PlanVersionDTO toVersion(PlatformPlanVersion version) {
        PlanVersionTerms terms = version.terms();
        return new PlanVersionDTO(version.getId(), version.getPlanId(), version.getNumber(), version.getStatus(),
                terms.priceStatus(), terms.pricingModel(), terms.monthlyAmount(), tiers(terms), terms.annualEnabled(),
                terms.annualDiscountPercent(), new PlanLimitsDTO(terms.maxCompanies(), terms.maxUsers()),
                terms.modules().stream().map(PlanFeature::name).sorted().toList(),
                recife(version.getPublishedAt()), version.getPublishedBy(), recife(version.getSupersededAt()));
    }

    public static List<PlanTierDTO> tiers(PlanVersionTerms terms) {
        return terms.tiers().stream()
                .map(tier -> new PlanTierDTO(tier.fromCompanies(), tier.toCompanies(), tier.monthlyAmount()))
                .toList();
    }

    public PlanEventDTO toEvent(PlatformPlanEvent event) {
        return new PlanEventDTO(event.getType(), event.getVersionNumber(), event.getActor(), event.getReason(),
                read(event.getBeforeJson()), read(event.getAfterJson()), recife(event.getCreatedDate()));
    }

    public String json(Map<String, Object> fields) {
        return fields == null ? null : objectMapper.writeValueAsString(fields);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> read(String json) {
        return json == null || json.isBlank() ? null : objectMapper.readValue(json, Map.class);
    }

    public static OffsetDateTime recife(LocalDateTime at) {
        return at == null ? null : at.atZone(ClockConfig.RECIFE).toOffsetDateTime();
    }

    private static String strip(String value) {
        return value == null ? null : value.strip();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
