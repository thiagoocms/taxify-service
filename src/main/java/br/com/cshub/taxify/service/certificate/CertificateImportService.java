package br.com.cshub.taxify.service.certificate;

import br.com.cshub.taxify.common.CurrentFirmService;
import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.DocumentNumbers;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.SecretCipher;
import br.com.cshub.taxify.config.CertificateImportProperties;
import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.domain.certificate.CertificateImportBatch;
import br.com.cshub.taxify.domain.certificate.CertificateImportClassifier;
import br.com.cshub.taxify.domain.certificate.CertificateImportClassifier.CompanyRef;
import br.com.cshub.taxify.domain.certificate.CertificateImportClassifier.Facts;
import br.com.cshub.taxify.domain.certificate.CertificateImportClassifier.Match;
import br.com.cshub.taxify.domain.certificate.CertificateSummary;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.Batch;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.BatchPage;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.CertificateInfo;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.CompanyInfo;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.Current;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.ItemRequest;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.ItemResult;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.Request;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.Response;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.Settings;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.StartRequest;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.StartResponse;
import br.com.cshub.taxify.enumerated.CertificateImportResult;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.exception.UnauthorizedException;
import br.com.cshub.taxify.integration.sefaz.A1Certificate;
import br.com.cshub.taxify.repository.CertificateImportBatchCounters;
import br.com.cshub.taxify.repository.CertificateImportBatchRepository;
import br.com.cshub.taxify.repository.CompanyCertificateRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Transactional;

import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Bulk import of A1 certificates (spec 2026-12-02-importacao-certificados-a1-em-lote). Two stateless steps: <b>check</b>
 * ({@link #preview}, nothing written - CI-RN-05) and <b>import</b> ({@link #importItems}, inside a batch opened by
 * {@link #start} and closed by {@link #finish}). Each file is opened in memory only (CI-RN-15), classified by the pure
 * {@link CertificateImportClassifier} and, on import, written in its own transaction by {@link CertificateImportItemWriter}.
 * The firm's companies and certificates are read once per request (no query per file).
 *
 * <p>Nothing sensitive is logged (CI-RN-16): only ids, the {@code ref} of the file, the result and counts.
 */
@Service
public class CertificateImportService {

    private static final Logger log = LoggerFactory.getLogger(CertificateImportService.class);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;
    /** Base64 of a file at the limit plus slack for line breaks: longer than this is not a certificate. */
    private static final int MAX_BASE64_CHARS = (CertificateImportProperties.MAX_FILE_BYTES / 3 + 2) * 4;
    private static final String NOT_FOUND_CODE = "error.generic.not.found";
    private static final String BATCH_NOT_FOUND_CODE = "error.certificate.import.batch.not.found";
    private static final String BATCH_CLOSED_CODE = "error.certificate.import.batch.closed";

    private final CertificateImportProperties properties;
    private final SecretCipher cipher;
    private final CurrentFirmService currentFirm;
    private final CurrentUserService currentUser;
    private final CompanyRepository companyRepository;
    private final CompanyCertificateRepository certificateRepository;
    private final CertificateImportBatchRepository batchRepository;
    private final CertificateImportBatchCounters counters;
    private final CertificateImportItemWriter writer;
    private final CertificateImportGate gate;
    private final MessageService messageService;
    private final Clock clock;

    public CertificateImportService(CertificateImportProperties properties, SecretCipher cipher, CurrentFirmService currentFirm,
                                    CurrentUserService currentUser, CompanyRepository companyRepository,
                                    CompanyCertificateRepository certificateRepository,
                                    CertificateImportBatchRepository batchRepository, CertificateImportBatchCounters counters,
                                    CertificateImportItemWriter writer, CertificateImportGate gate,
                                    MessageService messageService, Clock clock) {
        this.properties = properties;
        this.cipher = cipher;
        this.currentFirm = currentFirm;
        this.currentUser = currentUser;
        this.companyRepository = companyRepository;
        this.certificateRepository = certificateRepository;
        this.batchRepository = batchRepository;
        this.counters = counters;
        this.writer = writer;
        this.gate = gate;
        this.messageService = messageService;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ routes

    /** 6.1 - answers with the feature off, so the front knows whether to show the button. */
    public Settings settings() {
        return new Settings(properties.isEnabled(), cipher.isConfigured(), properties.getMaxFilesPerRequest(),
                properties.getMaxFilesPerBatch(), CertificateImportProperties.MAX_FILE_BYTES,
                CertificateImportClassifier.EXPIRING_WARNING_DAYS, properties.isAllowWithoutEncryptionKey());
    }

    /** 6.2 - checks what would happen; writes nothing (no batch, no file, no certificate). */
    public Response preview(Request request) {
        requireEnabled();
        requireEncryptionKey();
        List<ItemRequest> items = validate(request);
        UUID firmId = currentFirm.requireId();
        return gate.run(() -> process(firmId, items, null));
    }

    /** 6.3 - opens the batch. */
    public StartResponse start(StartRequest request) {
        requireEnabled();
        requireEncryptionKey();
        int expected = request == null || request.expectedFiles() == null ? 0 : request.expectedFiles();
        if (expected < 1 || expected > properties.getMaxFilesPerBatch()) {
            throw new BadRequestException(messageService.getMessage("error.certificate.import.expected.invalid",
                    String.valueOf(properties.getMaxFilesPerBatch())));
        }
        User user = currentUser.getCurrentUser().orElseThrow(() -> new UnauthorizedException("error.auth.session.expired",
                messageService.getMessage("error.auth.session.expired")));
        CertificateImportBatch batch = batchRepository.save(
                new CertificateImportBatch(currentFirm.require(), user, clock.instant(), expected));
        log.info("certificate.import.batch.started firm={} user={} batch={} expectedFiles={} encrypted={}",
                batch.getAccountingFirm().getId(), user.getId(), batch.getId(), expected, cipher.isConfigured());
        if (!cipher.isConfigured()) {
            log.warn("certificate.import.batch.without.encryption firm={} batch={}", batch.getAccountingFirm().getId(), batch.getId());
        }
        return new StartResponse(batch.getId(), recife(batch.startedAt()));
    }

    /** 6.3 - imports one block into the open batch; the results are what happened. */
    public Response importItems(UUID batchId, Request request) {
        requireEnabled();
        requireEncryptionKey();
        List<ItemRequest> items = validate(request);
        UUID firmId = currentFirm.requireId();
        CertificateImportBatch batch = openBatch(batchId, firmId);
        return gate.run(() -> {
            Response response = process(firmId, items, batch);
            counters.add(batchId, response.summary());
            return response;
        });
    }

    /** 6.3 - closes the batch; calling again returns the same. An interrupted one (open for over 2 h) is 409. */
    @Transactional
    public Batch finish(UUID batchId) {
        requireEnabled();
        UUID firmId = currentFirm.requireId();
        CertificateImportBatch batch = ownedBatch(batchId, firmId);
        Instant now = clock.instant();
        CertificateImportBatch.Status status = batch.status(now);
        if (status == CertificateImportBatch.Status.INTERRUPTED) {
            throw closed(batchId);
        }
        if (status == CertificateImportBatch.Status.OPEN) {
            batch.finish(now);
            batchRepository.save(batch);
            log.info("certificate.import.batch.finished firm={} batch={} processedFiles={} counts={}", firmId, batchId,
                    batch.getProcessedFiles(), nonZero(batch.summary()));
        }
        return toDto(batch, now);
    }

    /** 6.4 - the firm's history, newest first. */
    @Transactional(readOnly = true)
    public BatchPage history(Integer page, Integer size) {
        requireEnabled();
        int pageSize = size == null || size < 1 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        Page<CertificateImportBatch> found = batchRepository.findByAccountingFirm_IdOrderByStartedAtDesc(
                currentFirm.requireId(), PageRequest.of(Math.max(0, page == null ? 0 : page), pageSize));
        Instant now = clock.instant();
        return new BatchPage(found.getContent().stream().map(batch -> toDto(batch, now)).toList(), found.getNumber(),
                found.getSize(), found.getTotalElements(), found.getTotalPages());
    }

    // ------------------------------------------------------------------ guards

    /** CI-RN-01: with the feature off the route does not exist. */
    private void requireEnabled() {
        if (!properties.isEnabled()) {
            throw new ResourceNotFoundException(NOT_FOUND_CODE, messageService.getMessage(NOT_FOUND_CODE));
        }
    }

    /** CI-RN-14: the bulk import never stores a certificate without the key, unless the temporary flag allows it. */
    private void requireEncryptionKey() {
        if (!cipher.isConfigured() && !properties.isAllowWithoutEncryptionKey()) {
            throw new ConflictException("error.certificate.import.encryption.key.missing",
                    messageService.getMessage("error.certificate.import.encryption.key.missing"));
        }
    }

    private List<ItemRequest> validate(Request request) {
        List<ItemRequest> items = request == null || request.items() == null ? List.of() : request.items();
        if (items.isEmpty()) {
            throw new BadRequestException("error.certificate.import.items.empty",
                    messageService.getMessage("error.certificate.import.items.empty"));
        }
        int max = properties.getMaxFilesPerRequest();
        if (items.size() > max) {
            throw new BadRequestException("error.certificate.import.items.too.many",
                    messageService.getMessage("error.certificate.import.items.too.many", String.valueOf(max)), Map.of("max", max));
        }
        Set<Integer> refs = new HashSet<>();
        for (ItemRequest item : items) {
            if (item == null || item.ref() == null || item.ref() < 1) {
                throw new BadRequestException(messageService.getMessage(BadRequestException.DEFAULT_CODE));
            }
            if (!refs.add(item.ref())) {
                throw new BadRequestException("error.certificate.import.ref.duplicated",
                        messageService.getMessage("error.certificate.import.ref.duplicated"), Map.of("ref", item.ref()));
            }
        }
        return items;
    }

    private CertificateImportBatch ownedBatch(UUID batchId, UUID firmId) {
        UUID userId = currentUser.getCurrentUser().map(User::getId).orElse(null);
        return (userId == null ? java.util.Optional.<CertificateImportBatch>empty() : batchRepository.findOwned(batchId, firmId, userId))
                .orElseThrow(() -> new ResourceNotFoundException(BATCH_NOT_FOUND_CODE, messageService.getMessage(BATCH_NOT_FOUND_CODE)));
    }

    /** CI-RN-18: items only enter a batch of the same firm and user that is still open (and not older than 2 h). */
    private CertificateImportBatch openBatch(UUID batchId, UUID firmId) {
        CertificateImportBatch batch = ownedBatch(batchId, firmId);
        if (batch.status(clock.instant()) != CertificateImportBatch.Status.OPEN) {
            throw closed(batchId);
        }
        return batch;
    }

    private ConflictException closed(UUID batchId) {
        return new ConflictException(BATCH_CLOSED_CODE, messageService.getMessage(BATCH_CLOSED_CODE), Map.of("batchId", batchId));
    }

    // ------------------------------------------------------------------ processing

    /** Everything one request needs from the database, read once. */
    private record Context(UUID firmId, UUID batchId, Instant now, List<CompanyRef> companies,
                           Map<UUID, CertificateSummary> certificatesByCompany, Set<String> seen, boolean write) {
    }

    private Response process(UUID firmId, List<ItemRequest> items, CertificateImportBatch batch) {
        long started = System.nanoTime();
        UUID batchId = batch == null ? null : batch.getId();
        Context context = context(firmId, batch);
        int room = batch == null ? Integer.MAX_VALUE : Math.max(0, properties.getMaxFilesPerBatch() - batch.getProcessedFiles());
        List<ItemResult> results = new ArrayList<>(items.size());
        int processed = 0;
        for (ItemRequest item : items) {
            if (processed >= room) {
                results.add(result(item.ref(), CertificateImportResult.BATCH_LIMIT, null, null, null, List.of(), null));
                continue;
            }
            processed++;
            results.add(processItem(context, item));
        }
        Map<CertificateImportResult, Integer> summary = summarize(results);
        log.info("certificate.import.items firm={} batch={} preview={} items={} counts={} elapsedMs={}", firmId,
                batchId, batch == null, items.size(), nonZero(summary), (System.nanoTime() - started) / 1_000_000);
        return new Response(results, summary);
    }

    private Context context(UUID firmId, CertificateImportBatch batch) {
        List<CompanyRef> companies = companyRepository.findByAccountingFirm_IdAndDeletedIsFalseOrderByNameAsc(firmId).stream()
                .map(company -> new CompanyRef(company.getId(), company.getName(), cnpjOf(company), !Boolean.FALSE.equals(company.getActive())))
                .toList();
        Map<UUID, CertificateSummary> byCompany = new java.util.HashMap<>();
        certificateRepository.summariesOfFirm(firmId).forEach(summary -> byCompany.put(summary.companyId(), summary));
        Set<String> seen = new HashSet<>();
        if (batch != null) {
            seen.addAll(certificateRepository.fingerprintsOfBatch(batch.getId()));
        }
        return new Context(firmId, batch == null ? null : batch.getId(), clock.instant(), companies, byCompany, seen, batch != null);
    }

    /** CI-RN-07, in order. The .pfx bytes and the password are cleared at the end, whatever happened (CI-RN-15). */
    private ItemResult processItem(Context context, ItemRequest item) {
        byte[] pfx = decode(item.contentBase64());
        if (pfx == null) {
            return result(item.ref(), CertificateImportResult.INVALID_FILE, null, null, null, List.of(), null);
        }
        A1Certificate certificate = null;
        try {
            try {
                certificate = A1Certificate.open(pfx, item.password());
            } catch (GeneralSecurityException e) {
                return result(item.ref(), A1Certificate.isWrongPassword(e) ? CertificateImportResult.WRONG_PASSWORD
                        : CertificateImportResult.INVALID_FILE, null, null, null, List.of(), null);
            }
            return classify(context, item, certificate, pfx);
        } finally {
            if (certificate != null) {
                certificate.wipe();
            }
            Arrays.fill(pfx, (byte) 0);
        }
    }

    private ItemResult classify(Context context, ItemRequest item, A1Certificate certificate, byte[] pfx) {
        Instant now = context.now();
        Facts facts = new Facts(certificate.cnpj(), certificate.fingerprintSha256(), certificate.notBefore(), certificate.notAfter());
        CertificateInfo info = info(certificate, now);
        if (facts.cnpj() == null) {
            return result(item.ref(), CertificateImportResult.NO_CNPJ, info, null, null, List.of(), null);
        }
        if (CertificateImportClassifier.expired(facts.validUntil(), now)) {
            return result(item.ref(), CertificateImportResult.EXPIRED, info, null, null, List.of(), recifeDate(facts.validUntil()));
        }
        if (!context.seen().add(facts.fingerprint())) {
            return result(item.ref(), CertificateImportResult.DUPLICATE, info, null, null, List.of(), null);
        }
        Match match = CertificateImportClassifier.match(facts.cnpj(), item.targetCompanyId(), context.companies());
        if (!match.found()) {
            return notMatched(context, item, info, facts, match);
        }
        CompanyInfo company = companyInfo(match.company());
        Outcome outcome = context.write() ? write(context, item, match.company(), facts, certificate, pfx)
                : check(context, match.company(), facts);
        if (outcome.result() == CertificateImportResult.ERROR) {
            context.seen().remove(facts.fingerprint());
        }
        Current current = outcome.currentValidUntil() == null && outcome.source() == null ? null
                : new Current(outcome.currentValidUntil() == null ? null : recife(outcome.currentValidUntil()), outcome.source());
        return result(item.ref(), outcome.result(), info, company, current, List.of(),
                outcome.currentValidUntil() == null ? null : recifeDate(outcome.currentValidUntil()));
    }

    private ItemResult notMatched(Context context, ItemRequest item, CertificateInfo info, Facts facts, Match match) {
        CertificateImportResult failure = match.failure();
        context.seen().remove(facts.fingerprint());
        if (failure == CertificateImportResult.COMPANY_NOT_FOUND) {
            // CI-RN-10: the same-root companies, to let the ADMIN pick the branch that receives the head office's certificate
            List<CompanyInfo> sameRoot = CertificateImportClassifier.sameRootCompanies(facts.cnpj(), context.companies()).stream()
                    .map(CertificateImportService::companyInfo).toList();
            return result(item.ref(), failure, info, null, null, sameRoot, null);
        }
        return result(item.ref(), failure, info, match.company() == null ? null : companyInfo(match.company()), null, List.of(), null);
    }

    /** The checking step: decides from what was read at the start of the request; nothing is written. */
    private Outcome check(Context context, CompanyRef company, Facts facts) {
        CertificateSummary own = context.certificatesByCompany().get(company.id());
        CertificateImportClassifier.Own ownFacts = own == null ? null : new CertificateImportClassifier.Own(own.fingerprint(),
                own.cnpj(), zoned(own.validFrom()), zoned(own.validUntil()));
        CertificateImportResult result = CertificateImportClassifier.decide(facts, ownFacts);
        return new Outcome(result, ownFacts == null ? null : ownFacts.validUntil(), source(context, company, own));
    }

    /** The import step: the writer locks the company, reads its certificate again and decides again (CI-RN-12). */
    private Outcome write(Context context, ItemRequest item, CompanyRef company, Facts facts, A1Certificate certificate,
                          byte[] pfx) {
        try {
            CertificateImportItemWriter.Outcome written = tryWrite(context, company, facts, certificate, pfx, item.password());
            if (written.result().stores()) {
                log.info("certificate.import.item.stored batch={} ref={} company={} result={}", context.batchId(), item.ref(),
                        company.id(), written.result());
            }
            return new Outcome(written.result(), written.currentValidUntil(),
                    written.currentValidUntil() != null ? "OWN" : source(context, company, null));
        } catch (RuntimeException e) {
            // only the class: the message of a KeyStore, storage or database error can carry paths or values
            log.warn("certificate.import.item.error batch={} ref={} company={} exception={}", context.batchId(), item.ref(),
                    company.id(), e.getClass().getSimpleName());
            return new Outcome(CertificateImportResult.ERROR, null, null);
        }
    }

    /** CI-RN-12: a violation of the unique key (or of the commit) is tried again once; then it is an error. */
    private CertificateImportItemWriter.Outcome tryWrite(Context context, CompanyRef company, Facts facts,
                                                         A1Certificate certificate, byte[] pfx, String password) {
        try {
            return writer.apply(context.firmId(), company.id(), facts, certificate, pfx, password, context.batchId());
        } catch (DataAccessException | TransactionException e) {
            return writer.apply(context.firmId(), company.id(), facts, certificate, pfx, password, context.batchId());
        }
    }

    private record Outcome(CertificateImportResult result, Instant currentValidUntil, String source) {
    }

    /** {@code OWN}, {@code HEAD_OFFICE} (a company of the same CNPJ root has one) or {@code NONE}. */
    private static String source(Context context, CompanyRef company, CertificateSummary own) {
        if (own != null) {
            return "OWN";
        }
        boolean headOffice = context.companies().stream()
                .filter(other -> !other.id().equals(company.id()) && other.cnpj() != null && company.cnpj() != null
                        && other.cnpj().regionMatches(0, company.cnpj(), 0, 8))
                .anyMatch(other -> context.certificatesByCompany().containsKey(other.id()));
        return headOffice ? "HEAD_OFFICE" : "NONE";
    }

    // ------------------------------------------------------------------ input and output

    /** Base64 without line breaks, strict; null when empty, invalid or above 50 KB (CI-RN-03, row 2). */
    static byte[] decode(String base64) {
        if (base64 == null || base64.isBlank()) {
            return null;
        }
        StringBuilder compact = new StringBuilder(Math.min(base64.length(), MAX_BASE64_CHARS + 1));
        for (int i = 0; i < base64.length(); i++) {
            char c = base64.charAt(i);
            if (c != '\r' && c != '\n' && c != ' ' && c != '\t') {
                compact.append(c);
            }
            if (compact.length() > MAX_BASE64_CHARS) {
                return null;
            }
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(compact.toString());
            if (bytes.length == 0 || bytes.length > CertificateImportProperties.MAX_FILE_BYTES) {
                Arrays.fill(bytes, (byte) 0);
                return null;
            }
            return bytes;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private ItemResult result(int ref, CertificateImportResult result, CertificateInfo certificate, CompanyInfo company,
                              Current current, List<CompanyInfo> sameRoot, String dateArgument) {
        String message = dateArgument == null ? messageService.getMessage(result.messageKey())
                : messageService.getMessage(result.messageKey(), dateArgument);
        return new ItemResult(ref, result, certificate, company, current, sameRoot, message);
    }

    private static Map<CertificateImportResult, Integer> summarize(List<ItemResult> results) {
        Map<CertificateImportResult, Integer> summary = new EnumMap<>(CertificateImportResult.class);
        for (CertificateImportResult result : CertificateImportResult.values()) {
            summary.put(result, 0);
        }
        results.forEach(item -> summary.merge(item.result(), 1, Integer::sum));
        return summary;
    }

    private static Map<CertificateImportResult, Integer> nonZero(Map<CertificateImportResult, Integer> summary) {
        Map<CertificateImportResult, Integer> filtered = new EnumMap<>(CertificateImportResult.class);
        summary.forEach((result, count) -> {
            if (count > 0) {
                filtered.put(result, count);
            }
        });
        return filtered;
    }

    private CertificateInfo info(A1Certificate certificate, Instant now) {
        return new CertificateInfo(certificate.cnpj(), certificate.holderName(), recife(certificate.notBefore()),
                recife(certificate.notAfter()),
                CertificateImportClassifier.expiringSoon(certificate.notAfter(), now, ClockConfig.RECIFE));
    }

    private static CompanyInfo companyInfo(CompanyRef company) {
        return new CompanyInfo(company.id(), company.name(), company.cnpj());
    }

    private Batch toDto(CertificateImportBatch batch, Instant now) {
        return new Batch(batch.getId(), batch.getUser().getName(), recife(batch.startedAt()),
                batch.finishedAt() == null ? null : recife(batch.finishedAt()), batch.status(now).name(),
                batch.getExpectedFiles(), batch.getProcessedFiles(), batch.summary());
    }

    private static String cnpjOf(br.com.cshub.taxify.domain.company.Company company) {
        if (company.getDocument() == null) {
            return null;
        }
        String digits = DocumentNumbers.onlyDigits(company.getDocument().getNumber());
        return digits != null && digits.length() == 14 ? digits : null;
    }

    /** CI-RN-19: ISO-8601 with the offset of Recife. */
    private static OffsetDateTime recife(Instant instant) {
        return instant.atZone(ClockConfig.RECIFE).toOffsetDateTime();
    }

    private static String recifeDate(Instant instant) {
        return instant.atZone(ClockConfig.RECIFE).format(DATE);
    }

    /** The stored {@code LocalDateTime}s were written in the JVM's zone (as {@code A1Certificate} does). */
    private static Instant zoned(java.time.LocalDateTime value) {
        return value == null ? null : value.atZone(ZoneId.systemDefault()).toInstant();
    }
}
