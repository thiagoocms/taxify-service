package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.signup.TermsAcceptanceDTO;
import br.com.cshub.taxify.security.AdminOnly;
import br.com.cshub.taxify.security.AllowedWhenBlocked;
import br.com.cshub.taxify.security.ClientIpResolver;
import br.com.cshub.taxify.service.firmaccess.TermsAcceptanceService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The new acceptance of the terms by a firm already registered (NSU-RN-38, P-NSU-14 c). Any logged-in user sees the
 * situation; only the firm's ADMIN accepts. Allowed even for a read-only firm (accepting the terms writes no fiscal
 * data) and never held by the acceptance itself.
 */
@AllowedWhenBlocked
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/terms-acceptance")
public class TermsAcceptanceResource {

    private final TermsAcceptanceService service;
    private final ClientIpResolver ipResolver;

    public TermsAcceptanceResource(TermsAcceptanceService service, ClientIpResolver ipResolver) {
        this.service = service;
        this.ipResolver = ipResolver;
    }

    @GetMapping
    public ResponseEntity<TermsAcceptanceDTO> current() {
        return ResponseEntity.ok(service.current());
    }

    /** 403 {@code error.terms.acceptance.admin.only}; 409 {@code error.terms.acceptance.version.mismatch} ({@code termsVersion}). */
    @AdminOnly
    @PostMapping
    public ResponseEntity<TermsAcceptanceDTO> accept(@RequestBody(required = false) TermsAcceptanceDTO.Accept request,
                                                     HttpServletRequest http) {
        return ResponseEntity.ok(service.accept(request == null ? null : request.termsVersion(), ipResolver.resolve(http)));
    }
}
