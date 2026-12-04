package br.com.cshub.taxify.service;

import br.com.cshub.taxify.common.PlatformAdminService;
import br.com.cshub.taxify.domain.auth.Auth;
import br.com.cshub.taxify.exception.UnauthorizedException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

@Service
public class TokenService {

    /** Claim with the user's session version (SN-RN-11). A token without it (issued before the deploy) counts as 0. */
    public static final String SESSION_VERSION_CLAIM = "sv";

    private final JwtEncoder encoder;
    private final JwtDecoder decoder;
    private final PlatformAdminService platformAdminService;

    public TokenService(JwtEncoder encoder, JwtDecoder decoder, PlatformAdminService platformAdminService) {
        this.platformAdminService = platformAdminService;
        this.encoder = encoder;
        this.decoder = decoder;
    }

    /** Claim of the collector token (spec 2026-12-04, PES-RN-23): the UF; only the extension's routes accept it. */
    public static final String COLLECTOR_CLAIM = "col";

    public String generateToken(Auth auth) {
        LocalDateTime now = LocalDateTime.now();
        long expiry = 2L;
        return encoder.encode(JwtEncoderParameters.from(claims(auth, now.toInstant(ZoneOffset.of("-03:00")),
                now.plusHours(expiry).toInstant(ZoneOffset.of("-03:00"))).build())).getTokenValue();
    }

    /**
     * The collector's own token (PES-RN-23): the same identity claims as the user's (so permissions, firm and portfolio
     * are checked exactly as for the front), plus {@code col} and a {@code jti} kept in {@code state_portal_collector_tokens}
     * - the filter only lets it reach the extension's routes, while the jti is active (revocable before the expiry).
     */
    public String generateCollectorToken(Auth auth, String jti, String uf, Instant issuedAt, Instant expiresAt) {
        return encoder.encode(JwtEncoderParameters.from(claims(auth, issuedAt, expiresAt).id(jti)
                .claim(COLLECTOR_CLAIM, uf).build())).getTokenValue();
    }

    private JwtClaimsSet.Builder claims(Auth auth, Instant issuedAt, Instant expiresAt) {
        List<String> authorities = auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .toList();
        return JwtClaimsSet.builder()
                .issuer("taxify-service")
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .subject(auth.getUsername())
                .claim("authorities", authorities)
                .claim("userId", auth.getId())
                .claim("profile", auth.getProfile().name())
                // what the front-end uses to show only the modules the user can access
                .claim("accessProfiles", auth.getAccessProfiles().stream().map(Enum::name).sorted().toList())
                .claim("permissions", auth.getPermissions().stream().map(Enum::name).sorted().toList())
                .claim("tenantId", auth.getAccountingFirm().getId())
                // CS Hub: regras gerais e console da plataforma (ver PlatformAdminService) - o backend confere de novo a cada chamada
                .claim("platformAdmin", platformAdminService.isPlatformAdmin(auth))
                // session version (SN-RN-11): checked against users.session_version on every request (SessionVersionFilter)
                .claim(SESSION_VERSION_CLAIM, auth.getSessionVersion());
    }

    public void validateToken(String token) {
        Jwt jwt;
        try {
            jwt = decoder.decode(token);
        } catch (BadJwtException e) {
            throw new UnauthorizedException("invalid token");
        }
        if (Objects.requireNonNull(jwt.getExpiresAt()).isBefore(Instant.now())) {
            throw new UnauthorizedException("expired date");
        }
    }

}