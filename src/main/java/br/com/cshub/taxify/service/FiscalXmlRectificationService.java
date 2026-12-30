package br.com.cshub.taxify.service;

import br.com.cshub.taxify.service.fiscalcheck.EffectiveCfops;
import br.com.cshub.taxify.service.fiscalcheck.OperationCfops;
import br.com.cshub.taxify.domain.fiscalrule.ProductRules;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.domain.fiscalrule.ProductFiscalRule;
import br.com.cshub.taxify.domain.invoice.InvoiceAuditLog;
import br.com.cshub.taxify.domain.fiscaldocument.FiscalDocument;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import br.com.cshub.taxify.domain.manualrectification.ManualFieldValue;
import br.com.cshub.taxify.domain.manualrectification.ManualRectificationState;
import br.com.cshub.taxify.domain.manualrectification.RectifiableField;
import br.com.cshub.taxify.dto.fiscalrule.FiscalXmlRectificationResultDTO;
import br.com.cshub.taxify.enumerated.InvoiceAuditStatus;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.exception.SiegIntegrationException;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlDomParser;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.repository.FiscalDocumentRepository;
import br.com.cshub.taxify.repository.InvoiceAuditLogRepository;
import br.com.cshub.taxify.repository.ProductFiscalRuleRepository;
import br.com.cshub.taxify.service.manualrectification.ManualRectificationStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.xml.XMLConstants;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static br.com.cshub.taxify.integration.fiscalxml.FiscalXmlDom.first;
import static br.com.cshub.taxify.integration.fiscalxml.FiscalXmlDom.text;

/**
 * Rewrites one already-downloaded NFe's CFOP (and NCM, when the rule pins one) to what
 * {@link ProductFiscalRule} says is correct for each product - plus, when the rule has a
 * tax classification, the tax codes that can be swapped without changing the XML's shape
 * ({@link TaxCodeRectifier}; rates and values never) - and writes the result as a
 * brand-new file next to the original - the original is never touched.
 *
 * <p>IMPORTANT: this only edits the XML content. It does NOT re-sign the note - NFe's
 * digital signature covers {@code infNFe} byte-for-byte, so any edit invalidates the
 * original signature. A comment is added to the rectified file saying so; actually
 * re-signing (or getting the correction accepted) has to happen at the issuing system
 * with a valid certificate - that's the "confirm in practice" gap flagged earlier.
 *
 * <p>Every time a rectification actually changes something, an {@link InvoiceAuditLog}
 * row is written ({@link InvoiceAuditStatus#RECTIFIED}) - {@code user} is only set when
 * called from an authenticated request (see {@link CurrentUserService}); a background
 * trigger with no security context still logs the event, just without a user attached.
 * {@link GoodsInvoice#setRectifiedFilePath} is also updated to point at the new
 * file, so consumers (e.g. the export endpoint) know to serve the corrected version
 * instead of the original without having to scan the filesystem for it.
 *
 * <p>The original file is never modified, so re-running this against an unchanged rule
 * set would otherwise find the exact same divergence forever and write a new file/log
 * on every call - {@link FiscalXmlRectificationScheduler} in particular would do this
 * every run. To avoid that, a rectification is skipped (no file, no log) when the most
 * recent {@code RECTIFIED} log for this note already lists the exact same corrections;
 * a real change (a rule was added/edited) still gets rectified and logged normally.
 *
 * <p><b>Manual corrections</b> (spec 2026-12-30-retificacao-unitaria-nota). Every assembly - the button, the scheduled
 * routine, the listener of the rule and the manual rectification itself - locks the note first (MR-RN-30), reads its manual
 * state and builds the version from the <em>original</em> file: per item the rules first, skipping the fields that have a
 * manual correction, then the manual values on top (MR-RN-10). A rule can therefore never undo a manual correction
 * (MR-RN-15), and this holds with the feature switched off (MR-RN-16): turning it off only closes the write routes. A note
 * that never had a manual correction takes none of the new paths but the lock and one read of its (absent) header.
 */
@Service
public class FiscalXmlRectificationService {

    private static final int NOTES_MAX_LENGTH = 500;
    /** First parser version whose item columns hold every tax code the rectifier touches (IPI CST came in 3). */
    private static final int ITEM_COLUMNS_VERSION = 3;
    private static final ZoneId RECIFE = ZoneId.of("America/Recife");
    static final String MANUAL_SUFFIX = " (manual)";

    private final FiscalDocumentRepository documentRepository;
    private final ProductFiscalRuleRepository ruleRepository;
    private final InvoiceAuditLogRepository auditLogRepository;
    private final InvoiceAuditTrail auditTrail;
    private final FiscalXmlFileStorage fileStorage;
    private final MessageService messageService;
    private final TenantAccessService tenantAccessService;
    private final ManualRectificationStore manualStore;

    /** Without the manual side (the tests of the rectification by rule): behaves as it did before the feature. */
    public FiscalXmlRectificationService(FiscalDocumentRepository documentRepository, ProductFiscalRuleRepository ruleRepository,
                                          InvoiceAuditLogRepository auditLogRepository, FiscalXmlFileStorage fileStorage,
                                          MessageService messageService, TenantAccessService tenantAccessService,
                                          InvoiceAuditTrail auditTrail) {
        this(documentRepository, ruleRepository, auditLogRepository, fileStorage, messageService, tenantAccessService, auditTrail,
                ManualRectificationStore.NONE);
    }

    @Autowired
    public FiscalXmlRectificationService(FiscalDocumentRepository documentRepository, ProductFiscalRuleRepository ruleRepository,
                                          InvoiceAuditLogRepository auditLogRepository, FiscalXmlFileStorage fileStorage,
                                          MessageService messageService, TenantAccessService tenantAccessService,
                                          InvoiceAuditTrail auditTrail, ManualRectificationStore manualStore) {
        this.auditTrail = auditTrail;
        this.documentRepository = documentRepository;
        this.ruleRepository = ruleRepository;
        this.auditLogRepository = auditLogRepository;
        this.fileStorage = fileStorage;
        this.messageService = messageService;
        this.tenantAccessService = tenantAccessService;
        this.manualStore = manualStore;
    }

    /**
     * The audit clock (Spring Data's CurrentDateTimeProvider: the JVM's default zone, UTC in the container). The check
     * time is compared with the rules' createdDate/lastModifiedDate (ProductRuleCheck.rectifiedUnder, the scheduler),
     * so it must be stamped by the same clock - Recife's would make a rule edited just before look newer for ~3 h.
     */
    private Clock clock; // null = the JVM default zone, read at each use (same as the auditing)

    private LocalDateTime auditNow() {
        return clock == null ? LocalDateTime.now() : LocalDateTime.now(clock);
    }

    /** The comment of the file with manual corrections is stamped in Recife (MR-RN-12). */
    private LocalDateTime recifeNow() {
        return (clock == null ? LocalDateTime.now(RECIFE) : LocalDateTime.now(clock.withZone(RECIFE))).truncatedTo(ChronoUnit.SECONDS);
    }

    /** Only for tests: swaps the audit clock. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    /** The button, the routine and the listener of the rule: the version is assembled, and logged as {@code RECTIFIED} when it changed. */
    @Transactional
    public FiscalXmlRectificationResultDTO rectify(UUID documentId) {
        return assemble(documentId, true);
    }

    /**
     * The manual rectification (spec MR-RN-10, 32): the same assembly, but the trail of the operation is its own
     * ({@code MANUALLY_RECTIFIED}), so {@code RECTIFIED} - what the idempotency of a note without manual state reads - is left alone.
     * The caller already holds the lock of the note and has written the manual state in this transaction.
     */
    @Transactional
    public FiscalXmlRectificationResultDTO reassembleAfterManualChange(UUID documentId) {
        return assemble(documentId, false);
    }

    private FiscalXmlRectificationResultDTO assemble(UUID documentId, boolean logRule) {
        // MR-RN-30: the lock before any read of the note - what is read after it is what the last writer committed. Only when the manual
        // side takes part (feature on, or a manual state exists): with the feature off the assembly is the one of before it.
        boolean manualSide = !logRule || manualStore.engaged(documentId);
        if (manualSide) {
            manualStore.lock(documentId, tenantAccessService.getCurrentAccountingFirmId().orElse(null));
        }
        // NF-e, NFC-e and CT-e (the notes screen); an NFS-e id is "not found" (FD-RN-17)
        FiscalDocument found = documentRepository.findXmlDocument(documentId)
                .orElseThrow(() -> new ResourceNotFoundException("error.entity.not.found", messageService.getMessage("error.entity.not.found")));
        tenantAccessService.assertCompanyAccess(found.getCompany());
        if (found.isCanceled()) {
            throw new BadRequestException("error.fiscalXml.rectification.canceled", messageService.getMessage("error.fiscalXml.rectification.canceled"));
        }
        if (found.isOwnIssue()) {
            // An authorized note the company issued can't be rewritten - that's a carta de correção.
            throw new BadRequestException("error.fiscalXml.rectification.own.issue", messageService.getMessage("error.fiscalXml.rectification.own.issue"));
        }

        if (!(found instanceof GoodsInvoice document)) {
            throw new BadRequestException("error.fiscalXml.rectification.not.nfe", messageService.getMessage("error.fiscalXml.rectification.not.nfe"));
        }

        ManualRectificationState manual = manualSide ? manualStore.load(documentId) : ManualRectificationState.none();
        // Only reads the XML (from S3) when the stored items show something a rule would change - or the note has a
        // manual state (its corrections are not in the stored columns).
        ProductRules rules = ProductRules.of(ruleRepository.findByCompany_IdAndDeletedIsFalse(document.getCompany().getId()));
        Document dom = null;
        Corrections corrections = Corrections.NONE;
        if (manual.exists() || mayNeedCorrection(document, rules)) {
            dom = parse(readOriginal(document.getXmlFilePath()));
            Element infNFe = first(dom, "infNFe");
            if (infNFe == null) {
                throw new BadRequestException("error.fiscalXml.rectification.not.nfe", messageService.getMessage("error.fiscalXml.rectification.not.nfe"));
            }
            corrections = applyRulesAndManual(infNFe, document, rules, manual);
        }

        String rectifiedPath = null;
        List<String> all = corrections.all();
        if (!all.isEmpty()) {
            String externalInvoiceKey = document.accessKeyOrId();
            String notes = buildNotes(all);
            String fingerprint = fingerprint(all);

            // Same corrections already logged AND still in effect: nothing to do. When the rectified
            // version was dropped meanwhile (rule removed, then added back), generate it again.
            boolean sameAsLast = manual.exists() ? fingerprint.equals(manual.fingerprint()) : alreadyLogged(externalInvoiceKey, notes);
            boolean unchanged = sameAsLast && document.getRectifiedFilePath() != null;
            if (!unchanged) {
                markAsRectified(dom, corrections);
                byte[] rectifiedBytes = serialize(dom);
                rectifiedPath = fileStorage.storeRectified(document.getCompany().getId(), document.getAccessKey(), rectifiedBytes);
                document.setRectifiedFilePath(rectifiedPath);
                if (logRule) {
                    logRectification(document, externalInvoiceKey, notes);
                }
            }
            if (manual.exists()) {
                manualStore.recordFingerprint(documentId, fingerprint);
            }
        } else {
            if (document.getRectifiedFilePath() != null) {
                // No rule diverges any more (the rule was removed or now matches the note): exports go back
                // to the original. The rectified file stays in storage as history; only the pointer is dropped.
                document.setRectifiedFilePath(null);
                String externalInvoiceKey = document.accessKeyOrId();
                auditTrail.record(document.getCompany(), externalInvoiceKey, InvoiceAuditStatus.RECTIFICATION_REVERTED, null);
            }
            if (manual.exists()) {
                manualStore.recordFingerprint(documentId, fingerprint(all));
            }
        }
        document.setLastRectificationCheckedAt(auditNow());
        // FD-RN-57: the items' CFOP of the version in effect (the rectified file's, or their own when there is none) -
        // after the check time, which the rule's "rectified under" compares with. MR-RN-13: a manual CFOP wins.
        document.refreshEffectiveCfops(item -> effectiveCfop(rules, manual, item));
        documentRepository.save(document);

        return new FiscalXmlRectificationResultDTO(
                document.getId().toString(), document.getAccessKey(), document.getXmlFilePath(), rectifiedPath, all);
    }

    private static String effectiveCfop(ProductRules rules, ManualRectificationState manual,
                                        br.com.cshub.taxify.domain.fiscaldocument.FiscalDocumentItem item) {
        ManualFieldValue manualCfop = item.getItemNumber() == null ? null
                : manual.ofItem(item.getItemNumber()).get(RectifiableField.CFOP);
        if (manualCfop == null) {
            return EffectiveCfops.rectified(rules, item);
        }
        // a manual CFOP equal to the issued one holds the supplier's value against the rule: the item keeps its own
        return Objects.equals(manualCfop.value().strip(), item.cfop() == null ? null : item.cfop().strip()) ? null : manualCfop.value();
    }

    /**
     * Whether reading the file could turn up a correction, judged from the item columns
     * ({@link RectificationPrecheck}). Notes whose columns came from a parser before version
     * 3 (tax codes incomplete) or that have no stored items are always read.
     */
    private boolean mayNeedCorrection(GoodsInvoice document, ProductRules rules) {
        Integer version = document.getMetadataVersion();
        if (version == null || version < ITEM_COLUMNS_VERSION || document.getItems().isEmpty()) {
            return true;
        }
        return document.getItems().stream()
                .anyMatch(item -> rules.forItem(item).map(rule -> RectificationPrecheck.mayChange(item, rule)).orElse(false));
    }

    private boolean alreadyLogged(String externalInvoiceKey, String notes) {
        return auditLogRepository
                .findFirstByExternalInvoiceKeyAndStatusAndDeletedIsFalseOrderByCreatedDateDesc(externalInvoiceKey, InvoiceAuditStatus.RECTIFIED)
                .map(InvoiceAuditLog::getNotes)
                .filter(notes::equals)
                .isPresent();
    }

    private void logRectification(GoodsInvoice document, String externalInvoiceKey, String notes) {
        auditTrail.record(document.getCompany(), externalInvoiceKey, InvoiceAuditStatus.RECTIFIED, notes);
    }

    private String buildNotes(List<String> corrections) {
        String notes = "Retificacao automatica: " + String.join("; ", corrections);
        return notes.length() > NOTES_MAX_LENGTH ? notes.substring(0, NOTES_MAX_LENGTH) : notes;
    }

    /** MR-RN-14: SHA-256 of the whole list of corrections (no cut at 500), what makes a second assembly of the same state a no-op. */
    static String fingerprint(List<String> corrections) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(String.join("\n", corrections).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The corrections of one assembly: those of the rules and those of the manual values, in the order of the items (MR-RN-11). */
    private record Corrections(List<String> all, int byRule, int manual) {
        static final Corrections NONE = new Corrections(List.of(), 0, 0);
    }

    /**
     * The rule of each item: by its code and the note's supplier ({@link ProductRules}); the CFOP
     * takes the first digit of the note's operation (ide/idDest). The fields with a manual correction are left to it (MR-RN-10).
     */
    private Corrections applyRulesAndManual(Element infNFe, GoodsInvoice document, ProductRules rules, ManualRectificationState manual) {
        String supplier = ProductRules.supplierOf(document);
        String idDest = text(first(infNFe, "ide"), "idDest");
        List<String> all = new ArrayList<>();
        int byRule = 0;
        int manualCount = 0;
        NodeList detNodes = infNFe.getElementsByTagNameNS("*", "det");

        for (int i = 0; i < detNodes.getLength(); i++) {
            if (!(detNodes.item(i) instanceof Element det)) {
                continue;
            }
            Element prod = first(det, "prod");
            String codigo = text(prod, "cProd");
            if (codigo == null) {
                continue;
            }
            Map<RectifiableField, ManualFieldValue> manualOfItem = manual.ofItem(itemNumber(det));

            List<String> ruleCorrections = new ArrayList<>();
            Optional<ProductFiscalRule> ruleOpt = rules.find(codigo, supplier);
            if (ruleOpt.isPresent()) {
                applyRule(det, prod, ruleOpt.get(), idDest, codigo, manualOfItem.keySet(), ruleCorrections);
            }
            List<String> manualCorrections = applyManual(det, codigo, manualOfItem);
            all.addAll(ruleCorrections);
            all.addAll(manualCorrections);
            byRule += ruleCorrections.size();
            manualCount += manualCorrections.size();
        }
        return new Corrections(all, byRule, manualCount);
    }

    private void applyRule(Element det, Element prod, ProductFiscalRule rule, String idDest, String codigo,
                           Set<RectifiableField> skip, List<String> corrections) {
        if (!skip.contains(RectifiableField.CFOP)) {
            applyField(prod, "CFOP", OperationCfops.forOperation(rule.getCorrectCfop(), idDest), codigo, corrections);
        }
        if (rule.getCorrectNcm() != null && !skip.contains(RectifiableField.NCM)) {
            applyField(prod, "NCM", rule.getCorrectNcm(), codigo, corrections);
        }
        if (rule.getTaxRule() != null) {
            TaxCodeRectifier.apply(det, rule.getTaxRule(), codigo, corrections, skip);
        }
    }

    /** MR-RN-10 (2): each active manual field is written with its value; one equal to what the XML has is no correction (MR-RN-11). */
    private List<String> applyManual(Element det, String codigo, Map<RectifiableField, ManualFieldValue> manualOfItem) {
        List<String> corrections = new ArrayList<>();
        for (ManualFieldValue value : manualOfItem.values()) {
            Element element = ItemXmlFields.locate(det, value.field());
            if (element == null) {
                continue;
            }
            String current = element.getTextContent();
            if (Objects.equals(trim(current), trim(value.value()))) {
                continue;
            }
            corrections.add("Item %s: %s %s -> %s%s".formatted(codigo, value.field().correctionLabel(), current, value.value().strip(), MANUAL_SUFFIX));
            element.setTextContent(value.value().strip());
        }
        return corrections;
    }

    private static int itemNumber(Element det) {
        try {
            return Integer.parseInt(det.getAttribute("nItem").strip());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private void applyField(Element prod, String fieldName, String correctValue, String codigoProduto, List<String> corrections) {
        Element field = first(prod, fieldName);
        if (field == null) {
            return;
        }
        String currentValue = field.getTextContent();
        if (Objects.equals(trim(currentValue), trim(correctValue))) {
            return;
        }
        corrections.add("Item %s: %s %s -> %s".formatted(codigoProduto, fieldName, currentValue, correctValue));
        field.setTextContent(correctValue);
    }

    private void markAsRectified(Document dom, Corrections corrections) {
        String text = corrections.manual() == 0
                ? (" Retificado por taxify em %s - %d campo(s) ajustado(s) conforme regra cadastrada. "
                        + "ATENCAO: a assinatura digital original deste XML pode estar invalida apos esta alteracao. ")
                        .formatted(auditNow(), corrections.all().size())
                : (" Retificado por taxify em %s - %d campo(s) ajustado(s): %d conforme regra cadastrada e %d manualmente. "
                        + "ATENCAO: a assinatura digital original deste XML pode estar invalida apos esta alteracao. ")
                        .formatted(recifeNow(), corrections.all().size(), corrections.byRule(), corrections.manual());
        Element root = dom.getDocumentElement();
        root.insertBefore(dom.createComment(text), root.getFirstChild());
    }

    private String trim(String value) {
        return value == null ? null : value.trim();
    }

    private byte[] readOriginal(String xmlFilePath) {
        try {
            return fileStorage.read(xmlFilePath);
        } catch (IOException e) {
            throw new SiegIntegrationException("error.fiscalXml.rectification.failed", messageService.getMessage("error.fiscalXml.rectification.failed"), e);
        }
    }

    private Document parse(byte[] xmlBytes) {
        try {
            return FiscalXmlDomParser.parse(xmlBytes);
        } catch (Exception e) {
            throw new SiegIntegrationException("error.fiscalXml.rectification.failed", messageService.getMessage("error.fiscalXml.rectification.failed"), e);
        }
    }

    private byte[] serialize(Document document) {
        try {
            TransformerFactory transformerFactory = TransformerFactory.newInstance();
            transformerFactory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            Transformer transformer = transformerFactory.newTransformer();
            transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            transformer.transform(new DOMSource(document), new StreamResult(out));
            return out.toByteArray();
        } catch (Exception e) {
            throw new SiegIntegrationException("error.fiscalXml.rectification.failed", messageService.getMessage("error.fiscalXml.rectification.failed"), e);
        }
    }
}
