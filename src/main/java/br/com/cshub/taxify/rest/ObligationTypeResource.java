package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.obligation.ObligationTypeDTO;
import br.com.cshub.taxify.service.obligation.ObligationTypeService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** The catalog the firms see (FM-RN-16): the confirmed obligations in force. Any logged-in user; 404 while the feature is off. */
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/obligation-types")
public class ObligationTypeResource {

    private final ObligationTypeService service;

    public ObligationTypeResource(ObligationTypeService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<List<ObligationTypeDTO>> list() {
        return ResponseEntity.ok(service.catalogForFirms());
    }
}
