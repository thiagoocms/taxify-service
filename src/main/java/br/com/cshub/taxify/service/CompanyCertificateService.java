package br.com.cshub.taxify.service;

import br.com.cshub.taxify.common.DocumentNumbers;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.SecretCipher;
import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.config.SefazCteProperties;
import br.com.cshub.taxify.domain.capture.CaptureStageStatus;
import br.com.cshub.taxify.domain.capture.cte.SefazCteDistControl;
import br.com.cshub.taxify.domain.certificate.CompanyCertificate;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.subscription.Subscription;
import br.com.cshub.taxify.domain.xml.SefazDistControl;
import br.com.cshub.taxify.dto.company.CompanyCertificateDTO;
import br.com.cshub.taxify.enumerated.CaptureFailureCode;
import br.com.cshub.taxify.enumerated.CaptureStage;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.integration.sefaz.A1Certificate;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.repository.CaptureStageStatusRepository;
import br.com.cshub.taxify.repository.CompanyCertificateRepository;
import br.com.cshub.taxify.repository.SefazCteDistControlRepository;
import br.com.cshub.taxify.repository.SefazDistControlRepository;
import br.com.cshub.taxify.repository.SubscriptionRepository;
import br.com.cshub.taxify.service.capture.CaptureFailureClassifier;
import br.com.cshub.taxify.service.capture.CaptureSituationRules;
import br.com.cshub.taxify.validation.CompanyValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Upload, lookup and opening of the companies' A1 certificates. The .pfx goes to the XML
 * storage (S3) and the password to the database. With {@code CERT_ENCRYPTION_KEY} set, both are
 * encrypted by {@link SecretCipher}; without it they are stored as they are (the bucket's own
 * server-side encryption only). Each record says how it was stored - the file by its suffix,
 * the password by its prefix - so certificates stored without the key keep opening after a key
 * is set, and new ones are encrypted from then on. Only certificates that open with the given
 * password, are still valid and belong to the company's CNPJ root are accepted.
 */
@Service
public class CompanyCertificateService {

    private static final Logger log = LoggerFactory.getLogger(CompanyCertificateService.class);
    static final String ENCRYPTED_FILE_SUFFIX = ".pfx.enc";
    static final String PLAIN_FILE_SUFFIX = ".pfx";
    static final String ENCRYPTED_PASSWORD_PREFIX = "enc:";
    static final String PLAIN_PASSWORD_PREFIX = "plain:";
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final CompanyCertificateRepository repository;
    private final SefazDistControlRepository controlRepository;
    private final CompanyValidation companyValidation;
    private final FiscalXmlFileStorage storage;
    private final SecretCipher cipher;
    private final MessageService messageService;
    private final SubscriptionRepository subscriptionRepository;

    public CompanyCertificateService(CompanyCertificateRepository repository, SefazDistControlRepository controlRepository,
                                     CompanyValidation companyValidation, FiscalXmlFileStorage storage,
                                     SecretCipher cipher, MessageService messageService,
                                     SubscriptionRepository subscriptionRepository) {
        this.repository = repository;
        this.controlRepository = controlRepository;
        this.companyValidation = companyValidation;
        this.storage = storage;
        this.cipher = cipher;
        this.messageService = messageService;
        this.subscriptionRepository = subscriptionRepository;
    }

    /** Whether today's plan of the company imports notes from SEFAZ (FISCAL_XML_IMPORT + SEFAZ_INTEGRATION). */
    @Transactional(readOnly = true)
    public boolean sefazInPlan(UUID companyId) {
        LocalDate today = LocalDate.now();
        return subscriptionRepository
                .findFirstByCompanyIdAndDeletedIsFalseAndStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDateDesc(
                        companyId, today, today)
                .map(Subscription::getPlan)
                .map(plan -> PlanServiceEnum.importsFrom(plan.getServices(), PlanServiceEnum.SEFAZ_INTEGRATION))
                .orElse(false);
    }

    @Transactional(readOnly = true)
    public CompanyCertificateDTO status(UUID companyId) {
        Company company = companyValidation.checkExist(companyId);
        return toDto(company, resolve(company).orElse(null), controlRepository.findByCompany_Id(companyId).orElse(null));
    }

    @Transactional
    public CompanyCertificateDTO upload(UUID companyId, byte[] pfx, String password) {
        Company company = companyValidation.checkExist(companyId);
        if (pfx == null || pfx.length == 0) {
            throw new BadRequestException("error.certificate.empty", messageService.getMessage("error.certificate.empty"));
        }
        A1Certificate certificate;
        try {
            certificate = A1Certificate.open(pfx, password);
        } catch (GeneralSecurityException e) {
            throw new BadRequestException("error.certificate.invalid", messageService.getMessage("error.certificate.invalid"));
        }
        if (certificate.validUntil().isBefore(LocalDateTime.now())) {
            throw new BadRequestException("error.certificate.expired", messageService.getMessage("error.certificate.expired"));
        }
        String companyCnpj = cnpjOf(company);
        if (certificate.cnpj() != null && companyCnpj != null && !certificate.cnpj().startsWith(companyCnpj.substring(0, 8))) {
            throw new BadRequestException("error.certificate.other.company", messageService.getMessage("error.certificate.other.company", certificate.cnpj()));
        }

        store(company, certificate, pfx, password, null);
        return status(companyId);
    }

    /**
     * The one way a certificate is written - the single upload and the bulk import (CI-RN-13): the file goes to the
     * storage (encrypted when {@code CERT_ENCRYPTION_KEY} is set), then the record. If the database fails, the new
     * file is deleted; the old one is only deleted <b>after the commit</b>, so a rollback never loses it. Joins the
     * caller's transaction. Does not validate the certificate (expiry, CNPJ): each caller has its own rules.
     */
    @Transactional
    public CompanyCertificate store(Company company, A1Certificate certificate, byte[] pfx, String password, UUID importBatchId) {
        boolean encrypt = cipher.isConfigured();
        if (!encrypt) {
            log.warn("Storing the A1 certificate of company {} WITHOUT encryption - CERT_ENCRYPTION_KEY is not set", company.getId());
        }
        String location;
        try {
            location = encrypt
                    ? storage.storeCertificate(company.getId(), cipher.encrypt(pfx), ENCRYPTED_FILE_SUFFIX)
                    : storage.storeCertificate(company.getId(), pfx, PLAIN_FILE_SUFFIX);
        } catch (IOException e) {
            throw new IllegalStateException("Could not store the certificate", e);
        }
        CompanyCertificate entity = repository.findByCompany_Id(company.getId()).orElseGet(CompanyCertificate::new);
        String previous = entity.getFilePath();
        entity.setCompany(company);
        entity.setDeleted(false);
        entity.setFilePath(location);
        entity.setPasswordEncrypted(sealPassword(password == null ? "" : password, encrypt));
        entity.setCnpj(certificate.cnpj());
        entity.setSubjectName(truncate(certificate.subjectName(), 300));
        entity.setValidFrom(certificate.validFrom());
        entity.setValidUntil(certificate.validUntil());
        entity.setFingerprintSha256(certificate.fingerprintSha256());
        entity.setImportBatchId(importBatchId);
        try {
            repository.save(entity);
        } catch (RuntimeException e) {
            deleteQuietly(location);
            throw e;
        }
        afterTransaction(location, previous);
        return entity;
    }

    /** The new file goes away if the transaction does not commit; the previous one only after it commits. */
    private void afterTransaction(String newLocation, String previousLocation) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            deleteQuietly(previousLocation);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                deleteQuietly(status == STATUS_COMMITTED ? previousLocation : newLocation);
            }
        });
    }

    @Transactional
    public CompanyCertificateDTO delete(UUID companyId) {
        companyValidation.checkExist(companyId);
        repository.findByCompany_Id(companyId).ifPresent(entity -> {
            repository.delete(entity);
            deleteQuietly(entity.getFilePath());
        });
        return status(companyId);
    }

    /**
     * The certificate that signs for this company: its own, else one of a company of the
     * same firm with the same CNPJ root (a branch using the head office one). Valid ones
     * first, then the one lasting longest.
     */
    @Transactional(readOnly = true)
    public Optional<CompanyCertificate> resolve(Company company) {
        Optional<CompanyCertificate> own = repository.findByCompany_Id(company.getId()).filter(c -> !c.isDeleted());
        if (own.isPresent() || company.getAccountingFirm() == null) {
            return own;
        }
        String cnpj = cnpjOf(company);
        if (cnpj == null) {
            return Optional.empty();
        }
        String root = cnpj.substring(0, 8);
        return repository.findAllOfFirm(company.getAccountingFirm().getId()).stream()
                .filter(c -> {
                    String other = cnpjOf(c.getCompany());
                    return other != null && other.startsWith(root);
                })
                .max(Comparator.comparing((CompanyCertificate c) -> c.getValidUntil().isAfter(LocalDateTime.now()))
                        .thenComparing(CompanyCertificate::getValidUntil));
    }

    /** Reads the .pfx and its password, decrypting whichever was stored encrypted. */
    public A1Certificate open(CompanyCertificate certificate) throws IOException, GeneralSecurityException {
        byte[] stored = storage.read(certificate.getFilePath());
        byte[] pfx = certificate.getFilePath().endsWith(ENCRYPTED_FILE_SUFFIX) ? cipher.decrypt(stored) : stored;
        return A1Certificate.open(pfx, openPassword(certificate.getPasswordEncrypted()));
    }

    private String sealPassword(String password, boolean encrypt) {
        return encrypt ? ENCRYPTED_PASSWORD_PREFIX + cipher.encryptText(password) : PLAIN_PASSWORD_PREFIX + password;
    }

    private String openPassword(String stored) {
        if (stored.startsWith(PLAIN_PASSWORD_PREFIX)) {
            return stored.substring(PLAIN_PASSWORD_PREFIX.length());
        }
        // "enc:" - or no prefix at all: the first certificates were always encrypted
        return cipher.decryptText(stored.startsWith(ENCRYPTED_PASSWORD_PREFIX)
                ? stored.substring(ENCRYPTED_PASSWORD_PREFIX.length()) : stored);
    }

    /** Only-digits CNPJ of the company, or null when its document isn't a CNPJ. */
    public static String cnpjOf(Company company) {
        if (company == null || company.getDocument() == null) {
            return null;
        }
        String digits = DocumentNumbers.onlyDigits(company.getDocument().getNumber());
        return digits != null && digits.length() == 14 ? digits : null;
    }

    /** The CT-e block (CTD-RN-18); absent in tests built without it. */
    private SefazCteDistControlRepository cteControlRepository;
    private CaptureStageStatusRepository stageRepository;
    private SefazCteProperties cteProperties;

    @Autowired(required = false)
    public void setCte(SefazCteDistControlRepository cteControlRepository, CaptureStageStatusRepository stageRepository,
                       SefazCteProperties cteProperties) {
        this.cteControlRepository = cteControlRepository;
        this.stageRepository = stageRepository;
        this.cteProperties = cteProperties;
    }

    /**
     * CTD-RN-18, section 7: the CT-e channel of the company from its control row and the stage {@code SEFAZ_CTE_DIST} -
     * codes and the i18n texts only, never a text of SEFAZ.
     */
    private CompanyCertificateDTO.CteStatus cteStatus(UUID companyId, CompanyCertificate certificate) {
        if (cteControlRepository == null || cteProperties == null) {
            return null;
        }
        boolean enabled = cteProperties.isEnabled();
        Optional<SefazCteDistControl> found = cteControlRepository.find(companyId);
        if (found.isEmpty() || found.get().lastRunAt() == null) {
            return new CompanyCertificateDTO.CteStatus(enabled, null, null, null, null,
                    found.map(control -> recife(control.nextQueryAt())).orElse(null), null, null, null, null, false);
        }
        SefazCteDistControl control = found.get();
        CaptureStageStatus stage = stageRepository == null ? null : stageRepository.findByCompanyIds(List.of(companyId)).stream()
                .filter(row -> row.getStage() == CaptureStage.SEFAZ_CTE_DIST).findFirst().orElse(null);
        CaptureFailureCode failure = stage != null && stage.isFailure() ? CaptureFailureCode.parse(stage.getFailureCode()) : null;
        String failureMessage = null;
        if (failure != null) {
            LocalDate until = certificate == null || certificate.getValidUntil() == null ? null : certificate.getValidUntil().toLocalDate();
            CaptureSituationRules.Reason reason = CaptureSituationRules.failureReason(new CaptureSituationRules.StageFacts(
                    CaptureStage.SEFAZ_CTE_DIST, true, stage.getLastOutcomeAt(), stage.getLastSuccessAt(), stage.getLastFailureAt(),
                    failure, CaptureFailureClassifier.providerStatus(stage.getProviderStatus()), null, null,
                    stage.getConsecutiveFailures()), until);
            failureMessage = message(reason);
        }
        CaptureFailureCode warning = stage != null && !stage.isFailure() ? CaptureFailureCode.parse(stage.getWarningCode()) : null;
        String warningMessage = control.lastNsuJumped() ? messageService.getMessage("capture.warning.nsu.jumped.cte")
                : warning == null ? null : messageService.getMessage(warning.messageKey());
        return new CompanyCertificateDTO.CteStatus(enabled, recife(control.lastRunAt()),
                control.lastStatus() == null ? null : control.lastStatus().name(), control.lastNewDocuments(), control.lastEvents(),
                recife(control.nextQueryAt()), failure == null ? null : failure.name(), failureMessage,
                warning == null ? null : warning.name(), warningMessage, control.lastNsuJumped());
    }

    private String message(CaptureSituationRules.Reason reason) {
        String[] args = new String[reason.args().length];
        for (int i = 0; i < args.length; i++) {
            Object arg = reason.args()[i];
            args[i] = arg instanceof LocalDate date ? date.format(DATE) : String.valueOf(arg);
        }
        return args.length == 0 ? messageService.getMessage(reason.key()) : messageService.getMessage(reason.key(), args);
    }

    private static OffsetDateTime recife(Instant instant) {
        return instant == null ? null : instant.atZone(ClockConfig.RECIFE).toOffsetDateTime();
    }

    private CompanyCertificateDTO toDto(Company company, CompanyCertificate certificate, SefazDistControl control) {
        CompanyCertificateDTO.SefazStatus sefaz = control == null ? null : new CompanyCertificateDTO.SefazStatus(
                control.getLastRunAt(), control.getLastStatus() == null ? null : control.getLastStatus().name(),
                control.getLastDetail(), control.getLastNewNotes(), control.getLastSummaries(), control.getNextQueryAt(),
                control.getUltNsu(), control.getMaxNsu());
        if (certificate == null) {
            return new CompanyCertificateDTO(false, false, null, null, null, null, null, null, false,
                    cipher.isConfigured(), sefazInPlan(company.getId()), sefaz, cteStatus(company.getId(), null));
        }
        Company owner = certificate.getCompany();
        return new CompanyCertificateDTO(true, !owner.getId().equals(company.getId()), owner.getId(), owner.getName(),
                certificate.getSubjectName(), certificate.getCnpj(), certificate.getValidFrom(), certificate.getValidUntil(),
                certificate.getValidUntil().isBefore(LocalDateTime.now()), cipher.isConfigured(),
                sefazInPlan(company.getId()), sefaz, cteStatus(company.getId(), certificate));
    }

    private void deleteQuietly(String location) {
        if (location == null) {
            return;
        }
        try {
            storage.delete(location);
        } catch (IOException e) {
            log.warn("Could not delete the certificate file {} ({})", location, e.getClass().getSimpleName());
        }
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
