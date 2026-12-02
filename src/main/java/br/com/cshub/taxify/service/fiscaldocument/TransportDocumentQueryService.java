package br.com.cshub.taxify.service.fiscaldocument;

import br.com.cshub.taxify.common.DocumentNumbers;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.Cte;
import br.com.cshub.taxify.domain.fiscaldocument.CteIcms;
import br.com.cshub.taxify.domain.fiscaldocument.CteParticipation;
import br.com.cshub.taxify.domain.fiscaldocument.FiscalDocument;
import br.com.cshub.taxify.domain.fiscaldocument.CteParty;
import br.com.cshub.taxify.domain.fiscaldocument.Party;
import br.com.cshub.taxify.domain.fiscaldocument.PartyIdentity;
import br.com.cshub.taxify.dto.fiscalxml.FiscalXmlEventDTO;
import br.com.cshub.taxify.dto.transport.TransportDocumentDTOs;
import br.com.cshub.taxify.enumerated.CompanyDocumentRole;
import br.com.cshub.taxify.enumerated.FiscalDocumentStatus;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.repository.CteReparseStatusRepository;
import br.com.cshub.taxify.repository.FiscalDocumentSourceQueryRepository;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.HashMap;
import br.com.cshub.taxify.repository.CteRepository;
import br.com.cshub.taxify.repository.FiscalDocumentReferenceRepository;
import br.com.cshub.taxify.repository.FiscalDocumentRepository;
import br.com.cshub.taxify.service.FiscalXmlEventService;
import br.com.cshub.taxify.validation.CompanyValidation;
import org.springframework.context.NoSuchMessageException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import br.com.cshub.taxify.service.xmlexport.FilterLines;
import br.com.cshub.taxify.service.xmlexport.XmlExportSelection;
import br.com.cshub.taxify.service.xmlexport.XmlExportSupport;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The CT-e screens (NSU-RN-32, section 6.1): the company's list of a period (at most 366 days), the detail and the CT-e
 * of a note. The company is checked as everywhere ({@link CompanyValidation}, {@link TenantAccessService}): another
 * firm's or outside the portfolio is 404, without telling it exists. A fixed number of queries per screen: the page,
 * the reference counts of the page, and for the detail its references and events.
 */
@Service
public class TransportDocumentQueryService {

    static final int MAX_DAYS = 366;
    static final int MAX_SIZE = 200;
    private static final Map<String, String> SORTS = Map.of("issueDate", "issueDate", "serviceTotal", "totalAmount", "number", "number");
    private static final List<UUID> NO_IDS = List.of(new UUID(0, 0));

    private final CteRepository cteRepository;
    private final FiscalDocumentRepository documentRepository;
    private final FiscalDocumentReferenceRepository referenceRepository;
    private final FiscalXmlEventService eventService;
    private final CompanyValidation companyValidation;
    private final TenantAccessService tenantAccess;
    private final MessageService messageService;
    private final CteReparseStatusRepository reparseStatus;
    private FiscalDocumentSourceQueryRepository sourceRepository;

    @Autowired(required = false)
    public void setSourceRepository(FiscalDocumentSourceQueryRepository sourceRepository) {
        this.sourceRepository = sourceRepository;
    }

    public TransportDocumentQueryService(CteRepository cteRepository, FiscalDocumentRepository documentRepository,
                                         FiscalDocumentReferenceRepository referenceRepository, FiscalXmlEventService eventService,
                                         CompanyValidation companyValidation, TenantAccessService tenantAccess,
                                         MessageService messageService, CteReparseStatusRepository reparseStatus) {
        this.reparseStatus = reparseStatus;
        this.cteRepository = cteRepository;
        this.documentRepository = documentRepository;
        this.referenceRepository = referenceRepository;
        this.eventService = eventService;
        this.companyValidation = companyValidation;
        this.tenantAccess = tenantAccess;
        this.messageService = messageService;
    }

    /** The filter of the list as it came in the query string. {@code source}: SIEG, SEFAZ_DFE or UPLOAD (CTD-RN-15). */
    public record Filter(String companyId, LocalDate issuedFrom, LocalDate issuedTo, List<String> roles, String status,
                         String nfeAccessKey, String search, int page, int size, String sort, String source) {

        public Filter(String companyId, LocalDate issuedFrom, LocalDate issuedTo, List<String> roles, String status,
                      String nfeAccessKey, String search, int page, int size, String sort) {
            this(companyId, issuedFrom, issuedTo, roles, status, nfeAccessKey, search, page, size, sort, null);
        }
    }

    /** CTD-RN-15: the origins a CT-e list can be filtered by. */
    static final List<DocumentSourceKey> FILTER_SOURCES = List.of(DocumentSourceKey.SIEG, DocumentSourceKey.SEFAZ_DFE,
            DocumentSourceKey.UPLOAD);

    @Transactional(readOnly = true)
    public Page<TransportDocumentDTOs.Summary> list(Filter filter) {
        Validated valid = validate(filter, true);
        PageRequest pageRequest = PageRequest.of(filter.page(), filter.size(), valid.sort());
        Resolved resolved = resolve(valid, filter);
        if (resolved.matchesNothing()) {
            return new PageImpl<>(List.of(), pageRequest, 0);
        }
        Page<Cte> page = query(resolved, pageRequest);
        List<UUID> ids = page.getContent().stream().map(Cte::getId).toList();
        Map<UUID, long[]> counts = referenceRepository.counts(ids);
        Set<UUID> reparsed = reparseStatus.reparsed(ids);
        Map<UUID, List<TransportDocumentDTOs.Source>> sources = sources(ids);
        return page.map(cte -> summary(cte, counts.get(cte.getId()), reparsed, sources));
    }

    /** The filter after the entry rules (400 {@code error.transport.filter.invalid}); {@code sort} only when the list paginates. */
    private record Validated(UUID companyId, Set<CompanyDocumentRole> roles, FiscalDocumentStatus status, String key,
                             DocumentSourceKey source, Sort sort) {
    }

    /** The validated filter with the company checked (404) and the CT-e that carry the NF-e key (EXZ-RN-01: the list's own path). */
    private record Resolved(Company company, Filter filter, Validated valid, List<UUID> carrying, String like, String digits) {

        /** A NF-e key no CT-e carries: the list is empty without asking the table. */
        boolean matchesNothing() {
            return valid.key() != null && carrying.isEmpty();
        }
    }

    /** The checks of the list in their order; an export ignores page, size and sort ({@code paged} false). */
    private Validated validate(Filter filter, boolean paged) {
        UUID companyId = companyIdOf(filter.companyId());
        if (filter.issuedFrom() == null) {
            throw invalid("issuedFrom");
        }
        if (filter.issuedTo() == null || filter.issuedTo().isBefore(filter.issuedFrom())
                || ChronoUnit.DAYS.between(filter.issuedFrom(), filter.issuedTo()) + 1 > MAX_DAYS) {
            throw invalid("issuedTo");
        }
        if (paged && filter.page() < 0) {
            throw invalid("page");
        }
        if (paged && (filter.size() < 1 || filter.size() > MAX_SIZE)) {
            throw invalid("size");
        }
        Set<CompanyDocumentRole> roles = roles(filter.roles());
        FiscalDocumentStatus status = status(filter.status());
        String key = filter.nfeAccessKey() == null || filter.nfeAccessKey().isBlank() ? null : filter.nfeAccessKey().strip();
        if (key != null && (key.length() != 44 || !key.chars().allMatch(Character::isDigit))) {
            throw invalid("nfeAccessKey");
        }
        Sort sort = paged ? sort(filter.sort()) : null;
        return new Validated(companyId, roles, status, key, source(filter.source()), sort);
    }

    private Resolved resolve(Validated valid, Filter filter) {
        Company company = companyValidation.checkExist(valid.companyId());
        List<UUID> carrying = valid.key() == null ? NO_IDS : referenceRepository.ctesCarrying(company.getId(), valid.key());
        String search = filter.search() == null || filter.search().isBlank() ? null : filter.search().strip();
        String like = search == null ? null : "%" + search.toLowerCase(Locale.ROOT).replace("%", "").replace("_", "") + "%";
        String digits = search == null ? null : DocumentNumbers.onlyDigits(search);
        return new Resolved(company, filter, valid, carrying, like, digits == null || digits.isEmpty() ? null : "%" + digits + "%");
    }

    private Page<Cte> query(Resolved resolved, Pageable pageable) {
        Validated valid = resolved.valid();
        Set<CompanyDocumentRole> roles = valid.roles();
        DocumentSourceKey source = valid.source();
        return cteRepository.search(resolved.company().getId(), resolved.filter().issuedFrom().atStartOfDay(),
                resolved.filter().issuedTo().plusDays(1).atStartOfDay(), valid.status(), !roles.isEmpty(),
                roles.contains(CompanyDocumentRole.ISSUER), roles.contains(CompanyDocumentRole.SENDER),
                roles.contains(CompanyDocumentRole.SHIPPER), roles.contains(CompanyDocumentRole.RECEIVER),
                roles.contains(CompanyDocumentRole.RECIPIENT), roles.contains(CompanyDocumentRole.TAKER), resolved.like(),
                resolved.digits(), valid.key() != null, resolved.carrying(), source != null,
                source == null ? DocumentSourceKey.UPLOAD : source, pageable);
    }

    /** The same search without the count, a page at a time (the export reads every page). */
    private Slice<Cte> querySlice(Resolved resolved, Pageable pageable) {
        Validated valid = resolved.valid();
        Set<CompanyDocumentRole> roles = valid.roles();
        DocumentSourceKey source = valid.source();
        return cteRepository.searchSlice(resolved.company().getId(), resolved.filter().issuedFrom().atStartOfDay(),
                resolved.filter().issuedTo().plusDays(1).atStartOfDay(), valid.status(), !roles.isEmpty(),
                roles.contains(CompanyDocumentRole.ISSUER), roles.contains(CompanyDocumentRole.SENDER),
                roles.contains(CompanyDocumentRole.SHIPPER), roles.contains(CompanyDocumentRole.RECEIVER),
                roles.contains(CompanyDocumentRole.RECIPIENT), roles.contains(CompanyDocumentRole.TAKER), resolved.like(),
                resolved.digits(), valid.key() != null, resolved.carrying(), source != null,
                source == null ? DocumentSourceKey.UPLOAD : source, pageable);
    }

    /** Spec 2026-12-02 (EXZ-RN-01): the export of the list - null in services built by hand (the tests). */
    private XmlExportSupport exportSupport;

    @Autowired(required = false)
    public void setExportSupport(XmlExportSupport exportSupport) {
        this.exportSupport = exportSupport;
    }

    /**
     * EXZ-RN-01/08: the CT-e the list shows for this filter (same validations, same {@code CteRepository.search}; page,
     * size and sort ignored) as rows for the ZIP, read only when the count is within {@code maxDocuments}.
     */
    @Transactional(readOnly = true)
    public XmlExportSelection exportSelection(Filter filter, int maxDocuments) {
        Validated valid = validate(filter, false);
        Resolved resolved = resolve(valid, filter);
        FilterLines filters = exportSupport.filters()
                .codes("roles", valid.roles().stream().map(Enum::name).toList())
                .code("status", valid.status() == null ? null : valid.status().name())
                .code("source", valid.source() == null ? null : valid.source().value())
                .text("nfeAccessKey", valid.key())
                .text("search", filter.search());
        if (resolved.matchesNothing()) {
            return exportSupport.selection(resolved.company(), "cte", filter.issuedFrom(), filter.issuedTo(), filters, 0,
                    maxDocuments, List::of);
        }
        long total = query(resolved, XmlExportSupport.firstOfOne()).getTotalElements();
        return exportSupport.selection(resolved.company(), "cte", filter.issuedFrom(), filter.issuedTo(), filters, total,
                maxDocuments, () -> exportSupport.readAll(index -> querySlice(resolved, XmlExportSupport.page(index))));
    }

    @Transactional(readOnly = true)
    public TransportDocumentDTOs.Detail detail(UUID id) {
        Cte cte = cteRepository.findById(id).filter(found -> !found.isDeleted()).orElseThrow(this::notFound);
        if (!tenantAccess.isSameFirm(cte.getCompany().getAccountingFirm().getId()) || !tenantAccess.canAccessCompany(cte.getCompany().getId())) {
            throw notFound();
        }
        List<FiscalDocumentReferenceRepository.Reference> references = referenceRepository.ofDocument(cte.getId());
        long linked = references.stream().filter(reference -> reference.referencedDocumentId() != null).count();
        TransportDocumentDTOs.Summary summary = summary(cte, new long[]{references.size(), linked},
                reparseStatus.reparsed(List.of(cte.getId())), sources(List.of(cte.getId())));
        List<TransportDocumentDTOs.NfeRef> refs = references.stream().map(reference -> new TransportDocumentDTOs.NfeRef(
                reference.referencedAccessKey(), reference.referencedDocumentId(), reference.nfeNumber(),
                reference.nfeIssuerName(), reference.nfeDocumentType())).toList();
        List<TransportDocumentDTOs.Event> events = new ArrayList<>();
        for (FiscalXmlEventDTO event : eventService.eventsOf(cte.getId())) {
            events.add(new TransportDocumentDTOs.Event(event.type(), event.eventAt()));
        }
        CteIcms icms = cte.getIcms();
        return new TransportDocumentDTOs.Detail(summary.id(), summary.accessKey(), summary.number(), summary.series(),
                summary.issueDate(), summary.status(), summary.roles(), summary.primaryRole(), summary.issuerName(),
                summary.takerRole(), summary.takerName(), summary.originUf(), summary.destinationUf(), summary.serviceTotal(),
                summary.icmsAmount(), summary.nfeRefCount(), summary.linkedNfeCount(), summary.parsed(), cte.getCteType(),
                cte.getServiceType(), cte.getModal(), cte.getCfop(), cte.getOperationNature(),
                participant(cte.getIssuer(), cte.getIssuer() == null ? null : cte.getIssuer().uf()),
                participant(cte.getSender(), cte.getSenderUf()), participant(cte.getShipper(), null),
                participant(cte.getReceiver(), null),
                participant(cte.getRecipient(), cte.getRecipient() == null ? null : cte.getRecipient().uf()),
                participant(cte.getTaker(), cte.getTakerUf()),
                cte.getRoute() == null ? null : new TransportDocumentDTOs.Route(cte.getRoute().originCityCode(),
                        cte.getRoute().originUf(), cte.getRoute().destinationCityCode(), cte.getRoute().destinationUf()),
                cte.getAmountReceivable(), cte.getCargoValue(),
                icms == null ? null : new TransportDocumentDTOs.Icms(icms.group(), icms.cst(), icms.base(), icms.rate(), icms.amount()),
                cte.getCanceledAt(), refs, events, cte.getXmlFilePath() != null && cte.getXmlPurgedAt() == null,
                label("cte.type.", cte.getCteType()), label("cte.service.", cte.getServiceType()), label("cte.modal.", cte.getModal()),
                summary.takerRoleLabel(), summary.sources());
    }

    /**
     * The description (pt/en, {@code messages_*}) of a code of the CT-e layout as it is in the XML ({@code tpCTe},
     * {@code tpServ}, {@code modal}) or of the taker's role; null for a code without a description.
     */
    private String label(String prefix, String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        try {
            return messageService.getMessage(prefix + code.strip());
        } catch (NoSuchMessageException e) {
            return null;
        }
    }

    /** The company's CT-e that carry the note (CT-NSU-44: only the same company), latest first. */
    @Transactional(readOnly = true)
    public List<TransportDocumentDTOs.Summary> ofNote(UUID noteId) {
        // inexistent and of another firm or company answer the same 404 (never telling the note exists)
        FiscalDocument note = documentRepository.findXmlDocument(noteId)
                .filter(found -> tenantAccess.isSameFirm(found.getCompany().getAccountingFirm().getId())
                        && tenantAccess.canAccessCompany(found.getCompany().getId()))
                .orElseThrow(() -> new ResourceNotFoundException("error.entity.not.found", messageService.getMessage("error.entity.not.found")));
        if (note instanceof Cte || note.getAccessKey() == null) {
            return List.of();
        }
        List<UUID> ids = referenceRepository.ctesCarrying(note.getCompany().getId(), note.getAccessKey());
        if (ids.isEmpty()) {
            return List.of();
        }
        List<Cte> ctes = cteRepository.findOfCompany(note.getCompany().getId(), ids);
        List<UUID> found = ctes.stream().map(Cte::getId).toList();
        Map<UUID, long[]> counts = referenceRepository.counts(found);
        Set<UUID> reparsed = reparseStatus.reparsed(found);
        Map<UUID, List<TransportDocumentDTOs.Source>> sources = sources(found);
        return ctes.stream().map(cte -> summary(cte, counts.get(cte.getId()), reparsed, sources)).toList();
    }

    /** {@code reparsed}: the copied CT-e re-read by the full parser that kept the old direction (still version 0). */
    private TransportDocumentDTOs.Summary summary(Cte cte, long[] counts, Set<UUID> reparsed,
                                                  Map<UUID, List<TransportDocumentDTOs.Source>> sources) {
        CteParticipation participation = cte.getParticipation();
        List<String> roles = new ArrayList<>();
        if (participation != null) {
            addIf(roles, participation.issuer(), CompanyDocumentRole.ISSUER);
            addIf(roles, participation.sender(), CompanyDocumentRole.SENDER);
            addIf(roles, participation.shipper(), CompanyDocumentRole.SHIPPER);
            addIf(roles, participation.receiver(), CompanyDocumentRole.RECEIVER);
            addIf(roles, participation.recipient(), CompanyDocumentRole.RECIPIENT);
            addIf(roles, participation.taker(), CompanyDocumentRole.TAKER);
        }
        CteIcms icms = cte.getIcms();
        return new TransportDocumentDTOs.Summary(cte.getId(), cte.getAccessKey(), cte.getNumber(), cte.getSeries(), cte.getIssueDate(),
                cte.getStatus() == null ? null : cte.getStatus().name(), roles,
                cte.getCompanyRole() == null ? null : cte.getCompanyRole().name(), cte.getIssuer() == null ? null : cte.getIssuer().name(),
                cte.getTakerRole() == null ? null : cte.getTakerRole().name(), cte.getTaker() == null ? null : cte.getTaker().name(),
                cte.getRoute() == null ? null : cte.getRoute().originUf(), cte.getRoute() == null ? null : cte.getRoute().destinationUf(),
                cte.getTotalAmount(), icms == null ? null : icms.amount(), counts == null ? 0 : counts[0], counts == null ? 0 : counts[1],
                !cte.isUnparsedCopy() || reparsed.contains(cte.getId()),
                cte.getTakerRole() == null ? null : label("cte.taker.", cte.getTakerRole().name()),
                sources.getOrDefault(cte.getId(), List.of()));
    }

    /** CTD-RN-15: the origins of the page in one query (none without a source repository - tests built without it). */
    private Map<UUID, List<TransportDocumentDTOs.Source>> sources(List<UUID> ids) {
        if (sourceRepository == null || ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<TransportDocumentDTOs.Source>> sources = new HashMap<>();
        sourceRepository.originsOf(ids).forEach((id, origins) -> sources.put(id, origins.stream()
                .map(origin -> new TransportDocumentDTOs.Source(origin.source(), origin.mode(),
                        origin.firstSeenAt() == null ? null : origin.firstSeenAt().atZone(ClockConfig.RECIFE).toOffsetDateTime()))
                .toList()));
        return sources;
    }

    private DocumentSourceKey source(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.strip().toUpperCase(Locale.ROOT);
        return FILTER_SOURCES.stream().filter(source -> source.value().equals(text)).findFirst()
                .orElseThrow(() -> invalid("source"));
    }

    private static void addIf(List<String> roles, Boolean flag, CompanyDocumentRole role) {
        if (Boolean.TRUE.equals(flag)) {
            roles.add(role.name());
        }
    }

    private static TransportDocumentDTOs.Participant participant(Party party, String uf) {
        return party == null ? null : participant(party, party.name(), uf);
    }

    private static TransportDocumentDTOs.Participant participant(CteParty party, String uf) {
        return party == null ? null : participant(party, party.name(), uf);
    }

    private static TransportDocumentDTOs.Participant participant(PartyIdentity party, String name, String uf) {
        if (party.document() == null && name == null) {
            return null;
        }
        return new TransportDocumentDTOs.Participant(mask(party.document()),
                party.documentType() == null ? null : party.documentType().name(), name, uf);
    }

    /** CX-RN-05: a CPF shows only its middle ({@code ***.456.789-**}); a CNPJ as it is. */
    static String mask(String document) {
        if (document == null) {
            return null;
        }
        String digits = DocumentNumbers.onlyDigits(document);
        if (digits.length() != 11) {
            return document;
        }
        return "***." + digits.substring(3, 6) + "." + digits.substring(6, 9) + "-**";
    }

    private Set<CompanyDocumentRole> roles(List<String> values) {
        Set<CompanyDocumentRole> roles = EnumSet.noneOf(CompanyDocumentRole.class);
        if (values == null) {
            return roles;
        }
        for (String value : values) {
            for (String part : value.split(",")) {
                if (part.isBlank()) {
                    continue;
                }
                try {
                    CompanyDocumentRole role = CompanyDocumentRole.valueOf(part.strip().toUpperCase(Locale.ROOT));
                    if (role == CompanyDocumentRole.THIRD_PARTY) {
                        throw invalid("roles");
                    }
                    roles.add(role);
                } catch (IllegalArgumentException e) {
                    throw invalid("roles");
                }
            }
        }
        return roles;
    }

    private FiscalDocumentStatus status(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return FiscalDocumentStatus.valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw invalid("status");
        }
    }

    private Sort sort(String value) {
        String text = value == null || value.isBlank() ? "issueDate,desc" : value.strip();
        String[] parts = text.split(",");
        String property = SORTS.get(parts[0].strip());
        if (property == null || parts.length > 2) {
            throw invalid("sort");
        }
        String direction = parts.length == 2 ? parts[1].strip().toLowerCase(Locale.ROOT) : "asc";
        if (!direction.equals("asc") && !direction.equals("desc")) {
            throw invalid("sort");
        }
        Sort.Direction dir = direction.equals("desc") ? Sort.Direction.DESC : Sort.Direction.ASC;
        Sort sort = Sort.by(dir, property);
        if (!property.equals("number")) {
            sort = sort.and(Sort.by(dir, "number"));
        }
        return sort.and(Sort.by(Sort.Direction.ASC, "id"));
    }

    private UUID companyIdOf(String companyId) {
        if (companyId == null || companyId.isBlank()) {
            throw invalid("companyId");
        }
        try {
            return UUID.fromString(companyId.strip());
        } catch (IllegalArgumentException e) {
            throw invalid("companyId");
        }
    }

    private BadRequestException invalid(String field) {
        return new BadRequestException("error.transport.filter.invalid", messageService.getMessage("error.transport.filter.invalid"),
                Map.of("invalidField", field));
    }

    /** Inexistent, deleted, of another firm or outside the portfolio: the same 404, never telling which. */
    private ResourceNotFoundException notFound() {
        return new ResourceNotFoundException("error.transport.document.not.found",
                messageService.getMessage("error.transport.document.not.found"));
    }
}
