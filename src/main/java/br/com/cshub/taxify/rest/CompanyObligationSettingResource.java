package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.obligation.ObligationSettingDTO;
import br.com.cshub.taxify.enumerated.Permission;
import br.com.cshub.taxify.security.AdminOnly;
import br.com.cshub.taxify.security.RequiresPermission;
import br.com.cshub.taxify.service.obligation.CompanyObligationSettingService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** The firm exceptions per company (FM-RN-03): read like the company registry, written by the firm ADMIN only. */
@RequiresPermission(Permission.COMPANIES_VIEW)
@AdminOnly(writeOnly = true)
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/companies/{companyId}/obligation-settings")
public class CompanyObligationSettingResource {

    private final CompanyObligationSettingService service;

    public CompanyObligationSettingResource(CompanyObligationSettingService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<List<ObligationSettingDTO>> list(@PathVariable UUID companyId) {
        return ResponseEntity.ok(service.list(companyId));
    }

    /** Creates or changes the setting that starts at {@code fromCompetence}; a {@code null} mode removes it. Answers the whole list. */
    @PutMapping
    public ResponseEntity<List<ObligationSettingDTO>> put(@PathVariable UUID companyId, @RequestBody ObligationSettingDTO body) {
        return ResponseEntity.ok(service.put(companyId, body));
    }
}
