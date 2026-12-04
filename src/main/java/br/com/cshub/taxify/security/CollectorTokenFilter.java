package br.com.cshub.taxify.security;

import br.com.cshub.taxify.service.TokenService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.function.BiPredicate;

/**
 * The collector token (spec 2026-12-04, PES-RN-23), right after the session check: a JWT with the {@code col} claim only
 * reaches the extension's routes ({@code collectorRoutes}: plan, quota, missing keys, days, finish, import and session
 * stats) - anything else answers 403 {@code error.access.denied} - and only while its {@code jti} is active (not revoked,
 * within the validity), else 401 {@code error.auth.session.expired}. A user's token is not touched. Fails closed.
 * Not a bean: created in the SecurityConfig.
 */
public class CollectorTokenFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(CollectorTokenFilter.class);

    private final RequestMatcher collectorRoutes;
    private final BiPredicate<String, UUID> activeToken;
    private final SecurityErrorHandler errorHandler;

    public CollectorTokenFilter(RequestMatcher collectorRoutes, BiPredicate<String, UUID> activeToken,
                                SecurityErrorHandler errorHandler) {
        this.collectorRoutes = collectorRoutes;
        this.activeToken = activeToken;
        this.errorHandler = errorHandler;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwtAuthentication)
                || jwtAuthentication.getToken().getClaims().get(TokenService.COLLECTOR_CLAIM) == null) {
            chain.doFilter(request, response);
            return;
        }
        if (!collectorRoutes.matches(request)) {
            SecurityContextHolder.clearContext();
            errorHandler.handle(request, response, new AccessDeniedException("collector token outside its routes"));
            return;
        }
        if (!active(jwtAuthentication.getToken())) {
            SecurityContextHolder.clearContext();
            errorHandler.sessionExpired(request, response);
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean active(Jwt jwt) {
        try {
            Object userId = jwt.getClaims().get("userId");
            return userId != null && activeToken.test(jwt.getId(), UUID.fromString(String.valueOf(userId)));
        } catch (RuntimeException e) {
            log.warn("stateportal.collector.token.check.failed error={}", e.getClass().getSimpleName());
            return false;
        }
    }
}
