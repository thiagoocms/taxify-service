package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.feature.FeatureChangeDTOs.FirmsChange;
import br.com.cshub.taxify.dto.feature.FeatureChangeDTOs.KillSwitchChange;
import br.com.cshub.taxify.dto.feature.FeatureChangeDTOs.StageChange;
import br.com.cshub.taxify.dto.feature.FeatureEventDTO;
import br.com.cshub.taxify.dto.feature.PlatformFeatureDetailDTO;
import br.com.cshub.taxify.dto.feature.PlatformFeaturePageDTO;
import br.com.cshub.taxify.security.AllowedWhenBlocked;
import br.com.cshub.taxify.security.PlatformAdminOnly;
import br.com.cshub.taxify.service.feature.PlatformFeatureService;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The feature console of the platform (spec 2026-11-29-rollout-funcionalidades-mvp, section 6.2): only the platform
 * admin (403 for everyone else, as on the other {@code /platform} routes); {@code /platform/**} is always allowed
 * (F1-RN-09). The owner's rules (403 {@code error.feature.flag.owner.required}) are the service's. With the module off,
 * the reads work and every change answers 409 {@code error.feature.module.disabled}.
 */
@PlatformAdminOnly
@AllowedWhenBlocked
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/platform/features")
public class PlatformFeatureResource {

    private final PlatformFeatureService service;

    public PlatformFeatureResource(PlatformFeatureService service) {
        this.service = service;
    }

    /** 400 {@code error.feature.flag.stage.invalid} for an unknown {@code stage}. */
    @GetMapping
    public ResponseEntity<PlatformFeaturePageDTO> list(@RequestParam(required = false) String application,
                                                       @RequestParam(required = false) String stage,
                                                       @RequestParam(required = false) String q,
                                                       @RequestParam(defaultValue = "0") int page,
                                                       @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(service.list(application, stage, q, page, size));
    }

    /** 404 {@code error.feature.flag.not.found}. */
    @GetMapping("/{key}")
    public ResponseEntity<PlatformFeatureDetailDTO> detail(@PathVariable String key) {
        return ResponseEntity.ok(service.detail(key));
    }

    @GetMapping("/{key}/events")
    public ResponseEntity<Page<FeatureEventDTO>> events(@PathVariable String key, @RequestParam(defaultValue = "0") int page,
                                                        @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(service.events(key, page, size));
    }

    /**
     * 400 {@code .stage.invalid}, {@code .reason.required} ({@code min}, {@code max}); 403 {@code .owner.required}
     * ({@code action} STAGE_GENERAL); 409 {@code .concurrent.update} ({@code currentVersion}), {@code module.disabled}.
     */
    @PutMapping("/{key}/stage")
    public ResponseEntity<PlatformFeatureDetailDTO> changeStage(@PathVariable String key,
                                                                @RequestBody(required = false) StageChange body) {
        return ResponseEntity.ok(service.changeStage(key, body));
    }

    /** As {@code /stage}; 403 with {@code action} KILL_SWITCH only to release a feature that requires the owner. */
    @PutMapping("/{key}/kill-switch")
    public ResponseEntity<PlatformFeatureDetailDTO> changeKillSwitch(@PathVariable String key,
                                                                     @RequestBody(required = false) KillSwitchChange body) {
        return ResponseEntity.ok(service.changeKillSwitch(key, body));
    }

    /** 400 {@code .firms.invalid} ({@code invalidFirmIds}), {@code .firms.limit} ({@code max}); 409 as above. */
    @PutMapping("/{key}/firms")
    public ResponseEntity<PlatformFeatureDetailDTO> replaceFirms(@PathVariable String key,
                                                                 @RequestBody(required = false) FirmsChange body) {
        return ResponseEntity.ok(service.replaceFirms(key, body));
    }
}
