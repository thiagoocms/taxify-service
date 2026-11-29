package br.com.cshub.taxify.service;

import br.com.cshub.taxify.common.CurrentFirmService;
import br.com.cshub.taxify.common.DuplicateKeys;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.billing.FirmIntegration;
import br.com.cshub.taxify.dto.integration.FirmIntegrationStatusDTO;
import br.com.cshub.taxify.enumerated.ApiKeyValidation;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.UnprocessableEntityException;
import br.com.cshub.taxify.repository.FirmIntegrationRepository;
import br.com.cshub.taxify.service.integration.IntegrationKeyVault;
import br.com.cshub.taxify.service.integration.SiegKeyValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Single place every integration (SIEG, Acessórias, Conta Azul) reads and writes its
 * per-firm credentials and sync bookkeeping. Credentials never go back to the front-end
 * whole - only a masked hint (see {@link #toStatus}). The API key is stored through the
 * {@link IntegrationKeyVault} (encrypted when switched on, N2-RN-13) and read back in text
 * only here.
 */
@Service
public class FirmIntegrationService {

    /** Integrations configured by pasting an API key; the rest (Conta Azul) connect via OAuth. */
    public static final Set<IntegrationType> API_KEY_TYPES = EnumSet.of(IntegrationType.SIEG, IntegrationType.ACESSORIAS);

    private static final Logger log = LoggerFactory.getLogger(FirmIntegrationService.class);
    private static final String MASK = "••••";
    private static final int MASK_MIN_LENGTH = 8;
    private static final int MASK_VISIBLE_CHARS = 4;
    static final String KEY_IN_USE = "error.integration.api.key.in.use";
    static final String KEY_INVALID = "error.integration.sieg.key.invalid";

    private final FirmIntegrationRepository repository;
    private final CurrentFirmService currentFirmService;
    private final MessageService messageService;
    private final IntegrationKeyVault vault;
    private final SiegKeyValidator validator;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public FirmIntegrationService(FirmIntegrationRepository repository, CurrentFirmService currentFirmService,
                                  MessageService messageService, IntegrationKeyVault vault, SiegKeyValidator validator,
                                  PlatformTransactionManager transactionManager, Clock clock) {
        this.validator = validator;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.repository = repository;
        this.currentFirmService = currentFirmService;
        this.messageService = messageService;
        this.vault = vault;
    }

    // ------------------------------------------------------------ by firm id (services, schedulers)

    @Transactional(readOnly = true)
    public Optional<FirmIntegration> find(UUID accountingFirmId, IntegrationType type) {
        return repository.findFirstByAccountingFirm_IdAndTypeAndDeletedIsFalse(accountingFirmId, type);
    }

    /**
     * API key of a key-based integration, in text, or null when the firm hasn't configured it - or when the stored one
     * can't be decrypted (CERT_ENCRYPTION_KEY missing or changed: the firm pastes it again, like the certificates).
     */
    @Transactional(readOnly = true)
    public String getApiKey(UUID accountingFirmId, IntegrationType type) {
        return find(accountingFirmId, type).map(this::plainKey).filter(StringUtils::hasText).orElse(null);
    }

    /** The key of an integration already read, in text (null = none or unreadable). */
    public String plainKey(FirmIntegration integration) {
        try {
            return vault.open(integration.getApiKey());
        } catch (IntegrationKeyVault.UnreadableKeyException e) {
            log.warn("integration.key.unreadable firmId={} type={}", firmIdOf(integration), integration.getType());
            return null;
        }
    }

    /** N2-RN-15: the fingerprint of a key in text (null without CERT_ENCRYPTION_KEY). */
    public String fingerprint(String plainKey) {
        return vault.fingerprint(plainKey);
    }

    @Transactional(readOnly = true)
    public LocalDateTime getLastSyncAt(UUID accountingFirmId, IntegrationType type) {
        return find(accountingFirmId, type).map(FirmIntegration::getLastSyncAt).orElse(null);
    }

    /**
     * Separate transaction: a sync's bookkeeping must stick even when the caller's own work
     * runs (and may roll back) in another one.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markSynced(UUID accountingFirmId, IntegrationType type, LocalDateTime startedAt) {
        FirmIntegration integration = getOrCreate(accountingFirmId, type);
        integration.setLastSyncAt(startedAt);
        repository.save(integration);
    }

    /** Active firms' integrations of one type that have credentials - for the schedulers. */
    @Transactional(readOnly = true)
    public List<FirmIntegration> findConfigured(IntegrationType type) {
        return repository.findByTypeAndDeletedIsFalseAndAccountingFirm_DeletedIsFalse(type).stream()
                .filter(FirmIntegration::isConfigured)
                .toList();
    }

    @Transactional
    public FirmIntegration getOrCreate(UUID accountingFirmId, IntegrationType type) {
        return find(accountingFirmId, type)
                .orElseGet(() -> repository.save(new FirmIntegration(currentFirmService.require(accountingFirmId), type)));
    }

    @Transactional
    public FirmIntegration save(FirmIntegration integration) {
        return repository.save(integration);
    }

    // ------------------------------------------------------------ current user's firm (REST)

    /** One status per integration type, configured or not, so the screen can list them all. */
    @Transactional(readOnly = true)
    public List<FirmIntegrationStatusDTO> listForCurrentFirm() {
        Map<IntegrationType, FirmIntegration> byType = repository.findByAccountingFirm_IdAndDeletedIsFalse(currentFirmService.requireId())
                .stream()
                .collect(Collectors.toMap(FirmIntegration::getType, Function.identity(), (first, duplicate) -> first));
        return Arrays.stream(IntegrationType.values())
                .map(type -> status(type, byType.get(type)))
                .toList();
    }

    /**
     * Sets (or, when blank, clears) the API key of a key-based integration of the current firm: stored through the
     * vault with its fingerprint; the same key in another firm is refused (409, N2-RN-16) - checked here and, in a
     * race between two instances, by the unique key on the fingerprint. With {@code TAXIFY_INTEGRATION_KEY_VALIDATION_ENABLED},
     * a new SIEG key is first asked to the SIEG, outside any transaction (N2-RN-16a): refused = 422 and nothing changes;
     * the SIEG unreachable = stored as {@code UNVERIFIED}. Not transactional itself: the call never holds a connection.
     */
    public FirmIntegrationStatusDTO saveApiKeyForCurrentFirm(IntegrationType type, String apiKey) {
        checkApiKeyType(type);
        UUID firmId = currentFirmService.requireId();
        String plain = StringUtils.hasText(apiKey) ? apiKey.strip() : null;
        SiegKeyValidator.Check check = null;
        if (plain != null && type == IntegrationType.SIEG && validator.enabled()) {
            if (repository.existsKeyInOtherFirm(type, firmId, vault.fingerprint(plain), plain)) {
                throw keyInUse(); // before asking the SIEG: a repeated key never reaches it
            }
            check = validator.check(firmId, plain);
            if (check.validation() == ApiKeyValidation.INVALID) {
                throw new UnprocessableEntityException(KEY_INVALID, messageService.getMessage(KEY_INVALID));
            }
        }
        SiegKeyValidator.Check result = check;
        return transactions.execute(tx -> {
            FirmIntegration integration = getOrCreate(firmId, type);
            boolean changed = !Objects.equals(plain, plainKey(integration));
            apply(integration, firmId, plain);
            if (result != null) {
                integration.setApiKeyValidation(result.validation());
                integration.setApiKeyValidatedAt(LocalDateTime.now(clock));
                integration.setProviderDocuments(result.providerDocuments());
            } else if (changed) {
                // another key, not validated now: the last validation was of the old one
                integration.setApiKeyValidation(null);
                integration.setApiKeyValidatedAt(null);
                integration.setProviderDocuments(null);
            }
            return status(type, store(integration));
        });
    }

    /**
     * N2-RN-18 (c): the provider refused the firm's key in a cycle - {@code INVALID}, only if it is still that key.
     * Its own transaction; never fails the caller (the cycle already recorded the failure).
     */
    public void markRefused(UUID firmId, IntegrationType type, String usedKey) {
        try {
            int marked = repository.markValidation(firmId, type, vault.fingerprint(usedKey), ApiKeyValidation.INVALID,
                    LocalDateTime.now(clock));
            if (marked > 0) {
                log.info("integration.key.validation firmId={} result={} source=cycle", firmId, ApiKeyValidation.INVALID);
            }
        } catch (RuntimeException e) {
            log.warn("integration.key.validation.mark.failed firmId={} error={}", firmId, e.getClass().getSimpleName());
        }
    }

    void checkApiKeyType(IntegrationType type) {
        if (!API_KEY_TYPES.contains(type)) {
            throw new BadRequestException("error.integration.api.key.not.supported", messageService.getMessage("error.integration.api.key.not.supported"));
        }
    }

    /** The key on the entity: sealed, with its fingerprint; null clears both (and the last validation). */
    void apply(FirmIntegration integration, UUID firmId, String plain) {
        if (plain == null) {
            integration.setApiKey(null);
            integration.setApiKeyFingerprint(null);
            integration.setApiKeyValidation(null);
            integration.setApiKeyValidatedAt(null);
            integration.setProviderDocuments(null);
            return;
        }
        String fingerprint = vault.fingerprint(plain);
        if (repository.existsKeyInOtherFirm(integration.getType(), firmId, fingerprint, plain)) {
            throw keyInUse();
        }
        integration.setApiKey(vault.seal(plain));
        integration.setApiKeyFingerprint(fingerprint);
    }

    /** Flushed here: the unique key on the fingerprint (another instance saving the same key) becomes the same 409. */
    FirmIntegration store(FirmIntegration integration) {
        try {
            return repository.saveAndFlush(integration);
        } catch (DataIntegrityViolationException e) {
            if (DuplicateKeys.isDuplicateKey(e)) {
                throw keyInUse();
            }
            throw e;
        }
    }

    private ConflictException keyInUse() {
        return new ConflictException(KEY_IN_USE, messageService.getMessage(KEY_IN_USE));
    }

    /** The screen's status of one integration: the mask from the key in text, never the key. */
    FirmIntegrationStatusDTO status(IntegrationType type, FirmIntegration integration) {
        if (integration == null) {
            return toStatus(type, null);
        }
        String hint = StringUtils.hasText(integration.getApiKey()) ? maskOf(integration) : null;
        return new FirmIntegrationStatusDTO(type, API_KEY_TYPES.contains(type), integration.isConfigured(), hint,
                integration.getConnectedAt(), integration.getLastSyncAt(),
                integration.getApiKeyValidation() == null ? null : integration.getApiKeyValidation().name(),
                integration.getApiKeyValidatedAt(), integration.getProviderDocuments());
    }

    /** An unreadable key still shows that one is set (the mask without the last characters). */
    private String maskOf(FirmIntegration integration) {
        String plain = plainKey(integration);
        return plain == null ? MASK : maskKey(plain);
    }

    static FirmIntegrationStatusDTO toStatus(IntegrationType type, FirmIntegration integration) {
        boolean apiKeyBased = API_KEY_TYPES.contains(type);
        if (integration == null) {
            return new FirmIntegrationStatusDTO(type, apiKeyBased, false, null, null, null);
        }
        return new FirmIntegrationStatusDTO(type, apiKeyBased, integration.isConfigured(),
                IntegrationKeyVault.isSealed(integration.getApiKey()) ? MASK : maskKey(integration.getApiKey()),
                integration.getConnectedAt(), integration.getLastSyncAt());
    }

    /** "••••1234" - enough to recognize which key is set without exposing it (short keys show nothing). */
    static String maskKey(String key) {
        if (!StringUtils.hasText(key)) {
            return null;
        }
        String trimmed = key.strip();
        return trimmed.length() > MASK_MIN_LENGTH ? MASK + trimmed.substring(trimmed.length() - MASK_VISIBLE_CHARS) : MASK;
    }

    private static UUID firmIdOf(FirmIntegration integration) {
        return integration.getAccountingFirm() == null ? null : integration.getAccountingFirm().getId();
    }
}
