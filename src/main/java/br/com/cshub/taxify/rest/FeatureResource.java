package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.feature.FeatureMapDTO;
import br.com.cshub.taxify.service.feature.FeatureMapService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The features of the session (spec 2026-11-29-rollout-funcionalidades-mvp, ROM-RN-12): any logged-in user, a blocked
 * firm and one in trial included. Only {@code key → boolean}; {@code Cache-Control: no-store}.
 */
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/features")
public class FeatureResource {

    private final FeatureMapService service;

    public FeatureResource(FeatureMapService service) {
        this.service = service;
    }

    /** 400 {@code error.feature.application.invalid} for an unknown application. */
    @GetMapping("/me")
    public ResponseEntity<FeatureMapDTO> me(@RequestParam(required = false) String application) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.mine(application));
    }
}
