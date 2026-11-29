package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.platformplan.PlanEventDTO;
import br.com.cshub.taxify.dto.platformplan.PlanFeatureDTO;
import br.com.cshub.taxify.dto.platformplan.PlanFirmsDTO;
import br.com.cshub.taxify.dto.platformplan.PlanPublishDTO;
import br.com.cshub.taxify.dto.platformplan.PlanVersionDTO;
import br.com.cshub.taxify.dto.platformplan.PlanVersionUpdateDTO;
import br.com.cshub.taxify.dto.platformplan.PlatformPlanDTO;
import br.com.cshub.taxify.dto.platformplan.PlatformPlanDetailDTO;
import br.com.cshub.taxify.dto.platformplan.PlatformPlanSummaryDTO;
import br.com.cshub.taxify.enumerated.PlanVisibility;
import br.com.cshub.taxify.security.AllowedWhenBlocked;
import br.com.cshub.taxify.security.PlatformAdminOnly;
import br.com.cshub.taxify.service.platformplan.PlatformPlanService;
import br.com.cshub.taxify.service.platformplan.PlatformPlanVersionService;
import br.com.cshub.taxify.service.taxifybilling.PlanShowcaseService;
import br.com.cshub.taxify.dto.taxifybilling.PlanShowcaseDTO;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * The Taxify plan catalog in the platform console (spec 2026-11-29, CC-RN-01, 01a, 01e): only the platform admin (403
 * for everyone else, a firm's ADMIN included). {@code /platform/**} is always allowed (F1-RN-09). Not on
 * {@code AbstractCrudResource}: the contract has no paged list nor PATCH, and creation answers the plan with its v1 -
 * the service and the validation are the CRUD base's.
 */
@PlatformAdminOnly
@AllowedWhenBlocked
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/platform/plans")
public class PlatformPlanResource {

    private final PlatformPlanService service;
    private final PlatformPlanVersionService versionService;
    private final PlanShowcaseService showcaseService;

    public PlatformPlanResource(PlatformPlanService service, PlatformPlanVersionService versionService,
                                PlanShowcaseService showcaseService) {
        this.service = service;
        this.versionService = versionService;
        this.showcaseService = showcaseService;
    }

    @GetMapping
    public ResponseEntity<List<PlatformPlanSummaryDTO>> list(@RequestParam(required = false) Boolean active,
                                                             @RequestParam(required = false) PlanVisibility visibility) {
        return ResponseEntity.ok(service.list(active, visibility));
    }

    /** CC-RN-01a: the closed list of limits and modules. */
    @GetMapping("/modules")
    public ResponseEntity<List<PlanFeatureDTO>> modules() {
        return ResponseEntity.ok(service.features());
    }

    /** CC-RN-03: the showcase as that firm sees it (any firm without {@code firmId}), optionally with the drafts. */
    @GetMapping("/preview")
    public ResponseEntity<PlanShowcaseDTO> preview(@RequestParam(required = false) UUID firmId,
                                                   @RequestParam(defaultValue = "false") boolean includeDrafts,
                                                   @RequestParam(required = false) Integer companies) {
        return ResponseEntity.ok(showcaseService.preview(firmId, includeDrafts, companies));
    }

    @GetMapping("/{id}")
    public ResponseEntity<PlatformPlanDetailDTO> detail(@PathVariable UUID id) {
        return ResponseEntity.ok(service.detail(id));
    }

    /** 409 {@code error.platform.plan.code.exists}; 400 {@code error.platform.plan.invalid} ({@code invalidField}). */
    @PostMapping
    public ResponseEntity<PlatformPlanDetailDTO> create(@RequestBody PlatformPlanDTO body) {
        return ResponseEntity.ok(service.createPlan(body));
    }

    @PutMapping("/{id}")
    public ResponseEntity<PlatformPlanDetailDTO> update(@PathVariable UUID id, @RequestBody PlatformPlanDTO body) {
        return ResponseEntity.ok(service.updatePlan(id, body));
    }

    /** 400 {@code error.platform.plan.firm.invalid} ({@code firmId}). */
    @PutMapping("/{id}/firms")
    public ResponseEntity<PlanFirmsDTO> replaceFirms(@PathVariable UUID id, @RequestBody PlanFirmsDTO body) {
        return ResponseEntity.ok(new PlanFirmsDTO(service.replaceFirms(id, body == null ? null : body.firmIds())));
    }

    /** 409 {@code error.platform.plan.in.use}. */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        service.deletePlan(id);
        return ResponseEntity.ok().build();
    }

    /** A new DRAFT, copy of the published version; 409 {@code error.platform.plan.draft.exists}. */
    @PostMapping("/{id}/versions")
    public ResponseEntity<PlanVersionDTO> createVersion(@PathVariable UUID id) {
        return ResponseEntity.ok(versionService.create(id));
    }

    /**
     * Only a DRAFT: 409 {@code error.platform.plan.version.immutable}; 400 {@code error.platform.plan.tiers.invalid},
     * {@code .price.invalid}, {@code .module.invalid}, {@code .limit.invalid}, {@code .discount.invalid},
     * {@code .version.invalid} (fields at fault at the top: {@code invalidField}, {@code tier}, {@code module}...).
     */
    @PutMapping("/{id}/versions/{versionId}")
    public ResponseEntity<PlanVersionDTO> updateVersion(@PathVariable UUID id, @PathVariable UUID versionId,
                                                        @RequestBody PlanVersionUpdateDTO body) {
        return ResponseEntity.ok(versionService.update(id, versionId, body));
    }

    /** The DRAFT becomes PUBLISHED and the previous one SUPERSEDED; 400 {@code error.platform.reason.required}. */
    @PostMapping("/{id}/versions/{versionId}/publish")
    public ResponseEntity<PlanVersionDTO> publishVersion(@PathVariable UUID id, @PathVariable UUID versionId,
                                                         @RequestBody(required = false) PlanPublishDTO body) {
        return ResponseEntity.ok(versionService.publish(id, versionId, body == null ? null : body.reason()));
    }

    @GetMapping("/{id}/history")
    public ResponseEntity<Page<PlanEventDTO>> history(@PathVariable UUID id, @RequestParam(defaultValue = "0") int page,
                                                      @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(service.history(id, page, size));
    }
}
