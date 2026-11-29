package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.taxifybilling.ContactRequestDTO;
import br.com.cshub.taxify.dto.taxifybilling.PlanShowcaseDTO;
import br.com.cshub.taxify.dto.taxifybilling.TaxifyBillingDTO;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import br.com.cshub.taxify.security.AllowedWhenBlocked;
import br.com.cshub.taxify.service.taxifybilling.TaxifyBillingService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Contracting the Taxify, the firm's side (spec 2026-11-29, delivery 1): the showcase of plans. Always the logged-in
 * user's own firm, and always allowed for a read-only firm (F1-RN-09: {@code /billing-taxify/**}).
 */
@AllowedWhenBlocked
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/billing-taxify")
public class TaxifyBillingResource {

    private final TaxifyBillingService service;

    public TaxifyBillingResource(TaxifyBillingService service) {
        this.service = service;
    }

    /** The firm's situation, the methods foreseen, the open request and the billing data masked. */
    @GetMapping
    public ResponseEntity<TaxifyBillingDTO> status() {
        return ResponseEntity.ok(service.status());
    }

    /**
     * The final button with the checkout off (CC-RN-04): 403 {@code error.billing.admin.only}, 409
     * {@code error.billing.firm.suspended} / {@code error.billing.firm.exempt}, 404 {@code error.billing.plan.not.found},
     * 400 {@code error.billing.plan.unavailable}.
     */
    @PostMapping("/contact-request")
    public ResponseEntity<ContactRequestDTO.Response> contactRequest(@RequestBody(required = false) ContactRequestDTO.Request body) {
        return ResponseEntity.ok(service.contactRequest(body));
    }

    /** @param companies simulate another count of companies (1 to 100000); default = the companies in use */
    @GetMapping("/plans")
    public ResponseEntity<PlanShowcaseDTO> plans(@RequestParam(required = false) Integer companies) {
        return ResponseEntity.ok(service.plans(companies));
    }
}
