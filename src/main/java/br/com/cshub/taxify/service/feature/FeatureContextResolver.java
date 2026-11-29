package br.com.cshub.taxify.service.feature;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.PlatformAdminService;
import br.com.cshub.taxify.domain.feature.FeatureContext;
import br.com.cshub.taxify.domain.user.User;
import org.springframework.stereotype.Component;

/**
 * The context of the logged-in user (ROM-RN-06): the user, the user's own firm (never one from the request) and whether
 * they are a platform admin. The user is read once per request ({@link CurrentUserService}).
 */
@Component
public class FeatureContextResolver {

    private final CurrentUserService currentUserService;
    private final PlatformAdminService platformAdminService;

    public FeatureContextResolver(CurrentUserService currentUserService, PlatformAdminService platformAdminService) {
        this.currentUserService = currentUserService;
        this.platformAdminService = platformAdminService;
    }

    public FeatureContext current() {
        return currentUserService.getCurrentUser().map(this::of).orElseGet(FeatureContext::anonymous);
    }

    public FeatureContext of(User user) {
        return FeatureContext.user(user.getId(), user.getAccountingFirm() == null ? null : user.getAccountingFirm().getId(),
                platformAdminService.isPlatformAdmin(user));
    }
}
