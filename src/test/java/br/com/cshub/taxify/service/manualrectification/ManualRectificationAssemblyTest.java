package br.com.cshub.taxify.service.manualrectification;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import br.com.cshub.taxify.domain.fiscalrule.ProductFiscalRule;
import br.com.cshub.taxify.domain.fiscalrule.ProductTaxRule;
import br.com.cshub.taxify.domain.invoice.InvoiceAuditLog;
import br.com.cshub.taxify.domain.manualrectification.ManualFieldValue;
import br.com.cshub.taxify.domain.manualrectification.ManualRectificationState;
import br.com.cshub.taxify.domain.manualrectification.RectifiableField;
import br.com.cshub.taxify.dto.fiscalrule.FiscalXmlRectificationResultDTO;
import br.com.cshub.taxify.enumerated.InvoiceAuditStatus;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncProperties;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.repository.FiscalDocumentRepository;
import br.com.cshub.taxify.repository.InvoiceAuditLogRepository;
import br.com.cshub.taxify.repository.ProductFiscalRuleRepository;
import br.com.cshub.taxify.service.FiscalXmlRectificationService;
import br.com.cshub.taxify.service.InvoiceAuditTrail;
import br.com.cshub.taxify.support.TestNotes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * The assembly of the rectified version with manual corrections (spec 2026-12-30, MR-RN-10 to 15, 21; CT-02, CT-03, CT-07,
 * CT-10 to CT-12, CT-21): the manual value wins over the rule field by field, a rule never undoes it, an unchanged state
 * writes nothing the second time. The note is the one of section 11 (item 1: CFOP 6101, ICMS00, PISAliq 01; item 2: CFOP
 * 6102, ICMS40 41, PISNT 04; interstate), fictitious.
 */
@ExtendWith(MockitoExtension.class)
class ManualRectificationAssemblyTest {

    private static final String XML = """
            <?xml version="1.0" encoding="UTF-8"?>
            <nfeProc xmlns="http://www.portalfiscal.inf.br/nfe">
              <NFe>
                <infNFe Id="NFe35240112345678000199550010000000011000000010" versao="4.00">
                  <ide><idDest>2</idDest></ide>
                  <det nItem="1">
                    <prod><cProd>TEC-001</cProd><xProd>Tecido Um</xProd><NCM>52081200</NCM><CFOP>6101</CFOP><vProd>1000.00</vProd></prod>
                    <imposto>
                      <ICMS><ICMS00><orig>0</orig><CST>00</CST><vBC>1000.00</vBC><pICMS>12.00</pICMS><vICMS>120.00</vICMS></ICMS00></ICMS>
                      <PIS><PISAliq><CST>01</CST><vBC>1000.00</vBC><pPIS>1.65</pPIS><vPIS>16.50</vPIS></PISAliq></PIS>
                    </imposto>
                  </det>
                  <det nItem="2">
                    <prod><cProd>TEC-002</cProd><xProd>Tecido Dois</xProd><NCM>52082100</NCM><CFOP>6102</CFOP><vProd>500.00</vProd></prod>
                    <imposto>
                      <ICMS><ICMS40><orig>0</orig><CST>41</CST></ICMS40></ICMS>
                      <PIS><PISNT><CST>04</CST></PISNT></PIS>
                    </imposto>
                  </det>
                </infNFe>
              </NFe>
            </nfeProc>
            """;

    /** The manual side in memory: what the real store keeps in the three tables. */
    private static final class FakeStore implements ManualRectificationStore {
        ManualRectificationState state = ManualRectificationState.none();
        int locks;
        boolean engaged = true;

        void fields(ManualFieldValue... values) {
            state = ManualRectificationState.of(1, state.fingerprint(), List.of(values));
        }

        @Override
        public boolean engaged(UUID documentId) {
            return engaged;
        }

        @Override
        public void lock(UUID documentId, UUID firmId) {
            locks++;
        }

        @Override
        public ManualRectificationState load(UUID documentId) {
            return state;
        }

        @Override
        public void recordFingerprint(UUID documentId, String fingerprint) {
            state = ManualRectificationState.of(state.version(), fingerprint, state.all());
        }
    }

    @Mock
    private FiscalDocumentRepository documentRepository;
    @Mock
    private ProductFiscalRuleRepository ruleRepository;
    @Mock
    private InvoiceAuditLogRepository auditLogRepository;
    @Mock
    private CurrentUserService currentUserService;
    @Mock
    private MessageService messageService;
    @Mock
    private TenantAccessService tenantAccessService;

    private final FakeStore store = new FakeStore();
    private FiscalXmlRectificationService service;
    private UUID documentId;
    private UUID companyId;
    private Path originalFile;
    private GoodsInvoice note;
    private final List<InvoiceAuditLog> logs = new ArrayList<>();

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws IOException {
        FiscalXmlSyncProperties properties = new FiscalXmlSyncProperties();
        properties.setStoragePath(tempDir.toString());
        FiscalXmlFileStorage fileStorage = new FiscalXmlFileStorage(properties, messageService);
        service = new FiscalXmlRectificationService(documentRepository, ruleRepository, auditLogRepository, fileStorage, messageService,
                tenantAccessService, new InvoiceAuditTrail(auditLogRepository, currentUserService), store);
        documentId = UUID.randomUUID();
        companyId = UUID.randomUUID();
        originalFile = tempDir.resolve("original.xml");
        Files.writeString(originalFile, XML, StandardCharsets.UTF_8);

        Company company = new Company(companyId);
        company.setAccountingFirm(new AccountingFirm(UUID.randomUUID()));
        note = TestNotes.note(company).id(documentId).key("35240112345678000199550010000000011000000010").issuer("11222333000181", "Fornecedor")
                .destinationType("2").xml(originalFile.toString()).metadataVersion(null)
                .item(TestNotes.item(1).code("TEC-001").cfop("6101").ncm("52081200"))
                .item(TestNotes.item(2).code("TEC-002").cfop("6102").ncm("52082100")).build();
        lenient().when(documentRepository.findXmlDocument(documentId)).thenReturn(Optional.of(note));
        lenient().when(messageService.getMessage(any())).thenReturn("error");
        lenient().when(currentUserService.getCurrentUser()).thenReturn(Optional.empty());
        lenient().when(auditLogRepository.save(any())).thenAnswer(invocation -> {
            InvoiceAuditLog saved = invocation.getArgument(0);
            logs.add(saved);
            return saved;
        });
        lenient().when(auditLogRepository.findFirstByExternalInvoiceKeyAndStatusAndDeletedIsFalseOrderByCreatedDateDesc(any(), any()))
                .thenAnswer(invocation -> logs.stream().filter(log -> log.getStatus() == invocation.getArgument(1)).reduce((a, b) -> b));
    }

    private ProductFiscalRule rule(String code, String cfop, ProductTaxRule tax) {
        ProductFiscalRule rule = new ProductFiscalRule(UUID.randomUUID());
        rule.setProductCode(code);
        rule.setSupplierDocument("11222333000181");
        rule.setCorrectCfop(cfop);
        rule.setTaxRule(tax);
        lenient().when(ruleRepository.findByCompany_IdAndDeletedIsFalse(companyId)).thenReturn(List.of(rule));
        return rule;
    }

    private static ManualFieldValue manual(int item, String code, RectifiableField field, String issued, String value) {
        return new ManualFieldValue(UUID.randomUUID(), item, code, field, issued, value, "Motivo da correção (fictício)", null, null,
                "Fiscal Um", LocalDateTime.of(2026, 12, 30, 14, 5));
    }

    private static ProductTaxRule pisOnly(String cstPis) {
        return new ProductTaxRule(null, null, null, null, null, null, null, cstPis, null, null, null, null, null);
    }

    private String rectifiedContent(FiscalXmlRectificationResultDTO result) throws IOException {
        return Files.readString(Path.of(result.rectifiedFilePath()), StandardCharsets.UTF_8);
    }

    /** CT-02 + CA-05: the manual CFOP and NCM win over the rule's CFOP; the field without manual (PIS CST) still follows the rule. */
    @Test
    void theManualValueWinsOverTheRuleFieldByFieldAndTheCommentCountsBoth() throws IOException {
        rule("TEC-001", "1102", pisOnly("02"));
        store.fields(manual(1, "TEC-001", RectifiableField.CFOP, "6101", "2101"), manual(1, "TEC-001", RectifiableField.NCM, "52081200", "52081100"));

        FiscalXmlRectificationResultDTO result = service.rectify(documentId);

        assertThat(result.correcoesAplicadas()).containsExactly("Item TEC-001: CST do PIS 01 -> 02",
                "Item TEC-001: CFOP 6101 -> 2101 (manual)", "Item TEC-001: NCM 52081200 -> 52081100 (manual)");
        String xml = rectifiedContent(result);
        assertThat(xml).contains("<CFOP>2101</CFOP>").contains("<NCM>52081100</NCM>").doesNotContain("<CFOP>2102</CFOP>");
        assertThat(xml).contains("3 campo(s) ajustado(s): 1 conforme regra cadastrada e 2 manualmente");
        // CT-03: the values and the original are untouched
        assertThat(xml).contains("<vICMS>120.00</vICMS>").contains("<vPIS>16.50</vPIS>").contains("<vProd>1000.00</vProd>");
        assertThat(Files.readString(originalFile, StandardCharsets.UTF_8)).contains("<CFOP>6101</CFOP>").contains("<NCM>52081200</NCM>");
        // MR-RN-13: the item's effective CFOP is the manual one
        assertThat(note.getItems().get(0).getEffectiveCfop()).isEqualTo("2101");
        assertThat(note.getItems().get(1).getEffectiveCfop()).isEqualTo("6102");
        assertThat(store.locks).isEqualTo(1);
    }

    /** CT-03: an item of another group (ICMS40, PISNT) takes the codes of its group by hand, and nothing else of it moves. */
    @Test
    void aManualCstOfTheSameGroupIsWrittenAndTheValuesStayIntact() throws IOException {
        store.fields(manual(2, "TEC-002", RectifiableField.CST_ICMS, "41", "40"), manual(2, "TEC-002", RectifiableField.CST_PIS, "04", "06"));

        FiscalXmlRectificationResultDTO result = service.rectify(documentId);

        String xml = rectifiedContent(result);
        assertThat(xml).contains("<CST>40</CST>").contains("<CST>06</CST>").contains("<vProd>500.00</vProd>");
        assertThat(result.correcoesAplicadas()).containsExactly("Item TEC-002: CST do ICMS 41 -> 40 (manual)", "Item TEC-002: CST do PIS 04 -> 06 (manual)");
    }

    /** CT-21 / CA-11: the second assembly of the same state writes no file and no log; a rule that changed does. */
    @Test
    void theSecondAssemblyOfTheSameStateWritesNothing() {
        rule("TEC-001", "1102", null);
        store.fields(manual(1, "TEC-001", RectifiableField.CFOP, "6101", "2101"));

        FiscalXmlRectificationResultDTO first = service.rectify(documentId);
        FiscalXmlRectificationResultDTO second = service.rectify(documentId);

        assertThat(first.rectifiedFilePath()).isNotNull();
        assertThat(second.rectifiedFilePath()).isNull();
        assertThat(second.correcoesAplicadas()).isEqualTo(first.correcoesAplicadas());
        assertThat(store.state.fingerprint()).isNotNull();
        ArgumentCaptor<InvoiceAuditLog> saved = ArgumentCaptor.forClass(InvoiceAuditLog.class);
        verify(auditLogRepository, times(1)).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(InvoiceAuditStatus.RECTIFIED);
        assertThat(saved.getValue().getNotes()).contains("(manual)");
    }

    /** CT-07: "holding" the issued value against the rule: the rule is skipped on that field and nothing changes in the XML. */
    @Test
    void holdingTheIssuedValueAgainstTheRuleChangesNothingInTheXml() {
        rule("TEC-001", "1102", null);
        store.fields(manual(1, "TEC-001", RectifiableField.CFOP, "6101", "6101"));

        FiscalXmlRectificationResultDTO result = service.rectify(documentId);

        assertThat(result.correcoesAplicadas()).isEmpty();
        assertThat(result.rectifiedFilePath()).isNull();
        verify(auditLogRepository, never()).save(any());
        assertThat(note.getRectifiedFilePath()).isNull();
        assertThat(note.getItems().get(0).getEffectiveCfop()).isEqualTo("6101");
    }

    /** CT-12: the last manual field is undone (the state keeps its header, no fields): the rule applies again, and a changed list is written. */
    @Test
    void afterTheManualFieldIsUndoneTheRuleAppliesAgainAndTheFileMovesOn() throws IOException {
        rule("TEC-001", "1102", null);
        store.fields(manual(1, "TEC-001", RectifiableField.CFOP, "6101", "2101"));
        service.rectify(documentId);

        store.fields();
        FiscalXmlRectificationResultDTO afterUndo = service.rectify(documentId);

        assertThat(afterUndo.correcoesAplicadas()).containsExactly("Item TEC-001: CFOP 6101 -> 2102");
        assertThat(afterUndo.rectifiedFilePath()).isNotNull();
        assertThat(rectifiedContent(afterUndo)).contains("<CFOP>2102</CFOP>").doesNotContain("(manual)");
        assertThat(note.getItems().get(0).getEffectiveCfop()).isEqualTo("2102");
    }

    /** CT-12: the only manual field is undone on a note without rule: the pointer is cleared and the revert is logged. */
    @Test
    void undoingTheLastCorrectionOfANoteWithoutRuleBringsBackTheOriginal() {
        store.fields(manual(1, "TEC-001", RectifiableField.CFOP, "6101", "2101"));
        service.rectify(documentId);
        assertThat(note.getRectifiedFilePath()).isNotNull();

        store.fields();
        service.rectify(documentId);

        assertThat(note.getRectifiedFilePath()).isNull();
        assertThat(note.getItems().get(0).getEffectiveCfop()).isEqualTo("6101");
        assertThat(logs).extracting(InvoiceAuditLog::getStatus).containsExactly(InvoiceAuditStatus.RECTIFIED, InvoiceAuditStatus.RECTIFICATION_REVERTED);
        verify(documentRepository, atLeastOnce()).save(any());
    }

    /** MR-RN-10: a manual value outside the item's structure (a tag the note does not have) is skipped, never inserted. */
    @Test
    void aManualFieldWhoseTagIsMissingIsNeverInserted() throws IOException {
        store.fields(manual(1, "TEC-001", RectifiableField.CEST, null, "1234567"), manual(1, "TEC-001", RectifiableField.CFOP, "6101", "2101"));

        FiscalXmlRectificationResultDTO result = service.rectify(documentId);

        assertThat(rectifiedContent(result)).doesNotContain("CEST").contains("<CFOP>2101</CFOP>");
        assertThat(result.correcoesAplicadas()).containsExactly("Item TEC-001: CFOP 6101 -> 2101 (manual)");
    }

    /** MR-RN-16 / flag off: a note the manual side does not take part in is assembled by the rule alone - no lock, no manual read. */
    @Test
    void whenTheManualSideIsNotEngagedTheAssemblyIsTheOneOfBeforeTheFeature() throws IOException {
        store.engaged = false;
        rule("TEC-001", "1102", null);

        FiscalXmlRectificationResultDTO result = service.rectify(documentId);

        assertThat(store.locks).isZero();
        assertThat(result.correcoesAplicadas()).containsExactly("Item TEC-001: CFOP 6101 -> 2102");
        assertThat(rectifiedContent(result)).doesNotContain("(manual)");
    }

    /** MR-RN-32: the manual operation assembles without writing the RECTIFIED log - it has its own status. */
    @Test
    void theManualReassemblyDoesNotLogRectified() {
        store.fields(manual(1, "TEC-001", RectifiableField.CFOP, "6101", "2101"));

        FiscalXmlRectificationResultDTO result = service.reassembleAfterManualChange(documentId);

        assertThat(result.rectifiedFilePath()).isNotNull();
        verify(auditLogRepository, never()).save(any());
    }
}
