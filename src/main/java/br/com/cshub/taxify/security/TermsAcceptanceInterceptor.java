package br.com.cshub.taxify.security;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.enumerated.UserProfileEnum;
import br.com.cshub.taxify.exception.ForbiddenException;
import br.com.cshub.taxify.rest.TermsAcceptanceResource;
import br.com.cshub.taxify.service.firmaccess.TermsAcceptanceService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * NSU-RN-38: while the user's firm has not accepted the current version of the terms, every route answers 403
 * {@code error.terms.acceptance.required} with {@code termsVersion} and {@code canAccept} at the top of the body -
 * except the ones always allowed ({@link AllowedWhenBlocked}: login, access situation, signup, platform console) and
 * the acceptance itself. Off unless {@code TAXIFY_TERMS_REACCEPT_ENABLED=true}.
 */
@Component
public class TermsAcceptanceInterceptor implements HandlerInterceptor {

    public static final String CODE = "error.terms.acceptance.required";

    private final TermsAcceptanceService termsService;
    private final CurrentUserService currentUserService;
    private final MessageService messageService;

    public TermsAcceptanceInterceptor(TermsAcceptanceService termsService, CurrentUserService currentUserService,
                                      MessageService messageService) {
        this.termsService = termsService;
        this.currentUserService = currentUserService;
        this.messageService = messageService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method) || termsService.requiredVersion().isEmpty()) {
            return true;
        }
        if (method.getBeanType() == TermsAcceptanceResource.class
                || AnnotatedElementUtils.hasAnnotation(method.getMethod(), AllowedWhenBlocked.class)
                || AnnotatedElementUtils.hasAnnotation(method.getBeanType(), AllowedWhenBlocked.class)) {
            return true;
        }
        Optional<User> user = currentUserService.getCurrentUser();
        if (user.isEmpty() || user.get().getAccountingFirm() == null
                || !termsService.pending(user.get().getAccountingFirm().getId())) {
            return true;
        }
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("termsVersion", termsService.requiredVersion().orElse(null));
        extras.put("canAccept", user.get().getProfile() == UserProfileEnum.ADMIN);
        throw new ForbiddenException(CODE, messageService.getMessage(CODE), extras);
    }
}
