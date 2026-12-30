package br.com.cshub.taxify.service.manualrectification;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.feature.FeatureKeys;
import br.com.cshub.taxify.domain.fiscaldocument.FiscalDocument;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import br.com.cshub.taxify.domain.fiscaldocument.Nfe;
import br.com.cshub.taxify.domain.fiscalrule.ProductFiscalRule;
import br.com.cshub.taxify.domain.fiscalrule.ProductRules;
import br.com.cshub.taxify.domain.manualrectification.ManualAction;
import br.com.cshub.taxify.domain.manualrectification.ManualFieldValue;
import br.com.cshub.taxify.domain.manualrectification.ManualRectification;
import br.com.cshub.taxify.domain.manualrectification.ManualRectificationEvent;
import br.com.cshub.taxify.domain.manualrectification.ManualRectificationField;
import br.com.cshub.taxify.domain.manualrectification.ManualRectificationState;
import br.com.cshub.taxify.domain.manualrectification.RectifiableField;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.Change;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.Conflict;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.ConflictDecision;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.ConflictsInput;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.Decision;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.Event;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.FieldState;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.ItemState;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.LastChange;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.NotEditable;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.Origin;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.SaveInput;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.State;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.UndoInput;
import br.com.cshub.taxify.enumerated.InvoiceAuditStatus;
import br.com.cshub.taxify.enumerated.Permission;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.BusinessException;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ForbiddenException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlDomParser;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlRectificationProperties;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.repository.FiscalDocumentRepository;
import br.com.cshub.taxify.repository.ManualRectificationEventRepository;
import br.com.cshub.taxify.repository.ManualRectificationFieldRepository;
import br.com.cshub.taxify.repository.ManualRectificationRepository;
import br.com.cshub.taxify.repository.ProductFiscalRuleRepository;
import br.com.cshub.taxify.service.FiscalXmlRectificationService;
import br.com.cshub.taxify.service.InvoiceAuditTrail;
import br.com.cshub.taxify.service.ItemXmlFields;
import br.com.cshub.taxify.service.feature.FeatureService;
import br.com.cshub.taxify.service.firmaccess.FirmAccess;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static br.com.cshub.taxify.integration.fiscalxml.FiscalXmlDom.first;
import static br.com.cshub.taxify.integration.fiscalxml.FiscalXmlDom.text;

/**
 * The manual rectification of a note (spec 2026-12-30-retificacao-unitaria-nota): the analyst corrects, item by item, the
 * fields of the product rule inside the note, with the reason. The corrected version is built by
 * {@link FiscalXmlRectificationService} - the same assembly as the rectification by rule, where the manual value wins field by
 * field (MR-RN-10) - so the list, the Fronteira, the assessment and the Domínio export read it with no change.
 *
 * <p>Every write locks the note first and checks the version of the manual state (MR-RN-30); the whole operation is one
 * transaction, all or nothing (any error leaves nothing written). Logs carry ids and counts only - never a value, a reason or
 * the number of the note.
 */
@Service
public class ManualRectificationService {

    private static final Logger log = LoggerFactory.getLogger(ManualRectificationService.class);

    static final String DISABLED = "error.fiscalXml.manualRectification.disabled";
    static final String NOTHING_TO_UNDO = "error.fiscalXml.manualRectification.nothing.to.undo";
    static final String NOT_ALLOWED = "error.fiscalXml.manualRectification.not.allowed";
    static final String REASON_REQUIRED = "error.fiscalXml.manualRectification.reason.required";
    static final String VALUE_INVALID = "error.fiscalXml.manualRectification.value.invalid";
    static final String NOT_WRITABLE = "error.fiscalXml.manualRectification.field.not.writable";
    static final String SAME_VALUE = "error.fiscalXml.manualRectification.same.value";
    static final String ITEM_NOT_FOUND = "error.fiscalXml.manualRectification.item.not.found";
    static final String VERSION_CONFLICT = "error.fiscalXml.manualRectification.version.conflict";
    static final String NO_CONFLICT = "error.fiscalXml.manualRectification.no.conflict";
    static final String RULE_FORBIDDEN = "error.fiscalXml.manualRectification.rule.forbidden";
    static final String NOT_FOUND = "error.entity.not.found";
    static final String BAD_REQUEST = "error.generic.bad.request";
    private static final int REASON_MIN = 10;
    private static final int REASON_MAX = 500;
    private static final int NAME_LIMIT = 150;
    private static final int HISTORY_MAX_SIZE = 200;
    private static final ZoneId RECIFE = ZoneId.of("America/Recife");

    private final ManualRectificationStore store;
    private final FiscalDocumentRepository documents;
    private final ManualRectificationRepository headers;
    private final ManualRectificationFieldRepository fields;
    private final ManualRectificationEventRepository events;
    private final ProductFiscalRuleRepository ruleRepository;
    private final ManualRuleApplier ruleApplier;
    private final FiscalXmlRectificationService rectification;
    private final FiscalXmlFileStorage fileStorage;
    private final InvoiceAuditTrail auditTrail;
    private final CurrentUserService currentUser;
    private final TenantAccessService tenantAccess;
    private final FeatureService features;
    private final FirmAccessService firmAccess;
    private final FiscalXmlRectificationProperties rectificationProperties;
    private final MessageService messages;
    private final Clock clock;

    public ManualRectificationService(ManualRectificationStore store, FiscalDocumentRepository documents,
                                      ManualRectificationRepository headers, ManualRectificationFieldRepository fields,
                                      ManualRectificationEventRepository events, ProductFiscalRuleRepository ruleRepository,
                                      ManualRuleApplier ruleApplier, FiscalXmlRectificationService rectification,
                                      FiscalXmlFileStorage fileStorage, InvoiceAuditTrail auditTrail, CurrentUserService currentUser,
                                      TenantAccessService tenantAccess, FeatureService features, FirmAccessService firmAccess,
                                      FiscalXmlRectificationProperties rectificationProperties, MessageService messages, Clock clock) {
        this.store = store;
        this.documents = documents;
        this.headers = headers;
        this.fields = fields;
        this.events = events;
        this.ruleRepository = ruleRepository;
        this.ruleApplier = ruleApplier;
        this.rectification = rectification;
        this.fileStorage = fileStorage;
        this.auditTrail = auditTrail;
        this.currentUser = currentUser;
        this.tenantAccess = tenantAccess;
        this.features = features;
        this.firmAccess = firmAccess;
        this.rectificationProperties = rectificationProperties;
        this.messages = messages;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- reads

    @Transactional(readOnly = true)
    public State state(UUID documentId) {
        FiscalDocument document = accessible(documentId);
        if (!features.isEnabledForCurrentUser(FeatureKeys.MANUAL_RECTIFICATION)) {
            // CT-24 / CT-28: off = the answer needs no file: the XML is not read
            return buildState(document, store.load(documentId), new Eligibility(NotEditable.DESLIGADA, null));
        }
        return buildState(document, store.load(documentId), eligibility(document));
    }

    /** MR-RN-31: the trail of the note, newest first. */
    @Transactional(readOnly = true)
    public Page<Event> history(UUID documentId, int page, int size) {
        accessible(documentId);
        int pageSize = size < 1 ? 50 : Math.min(size, HISTORY_MAX_SIZE);
        return events.findOfDocument(documentId, PageRequest.of(Math.max(page, 0), pageSize)).map(this::toEvent);
    }

    // ---------------------------------------------------------------- save

    /** MR-RN-02 to 08, 21, 28: applies the changes that came, all or nothing. */
    @Transactional
    public State save(UUID documentId, SaveInput input) {
        Write write = begin(documentId, input.versao(), input.motivo());
        List<Change> changes = changesOf(input);
        List<Integer> applyToRule = input.aplicarNaRegra() == null ? List.of() : input.aplicarNaRegra();
        if (!applyToRule.isEmpty() && !has(Permission.FISCAL_RULES_MANAGE)) {
            throw new ForbiddenException(RULE_FORBIDDEN, messages.getMessage(RULE_FORBIDDEN));
        }
        Map<Integer, Element> dets = write.detsByItem();
        validate(write, changes, dets);

        List<Applied> applied = new ArrayList<>();
        Map<Key, ManualRectificationField> byKey = write.activeByKey(fields);
        for (Change change : changes) {
            applied.add(applyChange(write, change, dets.get(change.numeroItem()), byKey.get(new Key(change.numeroItem(), change.campo()))));
        }
        flushFields(write);

        Set<Integer> ruleItems = new HashSet<>(applyToRule);
        for (Integer itemNumber : applyToRule) {
            applyToRule(write, itemNumber, applied, dets.get(itemNumber));
        }
        return finish(write, applied, ruleItems, ManualAction.CORRIGIDO);
    }

    /** MR-RN-27: undoes every manual field of the note. */
    @Transactional
    public State undo(UUID documentId, UndoInput input) {
        Write write = begin(documentId, input.versao(), input.motivo());
        List<ManualRectificationField> active = write.activeFields(fields);
        if (active.isEmpty()) {
            // nothing to undo: no empty event, no new version
            throw new BadRequestException(NOTHING_TO_UNDO, messages.getMessage(NOTHING_TO_UNDO));
        }
        List<Applied> applied = new ArrayList<>();
        for (ManualRectificationField field : active) {
            applied.add(undoField(write, field));
        }
        flushFields(write);
        return finish(write, applied, Set.of(), ManualAction.DESFEITO);
    }

    /** MR-RN-24: for each field in conflict, keep the manual value or use the rule. */
    @Transactional
    public State resolveConflicts(UUID documentId, ConflictsInput input) {
        Write write = begin(documentId, input.versao(), input.motivo());
        List<ConflictDecision> decisions = input.decisoes() == null ? List.of() : input.decisoes();
        if (decisions.isEmpty() || decisions.stream().anyMatch(decision -> decision.numeroItem() == null || decision.campo() == null
                || decision.decisao() == null) || distinct(decisions.stream().map(d -> new Key(d.numeroItem(), d.campo())).toList())) {
            throw badRequest();
        }
        Map<Key, ManualRectificationField> byKey = write.activeByKey(fields);
        ProductRules rules = write.rules(ruleRepository);
        List<Applied> applied = new ArrayList<>();
        boolean usesRule = false;
        for (ConflictDecision decision : decisions) {
            ManualRectificationField field = byKey.get(new Key(decision.numeroItem(), decision.campo()));
            Optional<ProductFiscalRule> rule = field == null ? Optional.empty() : rules.find(field.getProductCode(), write.supplier());
            if (field == null || rule.isEmpty() || !field.toValue().conflictsWith(rule.get(), write.idDest())) {
                throw conflict(NO_CONFLICT, Map.of("numeroItem", decision.numeroItem(), "campo", decision.campo()));
            }
            if (decision.decisao() == Decision.MANTER_MANUAL) {
                field.acknowledge(rule.get().getId(), ManualFieldValue.ruleChangedAt(rule.get()));
                applied.add(new Applied(ManualAction.CONFLITO_MANTIDO, field, field.getManualValue(), field.getManualValue(),
                        decision.campo().valueOf(rule.get(), write.idDest())));
            } else {
                usesRule = true;
                applied.add(undoField(write, field).as(ManualAction.CONFLITO_REGRA, decision.campo().valueOf(rule.get(), write.idDest())));
            }
        }
        flushFields(write);
        return finish(write, applied, Set.of(), ManualAction.CONFLITO_MANTIDO, usesRule);
    }

    // ---------------------------------------------------------------- the write prelude

    /** The state of a write in progress: the note, its original XML, the manual state read under the lock and the user. */
    private final class Write {
        final GoodsInvoice document;
        final Document original;
        final ManualRectificationState manual;
        final String reason;
        final User user;
        final String userName;
        final LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        private ProductRules rules;
        private Map<Integer, Element> dets;
        private List<ManualRectificationField> active;
        private VersionInEffect before;

        Write(GoodsInvoice document, Document original, ManualRectificationState manual, String reason, User user) {
            this.document = document;
            this.original = original;
            this.manual = manual;
            this.reason = reason;
            this.user = user;
            this.userName = nameOf(user);
        }

        UUID id() {
            return document.getId();
        }

        UUID companyId() {
            return document.getCompany().getId();
        }

        String supplier() {
            return ProductRules.supplierOf(document);
        }

        String idDest() {
            return text(first(original, "ide"), "idDest");
        }

        Map<Integer, Element> detsByItem() {
            if (dets == null) {
                dets = ManualRectificationService.detsByItem(original);
            }
            return dets;
        }

        ProductRules rules(ProductFiscalRuleRepository repository) {
            if (rules == null) {
                rules = ProductRules.of(repository.findByCompany_IdAndDeletedIsFalse(companyId()));
            }
            return rules;
        }

        List<ManualRectificationField> activeFields(ManualRectificationFieldRepository repository) {
            if (active == null) {
                active = repository.findOfDocument(id());
            }
            return active;
        }

        Map<Key, ManualRectificationField> activeByKey(ManualRectificationFieldRepository repository) {
            Map<Key, ManualRectificationField> map = new LinkedHashMap<>();
            activeFields(repository).forEach(field -> map.put(new Key(field.getItemNumber(), field.getField()), field));
            return map;
        }

        /** The version in effect before the operation, read once (MR-RN-07: "valor efetivo atual"). */
        VersionInEffect before() {
            if (before == null) {
                before = versionInEffect(document, original);
            }
            return before;
        }
    }

    private Write begin(UUID documentId, Long version, String reason) {
        if (!features.isEnabledForCurrentUser(FeatureKeys.MANUAL_RECTIFICATION)) {
            throw new ResourceNotFoundException(DISABLED, messages.getMessage(DISABLED));
        }
        // MR-RN-30: the lock of the note before any other read of it - only of a note of the user's own firm, so a note of another
        // firm is never held (it is then "not found" below)
        store.lock(documentId, tenantAccess.getCurrentAccountingFirmId().orElse(null));
        FiscalDocument document = accessible(documentId);
        Eligibility eligibility = eligibility(document);
        if (eligibility.reason() != null) {
            Map<String, Object> extras = new LinkedHashMap<>();
            extras.put("motivo", eligibility.reason().name());
            throw new ConflictException(NOT_ALLOWED, messages.getMessage(NOT_ALLOWED), extras);
        }
        String cleanReason = reason(reason);
        if (version == null) {
            throw badRequest();
        }
        ManualRectificationState manual = store.load(documentId);
        if (manual.version() != version) {
            throw versionConflict(documentId, manual.version());
        }
        return new Write((GoodsInvoice) document, eligibility.original(), manual, cleanReason, currentUser.getCurrentUser().orElse(null));
    }

    /** MR-RN-08: stripped, no control characters (a line break stays), 10 to 500 characters. */
    private String reason(String informed) {
        String text = informed == null ? "" : informed.strip();
        boolean control = text.chars().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\r');
        if (control || text.length() < REASON_MIN || text.length() > REASON_MAX) {
            throw new BadRequestException(REASON_REQUIRED, messages.getMessage(REASON_REQUIRED));
        }
        return text;
    }

    // ---------------------------------------------------------------- validation of a save

    private List<Change> changesOf(SaveInput input) {
        List<Change> changes = input.alteracoes() == null ? List.of() : input.alteracoes();
        boolean incomplete = changes.isEmpty() || changes.stream().anyMatch(change -> change == null
                || change.numeroItem() == null || change.campo() == null);
        if (incomplete || distinct(changes.stream().map(change -> new Key(change.numeroItem(), change.campo())).toList())) {
            throw badRequest();
        }
        return changes;
    }

    private static boolean distinct(List<Key> keys) {
        return new HashSet<>(keys).size() != keys.size();
    }

    private void validate(Write write, List<Change> changes, Map<Integer, Element> dets) {
        for (Change change : changes) {
            Element det = dets.get(change.numeroItem());
            if (det == null) {
                throw new ResourceNotFoundException(ITEM_NOT_FOUND, messages.getMessage(ITEM_NOT_FOUND), extras(change));
            }
            RectifiableField field = change.campo();
            if (!field.manuallyEditable()) {
                throw notWritable(change, List.of());
            }
            if (change.valor() == null) {
                if (write.activeByKey(fields).get(new Key(change.numeroItem(), field)) == null) {
                    throw new BadRequestException(SAME_VALUE, messages.getMessage(SAME_VALUE), extras(change));
                }
                continue;
            }
            validateValue(write, change, det);
        }
    }

    private void validateValue(Write write, Change change, Element det) {
        RectifiableField field = change.campo();
        ItemXmlFields.Writability writability = ItemXmlFields.writability(det, field);
        if (ItemXmlFields.locate(det, field) == null) {
            throw notWritable(change, writability.options());
        }
        String value = change.valor().strip();
        boolean issued = value.equals(ItemXmlFields.valueOf(det, field));
        // holding the value the supplier issued (MR-RN-07) is always allowed: the entry-CFOP digit only binds a value that changes
        if (!field.accepts(value) || (!issued && !operationAgrees(field, value, write.idDest()))) {
            throw new BadRequestException(VALUE_INVALID, messages.getMessage(VALUE_INVALID, field.label(), String.valueOf(change.numeroItem())),
                    extras(change));
        }
        if (!ItemXmlFields.acceptsValue(det, field, value)) {
            throw notWritable(change, writability.options());
        }
        if (value.equals(write.before().valueOf(change.numeroItem(), field))) {
            throw new BadRequestException(SAME_VALUE, messages.getMessage(SAME_VALUE, field.label(), String.valueOf(change.numeroItem())),
                    extras(change));
        }
    }

    /** MR-RN-06: the first digit of the entry CFOP is the one of the operation of the note (1 internal, 2 interstate, 3 abroad). */
    private static boolean operationAgrees(RectifiableField field, String value, String idDest) {
        if (field != RectifiableField.CFOP) {
            return true;
        }
        String destination = idDest == null ? "" : idDest.strip();
        char first = value.charAt(0);
        if (destination.length() == 1 && destination.charAt(0) >= '1' && destination.charAt(0) <= '3') {
            return first == destination.charAt(0);
        }
        return first >= '1' && first <= '3';
    }

    private BusinessException notWritable(Change change, List<String> options) {
        Map<String, Object> extras = extras(change);
        extras.put("opcoes", options);
        return new BadRequestException(NOT_WRITABLE, messages.getMessage(NOT_WRITABLE, change.campo().label(),
                String.valueOf(change.numeroItem())), extras);
    }

    private static Map<String, Object> extras(Change change) {
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("numeroItem", change.numeroItem());
        extras.put("campo", change.campo());
        return extras;
    }

    // ---------------------------------------------------------------- applying one field

    /** What one field went through in an operation - the line of the trail and of the audit note. */
    private record Applied(ManualAction action, ManualRectificationField field, String valueBefore, String valueAfter, String ruleValue) {

        Applied as(ManualAction other, String rule) {
            return new Applied(other, field, valueBefore, valueAfter, rule);
        }
    }

    private Applied applyChange(Write write, Change change, Element det, ManualRectificationField existing) {
        RectifiableField field = change.campo();
        if (change.valor() == null) {
            return undoField(write, existing);
        }
        String value = change.valor().strip();
        String before = write.before().valueOf(change.numeroItem(), field);
        ManualRectificationField row = existing;
        ManualAction action = ManualAction.ALTERADO;
        if (row == null) {
            action = ManualAction.CORRIGIDO;
            row = new ManualRectificationField(write.id(), write.companyId(), change.numeroItem(), text(first(det, "prod"), "cProd"),
                    field, ItemXmlFields.valueOf(det, field));
        }
        Optional<ProductFiscalRule> rule = write.rules(ruleRepository).find(row.getProductCode(), write.supplier());
        row.setManualValue(value);
        row.setReason(write.reason);
        row.setModifiedByName(write.userName);
        row.acknowledge(rule.map(ProductFiscalRule::getId).orElse(null), rule.map(ManualFieldValue::ruleChangedAt).orElse(null));
        fields.save(row);
        return new Applied(action, row, before, value, field.valueOf(rule.orElse(null), write.idDest()));
    }

    private Applied undoField(Write write, ManualRectificationField field) {
        Optional<ProductFiscalRule> rule = write.rules(ruleRepository).find(field.getProductCode(), write.supplier());
        Applied applied = new Applied(ManualAction.DESFEITO, field, field.getManualValue(), null,
                field.getField().valueOf(rule.orElse(null), write.idDest()));
        fields.delete(field);
        return applied;
    }

    /** The second barrier of MR-RN-30: the unique key of (note, item, field); under the lock of the note it should not trip. */
    private void flushFields(Write write) {
        try {
            fields.flush();
        } catch (DataIntegrityViolationException e) {
            throw versionConflict(write.id(), write.manual.version());
        }
    }

    /** MR-RN-28: the fields corrected now go to the rule of the supplier; every manual field of the item is "acknowledged" against it. */
    private void applyToRule(Write write, Integer itemNumber, List<Applied> applied, Element det) {
        if (det == null) {
            throw new ResourceNotFoundException(ITEM_NOT_FOUND, messages.getMessage(ITEM_NOT_FOUND), new LinkedHashMap<String, Object>(Map.of("numeroItem", itemNumber)));
        }
        Map<RectifiableField, String> changed = new EnumMap<>(RectifiableField.class);
        applied.stream().filter(item -> item.field().getItemNumber() == itemNumber && item.valueAfter() != null
                        && item.action() != ManualAction.DESFEITO)
                .forEach(item -> changed.put(item.field().getField(), item.valueAfter()));
        if (changed.isEmpty()) {
            throw badRequest();
        }
        // read again (the query flushes this operation first): the fields written now are in it, the undone ones are not
        List<ManualRectificationField> current = fields.findOfDocument(write.id()).stream()
                .filter(field -> field.getItemNumber() == itemNumber).toList();
        String cfop = current.stream().filter(field -> field.getField() == RectifiableField.CFOP)
                .map(ManualRectificationField::getManualValue).findFirst().orElse(null);
        String supplier = write.supplier() == null ? null : write.supplier().replaceAll("\\D", "");
        String observation = "Criada a partir da retificação manual da NF %s/%s em %s".formatted(write.document.getNumber(),
                write.document.getSeries(), LocalDate.now(clock.withZone(RECIFE)).format(DateTimeFormatter.ofPattern("dd/MM/yyyy")));
        ProductFiscalRule saved = ruleApplier.apply(write.companyId(), itemNumber, text(first(det, "prod"), "cProd"),
                text(first(det, "prod"), "xProd"), supplier, changed, cfop, observation);
        current.forEach(field -> field.acknowledge(saved.getId(), ManualFieldValue.ruleChangedAt(saved)));
    }

    // ---------------------------------------------------------------- the end of a write

    private State finish(Write write, List<Applied> applied, Set<Integer> ruleItems, ManualAction kind) {
        return finish(write, applied, ruleItems, kind, true);
    }

    private State finish(Write write, List<Applied> applied, Set<Integer> ruleItems, ManualAction kind, boolean reassemble) {
        UUID documentId = write.id();
        ManualRectification header = headers.findById(documentId).orElseGet(() -> headers.save(new ManualRectification(documentId, write.companyId())));
        header.nextVersion(write.user == null ? null : write.user.getId().toString(), write.userName, write.now);
        headers.flush();

        if (reassemble) {
            rectification.reassembleAfterManualChange(documentId);
        }
        VersionInEffect after = versionInEffect(write.document, write.original);
        List<ManualRectificationEvent> trail = new ArrayList<>();
        List<String> audit = new ArrayList<>();
        for (Applied item : applied) {
            String valueAfter = item.valueAfter() != null ? item.valueAfter() : after.valueOf(item.field().getItemNumber(), item.field().getField());
            trail.add(new ManualRectificationEvent(documentId, write.companyId(), item.field().getItemNumber(), item.field().getProductCode(),
                    item.field().getField(), item.action(), item.field().getIssuedValue(), item.valueBefore(), valueAfter, item.ruleValue(),
                    write.reason, ruleItems.contains(item.field().getItemNumber()) && item.action() != ManualAction.DESFEITO,
                    write.user == null ? null : write.user.getId(), write.userName, write.now));
            audit.add("Item %s: %s %s -> %s".formatted(item.field().getProductCode(), item.field().getField().correctionLabel(),
                    item.valueBefore(), valueAfter));
        }
        events.saveAll(trail);
        boolean onlyUndo = applied.stream().allMatch(item -> item.action() == ManualAction.DESFEITO);
        auditTrail.record(write.document.getCompany(), write.document.accessKeyOrId(),
                onlyUndo ? InvoiceAuditStatus.MANUAL_RECTIFICATION_REVERTED : InvoiceAuditStatus.MANUALLY_RECTIFIED,
                "Retificacao manual: " + String.join("; ", audit) + ". Motivo: " + write.reason);
        log.info("manual-rectification action={} company={} document={} fields={} ruleUpdated={} version={}",
                kind == ManualAction.CORRIGIDO ? "SAVE" : kind == ManualAction.DESFEITO ? "UNDO" : "CONFLICT",
                write.companyId(), documentId, applied.size(), ruleItems.size(), header.getVersion());
        return buildState(write.document, store.load(documentId), new Eligibility(null, write.original));
    }

    // ---------------------------------------------------------------- the state of a note

    /** Whether the note can be corrected, and its original XML (null when it cannot be read). */
    private record Eligibility(NotEditable reason, Document original) {
    }

    private Eligibility eligibility(FiscalDocument document) {
        if (document.isCanceled()) {
            return new Eligibility(NotEditable.CANCELADA, null);
        }
        if (document.isOwnIssue()) {
            return new Eligibility(NotEditable.PROPRIA, null);
        }
        if (!(document instanceof Nfe)) {
            // only the NF-e (MR-RN-03): an NFC-e or CT-e is not corrected by hand
            return new Eligibility(NotEditable.NAO_NFE, null);
        }
        Document original;
        try {
            original = FiscalXmlDomParser.parse(fileStorage.read(document.getXmlFilePath()));
        } catch (Exception e) {
            return new Eligibility(NotEditable.SEM_XML, null);
        }
        if (first(original, "infNFe") == null) {
            return new Eligibility(NotEditable.NAO_NFE, null);
        }
        return new Eligibility(null, original);
    }

    private State buildState(FiscalDocument document, ManualRectificationState manual, Eligibility eligibility) {
        NotEditable notEditable = notEditable(eligibility);
        boolean rectified = document instanceof GoodsInvoice goods && goods.getRectifiedFilePath() != null;
        List<ItemState> items = List.of();
        int conflicts = 0;
        if (eligibility.original() != null && document instanceof GoodsInvoice goods) {
            ItemsView view = itemsView(goods, eligibility.original(), manual);
            items = view.items();
            conflicts = view.conflicts();
        }
        LastChange last = manual.all().stream().map(value -> new LastChange(value.userName(), seconds(value.changedAt()), value.reason()))
                .filter(change -> change.em() != null).max(java.util.Comparator.comparing(LastChange::em)).orElse(null);
        return new State(document.getId(), manual.version(), notEditable == null, notEditable, has(Permission.FISCAL_RULES_MANAGE),
                rectificationProperties.getLookbackDays(), rectified, manual.hasActiveFields(), conflicts, last, items);
    }

    /** MR-RN-16 / 3: why the screen cannot edit now - the feature first, then the note, the firm and the user. */
    private NotEditable notEditable(Eligibility eligibility) {
        if (!features.isEnabledForCurrentUser(FeatureKeys.MANUAL_RECTIFICATION)) {
            return NotEditable.DESLIGADA;
        }
        if (eligibility.reason() != null) {
            return eligibility.reason();
        }
        if (firmAccess.currentAccess().map(FirmAccess::readOnly).orElse(false)) {
            return NotEditable.BLOQUEADO;
        }
        return has(Permission.INVOICES_RECTIFY) ? null : NotEditable.SEM_PERMISSAO;
    }

    private record ItemsView(List<ItemState> items, int conflicts) {
    }

    private ItemsView itemsView(GoodsInvoice document, Document original, ManualRectificationState manual) {
        ProductRules rules = ProductRules.of(ruleRepository.findByCompany_IdAndDeletedIsFalse(document.getCompany().getId()));
        String supplier = ProductRules.supplierOf(document);
        String idDest = text(first(original, "ide"), "idDest");
        VersionInEffect inEffect = versionInEffect(document, original);
        List<ItemState> items = new ArrayList<>();
        int conflicts = 0;
        for (Map.Entry<Integer, Element> entry : detsByItem(original).entrySet()) {
            Element det = entry.getValue();
            Element prod = first(det, "prod");
            String code = text(prod, "cProd");
            Optional<ProductFiscalRule> rule = rules.find(code, supplier);
            Map<RectifiableField, ManualFieldValue> manualOfItem = manual.ofItem(entry.getKey());
            List<FieldState> states = new ArrayList<>();
            for (RectifiableField field : RectifiableField.values()) {
                FieldState state = fieldState(field, det, entry.getKey(), rule.orElse(null), idDest, manualOfItem.get(field), inEffect);
                conflicts += state.conflito() == null ? 0 : 1;
                states.add(state);
            }
            items.add(new ItemState(entry.getKey(), code, text(prod, "xProd"), rule.map(ProductFiscalRule::getId).orElse(null),
                    rule.map(found -> found.getSupplierDocument() == null || found.getSupplierDocument().isBlank() ? "GERAL" : "FORNECEDOR")
                            .orElse(null), states));
        }
        log.debug("manual-rectification.conflict-check document={} conflicts={}", document.getId(), conflicts);
        return new ItemsView(items, conflicts);
    }

    private FieldState fieldState(RectifiableField field, Element det, int itemNumber, ProductFiscalRule rule, String idDest,
                                  ManualFieldValue manual, VersionInEffect inEffect) {
        String issued = ItemXmlFields.valueOf(det, field);
        String ruleValue = field.valueOf(rule, idDest);
        String effective = manual != null ? manual.value() : inEffect.valueOf(itemNumber, field);
        Origin origin = manual != null ? Origin.MANUAL : effective != null && !Objects.equals(effective, issued) ? Origin.REGRA : Origin.EMITIDO;
        boolean overrides = manual != null && ruleValue != null && !ruleValue.equals(manual.value().strip());
        Conflict conflict = manual != null && rule != null && manual.conflictsWith(rule, idDest)
                ? new Conflict(ruleValue, lastChange(rule)) : null;
        boolean editable = false;
        String reason = null;
        List<String> options = List.of();
        if (!field.manuallyEditable()) {
            reason = messages.getMessage(field.phaseReason().messageKey());
        } else {
            ItemXmlFields.Writability writability = ItemXmlFields.writability(det, field);
            editable = writability.writable();
            options = writability.options();
            if (!editable) {
                reason = messages.getMessage(writability.reason().messageKey(), writability.reason().args());
            }
        }
        return new FieldState(field, field.label(), issued, ruleValue, manual == null ? null : manual.value(), effective, origin, overrides,
                conflict, editable, reason, options, manual == null ? null : manual.userName(), manual == null ? null : seconds(manual.changedAt()),
                manual == null ? null : manual.reason());
    }

    private static LocalDateTime lastChange(ProductFiscalRule rule) {
        return rule.getLastModifiedDate() != null ? rule.getLastModifiedDate() : rule.getCreatedDate();
    }

    // ---------------------------------------------------------------- the version in effect

    /** The values of the version of the note in effect: the rectified file when there is one, else the original. */
    private VersionInEffect versionInEffect(GoodsInvoice document, Document original) {
        String path = document.getRectifiedFilePath();
        if (path != null) {
            try {
                return new VersionInEffect(detsByItem(FiscalXmlDomParser.parse(fileStorage.read(path))));
            } catch (Exception e) {
                log.info("manual-rectification.rectified-unreadable document={} cause={}", document.getId(), e.getClass().getSimpleName());
            }
        }
        return new VersionInEffect(detsByItem(original));
    }

    private record VersionInEffect(Map<Integer, Element> dets) {

        String valueOf(int itemNumber, RectifiableField field) {
            Element det = dets.get(itemNumber);
            return det == null ? null : ItemXmlFields.valueOf(det, field);
        }
    }

    /** The {@code det} of each item by its {@code nItem}, in the order of the note. */
    private static Map<Integer, Element> detsByItem(Document dom) {
        Map<Integer, Element> dets = new LinkedHashMap<>();
        Element infNFe = first(dom, "infNFe");
        NodeList nodes = infNFe == null ? null : infNFe.getElementsByTagNameNS("*", "det");
        for (int i = 0; nodes != null && i < nodes.getLength(); i++) {
            if (nodes.item(i) instanceof Element det) {
                try {
                    dets.put(Integer.parseInt(det.getAttribute("nItem").strip()), det);
                } catch (NumberFormatException e) {
                    // an item without a number cannot be addressed
                }
            }
        }
        return dets;
    }

    // ---------------------------------------------------------------- helpers

    private Event toEvent(ManualRectificationEvent event) {
        return new Event(event.getId(), event.getAction().name(), event.getItemNumber(), event.getProductCode(), event.getField().name(),
                event.getField().label(), event.getIssuedValue(), event.getBeforeValue(), event.getAfterValue(), event.getRuleValue(),
                event.getReason(), event.isRuleUpdated(), event.getUserName(), event.getCreatedAt());
    }

    /** The note when it exists, is of the user's firm and (for a FISCAL) in the portfolio; anything else is the same 404 (MR-RN-01). */
    private FiscalDocument accessible(UUID documentId) {
        FiscalDocument document = documents.findXmlDocument(documentId).orElseThrow(this::notFound);
        Company company = document.getCompany();
        if (!tenantAccess.isSameFirm(company.getAccountingFirm().getId()) || !tenantAccess.canAccessCompany(company.getId())) {
            throw notFound();
        }
        return document;
    }

    private ResourceNotFoundException notFound() {
        return new ResourceNotFoundException(NOT_FOUND, messages.getMessage(NOT_FOUND));
    }

    /** The instants of the screen go out in whole seconds, as the examples of the spec. */
    private static LocalDateTime seconds(LocalDateTime instant) {
        return instant == null ? null : instant.truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    }

    private boolean has(Permission permission) {
        return currentUser.getCurrentUser().map(user -> user.getPermissions().contains(permission)).orElse(false);
    }

    private BadRequestException badRequest() {
        return new BadRequestException(BAD_REQUEST, messages.getMessage(BAD_REQUEST));
    }

    private ConflictException conflict(String code, Map<String, Object> extras) {
        return new ConflictException(code, messages.getMessage(code), new LinkedHashMap<>(extras));
    }

    private ConflictException versionConflict(UUID documentId, long current) {
        log.info("manual-rectification.version-conflict document={}", documentId);
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("versaoAtual", current);
        return new ConflictException(VERSION_CONFLICT, messages.getMessage(VERSION_CONFLICT), extras);
    }

    private static String nameOf(User user) {
        String name = user == null || user.getName() == null || user.getName().isBlank() ? "sistema" : user.getName().strip();
        return name.length() > NAME_LIMIT ? name.substring(0, NAME_LIMIT) : name;
    }

    /** The target of a field: an item of the note and the field. */
    private record Key(Integer itemNumber, RectifiableField field) {
    }
}
