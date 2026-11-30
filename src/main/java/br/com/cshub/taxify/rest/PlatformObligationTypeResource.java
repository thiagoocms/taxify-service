package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.obligation.ObligationTypeDTO;
import br.com.cshub.taxify.security.AllowedWhenBlocked;
import br.com.cshub.taxify.security.PlatformAdminOnly;
import br.com.cshub.taxify.service.obligation.ObligationTypeService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * The obligation catalog in the platform console (FM-RN-01, FM-RN-16): every version and status, the creation as a draft, the edit
 * (a confirmed entry yields the next version) and the confirmation. Platform admin only; not behind the month closing flag, so the
 * catalog can be filled in and confirmed before the go-live.
 */
@PlatformAdminOnly
@AllowedWhenBlocked
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/platform/obligation-types")
public class PlatformObligationTypeResource {

    private final ObligationTypeService service;

    public PlatformObligationTypeResource(ObligationTypeService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<List<ObligationTypeDTO>> list() {
        return ResponseEntity.ok(service.listAll());
    }

    @GetMapping("/{id}")
    public ResponseEntity<ObligationTypeDTO> get(@PathVariable UUID id) {
        return ResponseEntity.ok(service.get(id));
    }

    @PostMapping
    public ResponseEntity<ObligationTypeDTO> create(@RequestBody ObligationTypeDTO body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(body));
    }

    /** A draft is changed in place; a confirmed entry answers the new draft version. */
    @PutMapping("/{id}")
    public ResponseEntity<ObligationTypeDTO> update(@PathVariable UUID id, @RequestBody ObligationTypeDTO body) {
        return ResponseEntity.ok(service.update(id, body));
    }

    /** DRAFT to CONFIRMED; records who and when. */
    @PostMapping("/{id}/confirm")
    public ResponseEntity<ObligationTypeDTO> confirm(@PathVariable UUID id) {
        return ResponseEntity.ok(service.confirm(id));
    }
}
