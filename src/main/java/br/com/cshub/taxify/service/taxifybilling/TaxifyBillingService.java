package br.com.cshub.taxify.service.taxifybilling;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.taxifybilling.PlanShowcaseDTO;
import br.com.cshub.taxify.exception.ForbiddenException;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * The firm's side of contracting the Taxify (spec 2026-11-29, delivery 1): always the logged-in user's own firm - an id
 * of another firm never enters here.
 */
@Service
public class TaxifyBillingService {

    private static final String ACCESS_DENIED = "error.access.denied";

    private final CurrentUserService currentUserService;
    private final PlanShowcaseService showcaseService;
    private final MessageService messageService;

    public TaxifyBillingService(CurrentUserService currentUserService, PlanShowcaseService showcaseService,
                                MessageService messageService) {
        this.currentUserService = currentUserService;
        this.showcaseService = showcaseService;
        this.messageService = messageService;
    }

    /** {@code GET /billing-taxify/plans} (CC-RN-03): every profile sees the same showcase. */
    public PlanShowcaseDTO plans(Integer companies) {
        return showcaseService.forFirm(firmOf(currentUser()), companies);
    }

    User currentUser() {
        return currentUserService.getCurrentUser()
                .filter(user -> user.getAccountingFirm() != null)
                .orElseThrow(() -> new ForbiddenException(ACCESS_DENIED, messageService.getMessage(ACCESS_DENIED)));
    }

    static UUID firmOf(User user) {
        return user.getAccountingFirm().getId();
    }
}
