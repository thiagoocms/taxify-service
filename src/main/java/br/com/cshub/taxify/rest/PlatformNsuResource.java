package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.capture.NsuDTOs;
import br.com.cshub.taxify.security.AllowedWhenBlocked;
import br.com.cshub.taxify.security.PlatformAdminOnly;
import br.com.cshub.taxify.service.capture.nsu.NsuPanelService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.UUID;

/**
 * The NSU in the platform console (spec section 6): the day's aggregate (counts only - no firm, no company) and the
 * choice of the capture mode of each firm (FD-RN-43). Only the platform admin.
 */
@PlatformAdminOnly
@AllowedWhenBlocked
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/platform")
public class PlatformNsuResource {

    private final NsuPanelService service;
    private final CurrentUserService currentUserService;

    public PlatformNsuResource(NsuPanelService service, CurrentUserService currentUserService) {
        this.service = service;
        this.currentUserService = currentUserService;
    }

    @GetMapping("/capture-panel/nsu")
    public ResponseEntity<NsuDTOs.PlatformSummary> summary(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return ResponseEntity.ok(service.platformSummary(date));
    }

    @GetMapping("/firms/{firmId}/capture-providers")
    public ResponseEntity<NsuDTOs.CaptureProvider> provider(@PathVariable UUID firmId) {
        return ResponseEntity.ok(service.providerOf(firmId));
    }

    /** {@code mode} PERIOD or NSU and {@code parallelUntil} (optional). No NFC-e lock (P-CX-02 closed). */
    @PutMapping("/firms/{firmId}/capture-providers")
    public ResponseEntity<NsuDTOs.CaptureProvider> configure(@PathVariable UUID firmId,
                                                             @RequestBody(required = false) NsuDTOs.CaptureProviderRequest request) {
        String actor = currentUserService.getCurrentUser().map(User::getLogin).orElse("system");
        return ResponseEntity.ok(service.configure(firmId, request, actor.length() > 50 ? actor.substring(0, 50) : actor));
    }
}
