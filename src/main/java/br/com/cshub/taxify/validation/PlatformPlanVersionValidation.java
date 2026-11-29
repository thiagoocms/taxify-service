package br.com.cshub.taxify.validation;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.platformplan.PlanTermsPolicy;
import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms;
import br.com.cshub.taxify.domain.platformplan.PlatformPlanVersion;
import br.com.cshub.taxify.dto.platformplan.PlanLimitsDTO;
import br.com.cshub.taxify.dto.platformplan.PlanTierDTO;
import br.com.cshub.taxify.dto.platformplan.PlanVersionUpdateDTO;
import br.com.cshub.taxify.enumerated.PlanFeature;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.repository.PlatformPlanVersionRepository;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The versions of a Taxify plan (CC-RN-01, 01a, 01b, 01c): the body of a version turned into its terms (modules only
 * from the closed enum, CC-RN-01a), the terms checked by {@link PlanTermsPolicy}, the version found in its plan and the
 * DRAFT-only rule - each refusal with its code and the fields at fault at the top of the body.
 */
@Component
public class PlatformPlanVersionValidation {

    static final String NOT_FOUND = "error.platform.plan.version.not.found";
    static final String VERSION_INVALID = "error.platform.plan.version.invalid";
    static final String IMMUTABLE = "error.platform.plan.version.immutable";
    static final String DRAFT_EXISTS = "error.platform.plan.draft.exists";
    static final String PRICE_INVALID = "error.platform.plan.price.invalid";
    static final String TIERS_INVALID = "error.platform.plan.tiers.invalid";
    static final String MODULE_INVALID = "error.platform.plan.module.invalid";
    static final String LIMIT_INVALID = "error.platform.plan.limit.invalid";
    static final String DISCOUNT_INVALID = "error.platform.plan.discount.invalid";
    static final String REASON_REQUIRED = "error.platform.reason.required";

    private final PlatformPlanVersionRepository repository;
    private final MessageService messageService;

    public PlatformPlanVersionValidation(PlatformPlanVersionRepository repository, MessageService messageService) {
        this.repository = repository;
        this.messageService = messageService;
    }

    /** The body as terms, or 400 with the first violation (nothing is rounded: 123,456 is refused, CT-03). */
    public PlanVersionTerms checkTerms(PlanVersionUpdateDTO body) {
        if (body == null) {
            throw badRequest(VERSION_INVALID, extras("invalidField", "priceStatus"));
        }
        PlanLimitsDTO limits = body.limits() == null ? new PlanLimitsDTO(null, null) : body.limits();
        PlanVersionTerms terms = new PlanVersionTerms(body.priceStatus(), body.pricingModel(), body.monthlyAmount(),
                tiers(body.tiers()), Boolean.TRUE.equals(body.annualEnabled()), body.annualDiscountPercent(),
                limits.maxCompanies(), limits.maxUsers(), modules(body.modules()));
        PlanTermsPolicy.check(terms).ifPresent(violation -> {
            throw refusal(violation);
        });
        return terms;
    }

    /** Before publishing: the stored DRAFT still passes the rules (a draft written before a rule changed). */
    public void checkPublishable(PlatformPlanVersion version) {
        PlanTermsPolicy.check(version.terms()).ifPresent(violation -> {
            throw refusal(violation);
        });
    }

    /** The version of this plan; another plan's version is 404 as well. */
    public PlatformPlanVersion checkVersion(UUID planId, UUID versionId) {
        return repository.findById(versionId)
                .filter(version -> !version.isDeleted() && version.getPlanId().equals(planId))
                .orElseThrow(() -> new ResourceNotFoundException(NOT_FOUND, messageService.getMessage(NOT_FOUND)));
    }

    /** CC-RN-01: only a DRAFT changes or is published - 409 otherwise (also the loser of two publications at once). */
    public void checkDraft(PlatformPlanVersion version) {
        if (!version.isDraft()) {
            throw immutable();
        }
    }

    public String checkReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw badRequest(REASON_REQUIRED, Map.of());
        }
        return reason.strip();
    }

    public ConflictException immutable() {
        return new ConflictException(IMMUTABLE, messageService.getMessage(IMMUTABLE));
    }

    public ConflictException draftExists() {
        return new ConflictException(DRAFT_EXISTS, messageService.getMessage(DRAFT_EXISTS));
    }

    private List<PlanVersionTerms.Tier> tiers(List<PlanTierDTO> tiers) {
        if (tiers == null) {
            return List.of();
        }
        List<PlanVersionTerms.Tier> result = new ArrayList<>();
        for (int i = 0; i < tiers.size(); i++) {
            PlanTierDTO tier = tiers.get(i);
            if (tier == null || tier.fromCompanies() == null) {
                Map<String, Object> extras = extras("invalidField", "tiers");
                extras.put("tier", i + 1);
                throw badRequest(TIERS_INVALID, extras);
            }
            result.add(new PlanVersionTerms.Tier(tier.fromCompanies(), tier.toCompanies(), tier.monthlyAmount()));
        }
        return result;
    }

    /** CC-RN-01a: only codes of the closed enum, kind MODULE ({@code REPORTS}, a limit or a made-up code: 400). */
    private Set<PlanFeature> modules(List<String> codes) {
        Set<PlanFeature> modules = EnumSet.noneOf(PlanFeature.class);
        if (codes == null) {
            return modules;
        }
        for (String code : codes) {
            PlanFeature module = PlanFeature.module(code == null ? null : code.strip())
                    .orElseThrow(() -> badRequest(MODULE_INVALID, extras("module", code)));
            modules.add(module);
        }
        return modules;
    }

    private BadRequestException refusal(PlanTermsPolicy.Violation violation) {
        Map<String, Object> extras = extras("invalidField", violation.field());
        if (violation.tier() != null) {
            extras.put("tier", violation.tier());
            extras.put("fromCompanies", violation.fromCompanies());
            extras.put("toCompanies", violation.toCompanies());
        }
        String code = switch (violation.kind()) {
            case VERSION_INVALID -> VERSION_INVALID;
            case LIMIT_INVALID -> LIMIT_INVALID;
            case DISCOUNT_INVALID -> DISCOUNT_INVALID;
            case PRICE_INVALID -> PRICE_INVALID;
            case TIERS_INVALID -> TIERS_INVALID;
        };
        return badRequest(code, extras);
    }

    private static Map<String, Object> extras(String key, Object value) {
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put(key, value);
        return extras;
    }

    private BadRequestException badRequest(String code, Map<String, Object> extras) {
        return new BadRequestException(code, messageService.getMessage(code), extras);
    }
}
