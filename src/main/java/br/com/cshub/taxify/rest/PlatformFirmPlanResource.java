package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.platformplan.FirmPlanDTO;
import br.com.cshub.taxify.dto.platformplan.PlanAssignmentChangeDTO;
import br.com.cshub.taxify.dto.platformplan.PlanAssignmentDTO;
import br.com.cshub.taxify.dto.platformplan.PlanAssignmentEndDTO;
import br.com.cshub.taxify.dto.platformplan.PlanAssignmentQuoteDTO;
import br.com.cshub.taxify.dto.platformplan.PlanAssignmentRequestDTO;
import br.com.cshub.taxify.security.AllowedWhenBlocked;
import br.com.cshub.taxify.security.PlatformAdminOnly;
import br.com.cshub.taxify.service.platformplan.PlatformFirmPlanService;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * The firm's plan in the platform console (spec 2026-11-29-vinculo-escritorio-plano, VP-RN-16): only the platform admin
 * (403 for everyone else, a firm's ADMIN included - the route is not a tenant resource). Always allowed for the platform
 * admin (F1-RN-09: /platform/**).
 */
@PlatformAdminOnly
@AllowedWhenBlocked
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/platform/firms/{id}/plan")
public class PlatformFirmPlanResource {

    private final PlatformFirmPlanService service;

    public PlatformFirmPlanResource(PlatformFirmPlanService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<FirmPlanDTO> current(@PathVariable UUID id) {
        return ResponseEntity.ok(service.view(id));
    }

    @GetMapping("/history")
    public ResponseEntity<Page<PlanAssignmentDTO>> history(@PathVariable UUID id,
                                                           @RequestParam(defaultValue = "0") int page,
                                                           @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(service.history(id, page, size));
    }

    /** Calculates without writing anything. */
    @PostMapping("/quote")
    public ResponseEntity<PlanAssignmentQuoteDTO> quote(@PathVariable UUID id,
                                                        @RequestBody(required = false) PlanAssignmentRequestDTO request) {
        return ResponseEntity.ok(service.quote(id, request));
    }

    @PutMapping
    public ResponseEntity<PlanAssignmentChangeDTO> assign(@PathVariable UUID id,
                                                          @RequestBody(required = false) PlanAssignmentRequestDTO request) {
        return ResponseEntity.ok(service.assign(id, request));
    }

    @PostMapping("/end")
    public ResponseEntity<PlanAssignmentEndDTO.Response> end(@PathVariable UUID id,
                                                             @RequestBody(required = false) PlanAssignmentEndDTO.Request request) {
        return ResponseEntity.ok(service.end(id, request));
    }
}
