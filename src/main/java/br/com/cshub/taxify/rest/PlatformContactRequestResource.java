package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.taxifybilling.PlatformContactRequestDTO;
import br.com.cshub.taxify.enumerated.ContactRequestStatus;
import br.com.cshub.taxify.security.AllowedWhenBlocked;
import br.com.cshub.taxify.security.PlatformAdminOnly;
import br.com.cshub.taxify.service.taxifybilling.PlatformContactRequestService;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** The contracting requests in the platform console (spec 2026-11-29, CC-RN-04, CC-RN-22): the platform admin only. */
@PlatformAdminOnly
@AllowedWhenBlocked
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/platform/billing/contact-requests")
public class PlatformContactRequestResource {

    private final PlatformContactRequestService service;

    public PlatformContactRequestResource(PlatformContactRequestService service) {
        this.service = service;
    }

    /** Newest first; {@code size} 20 by default, 100 at most. */
    @GetMapping
    public ResponseEntity<Page<PlatformContactRequestDTO>> list(@RequestParam(required = false) ContactRequestStatus status,
                                                                @RequestParam(defaultValue = "0") int page,
                                                                @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(service.list(status, page, size));
    }

    /** 404 {@code error.platform.contact.request.not.found}; 400 {@code error.platform.contact.request.note.invalid}. */
    @PostMapping("/{id}/handle")
    public ResponseEntity<PlatformContactRequestDTO> handle(@PathVariable UUID id,
                                                            @RequestBody(required = false) PlatformContactRequestDTO.Handle body) {
        return ResponseEntity.ok(service.handle(id, body == null ? null : body.note()));
    }
}
