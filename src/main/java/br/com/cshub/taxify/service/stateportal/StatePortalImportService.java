package br.com.cshub.taxify.service.stateportal;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.DuplicateKeys;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.config.StatePortalProperties;
import br.com.cshub.taxify.domain.stateportal.StateOutboundProvider;
import br.com.cshub.taxify.domain.stateportal.StateOutboundProviderRegistry;
import br.com.cshub.taxify.domain.stateportal.StatePortalImportTotals;
import br.com.cshub.taxify.domain.stateportal.StatePortalRouter;
import br.com.cshub.taxify.domain.subscription.CurrentPlans;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.sieg.XmlDownloadResultDTO;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.ImportCompany;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.ImportResult;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.Rejection;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.PayloadTooLargeException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlPackageExtractor;
import br.com.cshub.taxify.integration.stateportal.StatePortalXmlReader;
import br.com.cshub.taxify.repository.StatePortalCompanyRepository;
import br.com.cshub.taxify.repository.StatePortalCompanyRepository.CompanyRow;
import br.com.cshub.taxify.repository.StatePortalCompanyRepository.CoverageRow;
import br.com.cshub.taxify.repository.StatePortalImportRepository;
import br.com.cshub.taxify.repository.SubscriptionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.text.Collator;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The assisted import of the state portal's ZIPs (spec 2026-12-04, PES-RN-05 to 12, route 6.1): several ZIP/XML files of
 * several companies and periods at once, each note routed to its issuer among the firm's companies, stored with the
 * provider's origin and retrieval mode {@code NONE} without duplicating by the key, the coverage grown in the same
 * transaction of each batch, and one history row with only counts.
 *
 * <p>Read as a stream (one XML in memory at a time), stored in batches of {@value #BATCH} per company. One query for the
 * firm's companies and one for their plans, never one per note. A batch that loses the unique key to another source at
 * the same time is written again once and its notes count as already present (AX-RN-22).
 */
@Service
public class StatePortalImportService {

    private static final Logger log = LoggerFactory.getLogger(StatePortalImportService.class);

    static final int BATCH = 50;
    static final int MAX_REJECTIONS = 100;
    /** The zip-bomb guard: entries of one file and uncompressed bytes per MB sent. */
    static final int MAX_ENTRIES_PER_FILE = 10_000;
    static final int MAX_EXPANSION = 20;
    static final String PARSE_CODE = "error.fiscalXml.import.parse";
    static final String UNREADABLE_CODE = "error.stateportal.import.unreadable";

    private final StatePortalAccess access;
    private final StateOutboundProviderRegistry registry;
    private final StatePortalProperties properties;
    private final StatePortalCompanyRepository companyRepository;
    private final StatePortalImportRepository importRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final StatePortalBatchWriter writer;
    private final FiscalXmlPackageExtractor extractor;
    private final CurrentUserService currentUserService;
    private final TenantAccessService tenantAccess;
    private final MessageService messageService;
    private final ObjectMapper json;
    private final Clock clock;
    private final StatePortalRunLink runLink;
    private final StatePortalOutboundCache outboundCache;

    public StatePortalImportService(StatePortalAccess access, StateOutboundProviderRegistry registry,
                                    StatePortalProperties properties, StatePortalCompanyRepository companyRepository,
                                    StatePortalImportRepository importRepository, SubscriptionRepository subscriptionRepository,
                                    StatePortalBatchWriter writer, FiscalXmlPackageExtractor extractor,
                                    CurrentUserService currentUserService, TenantAccessService tenantAccess,
                                    MessageService messageService, ObjectMapper json, Clock clock, StatePortalRunLink runLink,
                                    StatePortalOutboundCache outboundCache) {
        this.access = access;
        this.registry = registry;
        this.properties = properties;
        this.companyRepository = companyRepository;
        this.importRepository = importRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.writer = writer;
        this.extractor = extractor;
        this.currentUserService = currentUserService;
        this.tenantAccess = tenantAccess;
        this.messageService = messageService;
        this.json = json;
        this.clock = clock;
        this.runLink = runLink;
        this.outboundCache = outboundCache;
    }

    /** 6.1 and 6.9: {@code collectionRunId} not null = sent by the collector extension (its counts add to the run). */
    public ImportResult importFiles(String uf, List<MultipartFile> files, UUID collectionRunId) {
        User user = currentUserService.getCurrentUser().orElseThrow();
        UUID firmId = user.getAccountingFirm().getId();
        access.requireImport(firmId);
        StateOutboundProvider provider = provider(uf);
        List<MultipartFile> sent = files == null ? List.of() : files.stream().filter(f -> f != null && !f.isEmpty()).toList();
        checkLimits(sent);
        if (collectionRunId != null) {
            runLink.requireActive(firmId, collectionRunId);
        }
        long started = System.nanoTime();
        Context context = context(firmId, provider);
        boolean failed = false;
        try {
            for (MultipartFile file : sent) {
                readFile(file, context);
            }
            context.flushAll();
        } catch (FiscalXmlPackageExtractor.LimitExceededException e) {
            failed = true;
            throw tooLarge();
        } catch (RuntimeException e) {
            failed = true;
            throw e;
        } finally {
            if (failed && collectionRunId != null) {
                runLink.recordImport(firmId, collectionRunId, context.tally.toTotals(), false);
            }
        }
        if (context.found == 0) {
            throw new BadRequestException("error.fiscalXml.import.no.xml.found",
                    messageService.getMessage("error.fiscalXml.import.no.xml.found"));
        }
        StatePortalImportTotals totals = context.tally.toTotals();
        UUID importId = UUID.randomUUID();
        importRepository.insert(importId, firmId, user.getId(), provider.providerKey(), sent.size(), totalsJson(totals),
                collectionRunId, LocalDateTime.now(clock));
        if (collectionRunId != null) {
            runLink.recordImport(firmId, collectionRunId, totals, true);
        }
        if (totals.stored() > 0) {
            outboundCache.evict(firmId);
        }
        log.info("stateportal.import firm={} user={} provider={} files={} xmlRead={} stored={} alreadyPresent={}"
                        + " ignoredCteAuthorized={} ignoredPassageRecord={} notRegistered={} notInPortfolio={} parseErrors={}"
                        + " run={} ms={}", firmId, user.getId(), provider.providerKey(), sent.size(), totals.xmlRead(),
                totals.stored(), totals.alreadyPresent(), totals.ignoredCteAuthorized(), totals.ignoredPassageRecord(),
                totals.notRegistered(), totals.notInPortfolio(), totals.parseErrors(), collectionRunId,
                (System.nanoTime() - started) / 1_000_000);
        return new ImportResult(importId, sent.size(), totals, companies(context), List.copyOf(context.rejections));
    }

    private StateOutboundProvider provider(String uf) {
        StateOutboundProvider provider = registry.byUf(uf).orElseThrow(() -> new ResourceNotFoundException(
                "error.stateportal.provider.not.found", messageService.getMessage("error.stateportal.provider.not.found")));
        if (!registry.enabled(uf)) {
            throw new ConflictException("error.stateportal.provider.disabled",
                    messageService.getMessage("error.stateportal.provider.disabled"));
        }
        return provider;
    }

    /** PES-RN-06: at least one file, at most {@code MAX_FILES}, at most {@code MAX_MB} in total. */
    private void checkLimits(List<MultipartFile> files) {
        if (files.isEmpty()) {
            throw new BadRequestException("error.stateportal.import.empty", messageService.getMessage("error.stateportal.import.empty"));
        }
        int maxFiles = properties.getImportMaxFiles();
        if (files.size() > maxFiles) {
            throw new BadRequestException("error.stateportal.import.too.many.files",
                    messageService.getMessage("error.stateportal.import.too.many.files", String.valueOf(maxFiles)),
                    Map.of("maxFiles", maxFiles));
        }
        long total = files.stream().mapToLong(MultipartFile::getSize).sum();
        if (total > maxBytes()) {
            throw tooLarge();
        }
    }

    private long maxBytes() {
        return properties.getImportMaxMb() * 1024L * 1024L;
    }

    private PayloadTooLargeException tooLarge() {
        int maxMb = properties.getImportMaxMb();
        return new PayloadTooLargeException("error.stateportal.import.too.large",
                messageService.getMessage("error.stateportal.import.too.large", String.valueOf(maxMb)), Map.of("maxMb", maxMb));
    }

    // ------------------------------------------------------------------ reading

    private void readFile(MultipartFile file, Context context) throws FiscalXmlPackageExtractor.LimitExceededException {
        String fileName = safeName(file.getOriginalFilename());
        try (InputStream in = file.getInputStream()) {
            context.found += extractor.forEachNamedXml(in, context.limits,
                    (entry, xml) -> handle(entry == null ? fileName : fileName + "/" + entry, entry == null ? fileName : entry,
                            xml, context));
        } catch (FiscalXmlPackageExtractor.LimitExceededException e) {
            throw e;
        } catch (IOException e) {
            // a file that does not open (a broken zip): one read failure, named by the file the user sent
            context.found++;
            context.tally.parseErrors++;
            context.reject(fileName, UNREADABLE_CODE);
        }
    }

    /** PES-RN-08: by the name, then by the content. */
    private void handle(String displayName, String entryName, byte[] xml, Context context) {
        if (xml == null) {
            context.tally.parseErrors++;
            context.reject(displayName, PARSE_CODE);
            return;
        }
        StatePortalXmlReader.Entry entry = StatePortalXmlReader.read(entryName, xml);
        switch (entry.kind()) {
            case IGNORED_CTE_AUTHORIZED -> context.tally.ignoredCteAuthorized++;
            case IGNORED_PASSAGE_RECORD -> context.tally.ignoredPassageRecord++;
            case UNSUPPORTED -> context.tally.unsupported++;
            case PARSE_ERROR -> {
                context.tally.parseErrors++;
                context.reject(displayName, PARSE_CODE);
            }
            case EVENT -> routeEvent(entry, xml, displayName, context);
            case NOTE -> routeNote(entry, xml, displayName, context);
        }
    }

    private void routeNote(StatePortalXmlReader.Entry entry, byte[] xml, String name, Context context) {
        StatePortalRouter.Route route = context.router.route(entry.model(), entry.issuerCnpj());
        if (!count(route, context)) {
            return;
        }
        if (route.ufMismatch()) {
            context.tally.ufMismatch++;
        }
        context.add(route.company().companyId(), new StatePortalBatchWriter.Item(xml, name, entry.model(),
                entry.outbound() ? entry.issueDate() : null));
    }

    private void routeEvent(StatePortalXmlReader.Entry entry, byte[] xml, String name, Context context) {
        StatePortalRouter.Route route = context.router.routeEvent(entry.accessKey());
        if (!count(route, context)) {
            return;
        }
        context.tally.events++;
        context.add(route.company().companyId(), new StatePortalBatchWriter.Item(xml, name, null, null));
    }

    /** @return true = to store; otherwise the outcome is counted here */
    private static boolean count(StatePortalRouter.Route route, Context context) {
        switch (route.outcome()) {
            case STORE -> {
                return true;
            }
            case NOT_NFE -> context.tally.notNfe++;
            case INACTIVE -> context.tally.inactive++;
            case NOT_IN_PLAN -> context.tally.notInPlan++;
            case NOT_IN_PORTFOLIO -> context.tally.notInPortfolio++;
            case NOT_REGISTERED -> context.tally.notRegistered++;
        }
        return false;
    }

    // ------------------------------------------------------------------ the request's map and batches

    private Context context(UUID firmId, StateOutboundProvider provider) {
        Optional<UUID> restricted = tenantAccess.getRestrictedUserId();
        List<CompanyRow> rows = companyRepository.companies(firmId, restricted.orElse(null));
        CurrentPlans plans = CurrentPlans.of(subscriptionRepository.findCurrentPlanServicesOfFirm(LocalDate.now(clock), firmId));
        Map<String, StatePortalRouter.Candidate> byCnpj = new HashMap<>();
        for (CompanyRow row : rows) {
            if (row.cnpj() == null || row.cnpj().length() != 14) {
                continue;
            }
            StatePortalRouter.Candidate candidate = new StatePortalRouter.Candidate(row.companyId(), row.name(), row.active(),
                    plans.includes(row.companyId(), PlanServiceEnum.FISCAL_XML_IMPORT), row.inPortfolio(), row.uf());
            // two companies with one CNPJ in the firm: the active one wins
            byCnpj.merge(row.cnpj(), candidate, (a, b) -> a.active() ? a : b);
        }
        return new Context(firmId, provider, new StatePortalRouter(byCnpj, provider.uf()),
                new FiscalXmlPackageExtractor.Limits(MAX_ENTRIES_PER_FILE, maxBytes() * MAX_EXPANSION));
    }

    private void flush(Context context, UUID companyId, List<StatePortalBatchWriter.Item> items) {
        if (items.isEmpty()) {
            return;
        }
        StatePortalBatchWriter.Result result = writeOnce(context, companyId, items);
        context.tally.stored += result.stored();
        context.tally.alreadyPresent += result.alreadyPresent();
        context.tally.parseErrors += result.parseErrors();
        for (XmlDownloadResultDTO.Rejection rejection : result.rejections()) {
            context.reject(rejection.fileName(), rejection.reason());
        }
        int[] perCompany = context.perCompany.computeIfAbsent(companyId, id -> new int[2]);
        perCompany[0] += result.stored();
        perCompany[1] += result.alreadyPresent();
        for (StatePortalBatchWriter.Item item : items) {
            if (item.model() != null) {
                context.models.computeIfAbsent(companyId, id -> new java.util.TreeSet<>()).add(item.model());
            }
        }
        items.clear();
    }

    /** CA-PES-09: the race with another source on the unique key - written again once, the note is then already present. */
    private StatePortalBatchWriter.Result writeOnce(Context context, UUID companyId, List<StatePortalBatchWriter.Item> items) {
        try {
            return writer.write(context.firmId, companyId, context.provider.providerKey(), items);
        } catch (RuntimeException e) {
            if (!DuplicateKeys.isDuplicateKey(e)) {
                throw e;
            }
            log.info("stateportal.import.retry firm={} company={} reason=duplicate", context.firmId, companyId);
            return writer.write(context.firmId, companyId, context.provider.providerKey(), items);
        }
    }

    /**
     * 6.1 {@code companies}: per company and model, by name then model; stored/alreadyPresent are per company (the
     * persistence does not split them by model), repeated on each model line of it.
     */
    private List<ImportCompany> companies(Context context) {
        if (context.perCompany.isEmpty()) {
            return List.of();
        }
        Map<String, CoverageRow> coverage = companyRepository.coverage(context.perCompany.keySet());
        Map<UUID, String> names = new HashMap<>();
        context.router.candidates().forEach(c -> names.put(c.companyId(), c.name()));
        List<ImportCompany> result = new ArrayList<>();
        context.perCompany.forEach((companyId, counts) -> {
            java.util.Set<String> models = context.models.getOrDefault(companyId, java.util.Set.of());
            for (String model : models.isEmpty() ? java.util.Set.of("55") : models) {
                CoverageRow row = coverage.get(StatePortalCompanyRepository.key(companyId, model));
                result.add(new ImportCompany(companyId, names.get(companyId), model, counts[0], counts[1],
                        row == null ? null : row.coveredUntil()));
            }
        });
        Collator collator = Collator.getInstance(Locale.forLanguageTag("pt-BR"));
        collator.setStrength(Collator.PRIMARY);
        result.sort(Comparator.comparing((ImportCompany c) -> c.companyName() == null ? "" : c.companyName(), collator)
                .thenComparing(ImportCompany::model));
        return result;
    }

    private String totalsJson(StatePortalImportTotals totals) {
        try {
            return json.writeValueAsString(totals);
        } catch (RuntimeException e) {
            return null;
        }
    }

    StatePortalImportTotals parseTotals(String value) {
        if (value == null || value.isBlank()) {
            return StatePortalImportTotals.ZERO;
        }
        try {
            return json.readValue(value, StatePortalImportTotals.class);
        } catch (RuntimeException e) {
            return StatePortalImportTotals.ZERO;
        }
    }

    /** The name of the file the user sent, without a client path. */
    private static String safeName(String original) {
        if (original == null || original.isBlank()) {
            return "arquivo";
        }
        String name = original.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        return name.length() > 120 ? name.substring(0, 120) : name;
    }

    /** One request: the map, the batches by company and the tally. */
    private final class Context {
        final UUID firmId;
        final StateOutboundProvider provider;
        final StatePortalRouter router;
        final FiscalXmlPackageExtractor.Limits limits;
        final StatePortalImportTotals.Tally tally = new StatePortalImportTotals.Tally();
        final Map<UUID, List<StatePortalBatchWriter.Item>> batches = new LinkedHashMap<>();
        final Map<UUID, int[]> perCompany = new LinkedHashMap<>();
        final Map<UUID, java.util.Set<String>> models = new HashMap<>();
        final List<Rejection> rejections = new ArrayList<>();
        int found;

        Context(UUID firmId, StateOutboundProvider provider, StatePortalRouter router, FiscalXmlPackageExtractor.Limits limits) {
            this.firmId = firmId;
            this.provider = provider;
            this.router = router;
            this.limits = limits;
        }

        void add(UUID companyId, StatePortalBatchWriter.Item item) {
            List<StatePortalBatchWriter.Item> batch = batches.computeIfAbsent(companyId, id -> new ArrayList<>());
            batch.add(item);
            if (batch.size() >= BATCH) {
                flush(this, companyId, batch);
            }
        }

        void flushAll() {
            batches.forEach((companyId, batch) -> flush(this, companyId, batch));
        }

        void reject(String fileName, String code) {
            if (rejections.size() < MAX_REJECTIONS) {
                rejections.add(new Rejection(fileName, code));
            }
        }
    }
}
