package br.com.cshub.taxify.service.firmaccess;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.config.SaasProperties;
import br.com.cshub.taxify.domain.firmaccess.TermsAcceptance;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.signup.TermsAcceptanceDTO;
import br.com.cshub.taxify.enumerated.UserProfileEnum;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ForbiddenException;
import br.com.cshub.taxify.repository.TermsAcceptanceRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * NSU-RN-38 (P-NSU-14 c): with {@code TAXIFY_TERMS_REACCEPT_ENABLED=true} and a real version in
 * {@code TAXIFY_TERMS_VERSION} (F1-RN-11: not blank, not RASCUNHO*), a firm without an acceptance of that version in
 * {@code terms_acceptances} is held until its ADMIN accepts. The acceptance is the firm's (any ADMIN of it), a new row
 * every time (the old ones are never edited). A firm that accepted is remembered per version in this instance - an
 * acceptance is never undone, so the memory cannot go stale; a pending firm is checked again on each request.
 */
@Service
public class TermsAcceptanceService {

    private static final Logger log = LoggerFactory.getLogger(TermsAcceptanceService.class);

    private final TermsAcceptanceRepository repository;
    private final SaasProperties properties;
    private final CurrentUserService currentUserService;
    private final MessageService messageService;
    private final Clock clock;
    private final Set<String> accepted = ConcurrentHashMap.newKeySet();

    public TermsAcceptanceService(TermsAcceptanceRepository repository, SaasProperties properties,
                                  CurrentUserService currentUserService, MessageService messageService, Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.currentUserService = currentUserService;
        this.messageService = messageService;
        this.clock = clock;
    }

    /** The version a firm has to have accepted now; empty = no new acceptance is required. */
    public Optional<String> requiredVersion() {
        if (!properties.isTermsReacceptEnabled()) {
            return Optional.empty();
        }
        String version = properties.getTermsVersion();
        return SignupRules.signupAvailable(true, version) ? Optional.of(version) : Optional.empty();
    }

    /** Whether the firm still has to accept the current version. */
    @Transactional(readOnly = true)
    public boolean pending(UUID firmId) {
        Optional<String> version = requiredVersion();
        if (version.isEmpty() || firmId == null) {
            return false;
        }
        String key = firmId + "|" + version.get();
        if (accepted.contains(key)) {
            return false;
        }
        boolean done = repository.existsByAccountingFirmIdAndTermsVersionAndDeletedIsFalse(firmId, version.get());
        if (done) {
            accepted.add(key);
        }
        return !done;
    }

    /** {@code GET /terms-acceptance}: the situation of the current user's firm, with the links of the documents. */
    @Transactional(readOnly = true)
    public TermsAcceptanceDTO current() {
        User user = requireUser();
        UUID firmId = user.getAccountingFirm() == null ? null : user.getAccountingFirm().getId();
        Optional<TermsAcceptance> last = firmId == null ? Optional.empty()
                : repository.findFirstByAccountingFirmIdAndDeletedIsFalseOrderByAcceptedAtDesc(firmId);
        return new TermsAcceptanceDTO(pending(firmId), requiredVersion().orElse(blankToNull(properties.getTermsVersion())),
                last.map(TermsAcceptance::getTermsVersion).orElse(null), last.map(TermsAcceptance::getAcceptedAt).orElse(null),
                user.getProfile() == UserProfileEnum.ADMIN, blankToNull(properties.getTermsUrl()),
                blankToNull(properties.getPrivacyUrl()), blankToNull(properties.getDpaUrl()));
    }

    /**
     * {@code POST /terms-acceptance}: the ADMIN accepts the current version for the firm. Another version (the page was
     * open before the change) is 409; accepting again what is already accepted changes nothing.
     */
    @Transactional
    public TermsAcceptanceDTO accept(String termsVersion, String ip) {
        User user = requireUser();
        if (user.getProfile() != UserProfileEnum.ADMIN || user.getAccountingFirm() == null) {
            throw new ForbiddenException("error.terms.acceptance.admin.only", messageService.getMessage("error.terms.acceptance.admin.only"));
        }
        String version = requiredVersion().orElse(blankToNull(properties.getTermsVersion()));
        if (version == null || termsVersion == null || !version.equals(termsVersion.strip())) {
            throw new ConflictException("error.terms.acceptance.version.mismatch",
                    messageService.getMessage("error.terms.acceptance.version.mismatch"), Map.of("termsVersion", String.valueOf(version)));
        }
        UUID firmId = user.getAccountingFirm().getId();
        if (!repository.existsByAccountingFirmIdAndTermsVersionAndDeletedIsFalse(firmId, version)) {
            TermsAcceptance acceptance = new TermsAcceptance(user.getId(), firmId, version, LocalDateTime.now(clock),
                    ip == null || ip.isBlank() ? "unknown" : (ip.length() > 45 ? ip.substring(0, 45) : ip));
            acceptance.setDeleted(false);
            repository.save(acceptance);
            log.info("terms.accepted firm={} user={}", firmId, user.getId());
        }
        accepted.add(firmId + "|" + version);
        return current();
    }

    private User requireUser() {
        return currentUserService.getCurrentUser()
                .orElseThrow(() -> new ForbiddenException("error.access.denied", messageService.getMessage("error.access.denied")));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
