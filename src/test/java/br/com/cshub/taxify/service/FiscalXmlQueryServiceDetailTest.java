package br.com.cshub.taxify.service;

import br.com.cshub.taxify.support.TestNotes;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.FiscalDocumentItem;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoiceHeader;
import br.com.cshub.taxify.domain.fiscaldocument.IssuerDetails;
import br.com.cshub.taxify.domain.fiscaldocument.PartyAddress;
import br.com.cshub.taxify.repository.GoodsInvoiceRepository;
import br.com.cshub.taxify.dto.fiscalxml.FiscalXmlDetailDTO;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.integration.sieg.FiscalXmlMetadataParser;
import br.com.cshub.taxify.repository.FiscalDocumentItemRepository;
import br.com.cshub.taxify.repository.FiscalDocumentRepository;
import br.com.cshub.taxify.validation.CompanyValidation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Opening a note: built from the columns (no storage read) once the parser stores every header field. */
@ExtendWith(MockitoExtension.class)
class FiscalXmlQueryServiceDetailTest {

    private static final String XML = """
            <nfeProc xmlns="http://www.portalfiscal.inf.br/nfe"><NFe>
              <infNFe Id="NFe35240112345678000199550010000000011000000010" versao="4.00">
                <ide><cUF>35</cUF><natOp>Venda</natOp><mod>55</mod><serie>1</serie><nNF>1</nNF>
                  <dhEmi>2026-09-01T10:00:00-03:00</dhEmi><tpNF>1</tpNF><tpImp>1</tpImp><tpEmis>9</tpEmis>
                  <cDV>0</cDV><tpAmb>1</tpAmb><procEmi>0</procEmi><verProc>ERP 2.0</verProc></ide>
                <emit><CNPJ>12345678000199</CNPJ><xNome>Emitente</xNome>
                  <enderEmit><cPais>1058</cPais><xPais>BRASIL</xPais></enderEmit></emit>
              </infNFe></NFe></nfeProc>
            """;

    @Mock
    private FiscalDocumentRepository documentRepository;
    @Mock
    private GoodsInvoiceRepository goodsInvoiceRepository;
    @Mock
    private FiscalDocumentItemRepository itemRepository;
    @Mock
    private CompanyValidation companyValidation;
    @Mock
    private TenantAccessService tenantAccessService;
    @Mock
    private MessageService messageService;
    @Mock
    private FiscalXmlEventService eventService;
    @Mock
    private FiscalXmlFileStorage fileStorage;

    private FiscalXmlQueryService service;
    private GoodsInvoice document;

    @BeforeEach
    void setUp() {
        service = new FiscalXmlQueryService(documentRepository, goodsInvoiceRepository, itemRepository, new FiscalXmlMetadataParser(),
                companyValidation, tenantAccessService, messageService, eventService, fileStorage, null, null, null);
        document = TestNotes.note(TestNotes.company(TestNotes.COMPANY_CNPJ)).xml("s3://bucket/fiscal-xml/note.xml")
                .metadataVersion(null).build();
        org.mockito.Mockito.lenient().when(documentRepository.findXmlDocument(document.getId())).thenReturn(Optional.of(document));
    }

    @Test
    void buildsTheDetailFromTheColumnsWithoutReadingTheFile() throws IOException {
        document.setMetadataVersion(4);
        document.setHeader(new GoodsInvoiceHeader(null, null, null, null, null, null, null, null, null, "1", "9", "0", "0", "ERP 2.0"));
        document.setIssuerDetails(new IssuerDetails(null, null, null, null, null, null,
                new PartyAddress(null, null, null, null, null, null, null, "1058", "BRASIL")));

        FiscalXmlDetailDTO detail = service.findDetail(document.getId());

        verify(fileStorage, never()).read(any());
        assertThat(detail.identificacao().tipoEmissao()).isEqualTo("9");
        assertThat(detail.identificacao().versaoProcessoEmissao()).isEqualTo("ERP 2.0");
        assertThat(detail.emitente().endereco().pais()).isEqualTo("BRASIL");
    }

    @Test
    void readsTheFileForNotesSavedByAnOlderParser() throws IOException {
        document.setMetadataVersion(3);
        when(fileStorage.read(document.getXmlFilePath())).thenReturn(XML.getBytes(StandardCharsets.UTF_8));

        FiscalXmlDetailDTO detail = service.findDetail(document.getId());

        verify(fileStorage).read(document.getXmlFilePath());
        assertThat(detail.identificacao().tipoEmissao()).isEqualTo("9");
    }

    @Test
    void productsTabShowsTheRectifiedCfopWhileTheDanfeKeepsTheIssuedOne() {
        document.setRectifiedFilePath("s3://bucket/fiscal-xml/retificado.xml");
        document.setLastRectificationCheckedAt(java.time.LocalDateTime.now());
        FiscalDocumentItem withRule = TestNotes.item(1).code("P1").cfop("5405").build();
        FiscalDocumentItem withoutRule = TestNotes.item(2).code("P2").cfop("5405").build();
        document.addItem(withRule);
        document.addItem(withoutRule);
        when(itemRepository.findByDocument_IdOrderByItemNumberAsc(document.getId())).thenReturn(java.util.List.of(withRule, withoutRule));
        // FD-RN-57: the rectification stored the CFOP of the rectified file on the item (P1: 5102)
        document.refreshEffectiveCfops(item -> item == withRule ? "5102" : null);

        var tab = service.findProdutosAsRectified(document.getId());
        assertThat(tab.get(0).cfop()).isEqualTo("5102");
        assertThat(tab.get(0).cfopEmitido()).isEqualTo("5405");
        assertThat(tab.get(1).cfop()).isEqualTo("5405");
        assertThat(tab.get(1).cfopEmitido()).isNull();

        assertThat(service.findProdutos(document.getId()).get(0).cfop()).isEqualTo("5405");
    }

    private static final String RECTIFIED_XML = """
            <nfeProc xmlns="http://www.portalfiscal.inf.br/nfe"><NFe>
              <infNFe Id="NFe35240112345678000199550010000000011000000010" versao="4.00">
                <ide><cUF>35</cUF><mod>55</mod><serie>1</serie><nNF>1</nNF><dhEmi>2026-09-01T10:00:00-03:00</dhEmi></ide>
                <det nItem="1"><prod><cProd>P1</cProd><xProd>Item</xProd><NCM>87654321</NCM><CFOP>2556</CFOP>
                  <uCom>UN</uCom><qCom>1</qCom><vUnCom>10</vUnCom><vProd>10</vProd></prod></det>
              </infNFe></NFe></nfeProc>
            """;

    @Test
    void danfeItemsComeFromTheRectifiedXmlWhenTheNoteHasOne() throws IOException {
        document.setRectifiedFilePath("s3://bucket/fiscal-xml/retificado.xml");
        document.setLastRectificationCheckedAt(java.time.LocalDateTime.of(2026, 12, 7, 13, 35));
        when(fileStorage.read("s3://bucket/fiscal-xml/retificado.xml")).thenReturn(RECTIFIED_XML.getBytes(StandardCharsets.UTF_8));

        var items = service.findDanfeItems(document.getId());

        assertThat(items.rectifiedOn()).isEqualTo(java.time.LocalDate.of(2026, 12, 7));
        assertThat(items.produtos()).hasSize(1);
        assertThat(items.produtos().get(0).cfop()).isEqualTo("2556");
        assertThat(items.produtos().get(0).ncm()).isEqualTo("87654321");
    }

    @Test
    void danfeItemsAreTheIssuedOnesWithoutARectifiedVersion() {
        FiscalDocumentItem item = TestNotes.item(1).code("P1").cfop("6105").build();
        document.addItem(item);
        when(itemRepository.findByDocument_IdOrderByItemNumberAsc(document.getId())).thenReturn(java.util.List.of(item));

        var items = service.findDanfeItems(document.getId());

        assertThat(items.rectifiedOn()).isNull();
        assertThat(items.produtos().get(0).cfop()).isEqualTo("6105");
    }

    @Test
    void xmlServesTheRectifiedFileWhenItExistsAndTheOriginalOnRequest() throws IOException {
        document.setRectifiedFilePath("s3://bucket/fiscal-xml/retificado.xml");
        when(fileStorage.read("s3://bucket/fiscal-xml/retificado.xml")).thenReturn("<r/>".getBytes(StandardCharsets.UTF_8));
        when(fileStorage.read(document.getXmlFilePath())).thenReturn("<o/>".getBytes(StandardCharsets.UTF_8));

        assertThat(new String(service.findXml(document.getId(), true).content(), StandardCharsets.UTF_8)).isEqualTo("<r/>");
        assertThat(new String(service.findXml(document.getId(), false).content(), StandardCharsets.UTF_8)).isEqualTo("<o/>");
    }

    @Test
    void danfeNoticeDateIsTheDayInRecifeNearMidnight() {
        java.util.TimeZone before = java.util.TimeZone.getDefault();
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
        try {
            // 00:30 UTC on the 8th is 21:30 of the 7th in Recife
            assertThat(FiscalXmlQueryService.recifeDate(java.time.LocalDateTime.of(2026, 12, 8, 0, 30)))
                    .isEqualTo(java.time.LocalDate.of(2026, 12, 7));
            assertThat(FiscalXmlQueryService.recifeDate(java.time.LocalDateTime.of(2026, 12, 8, 3, 0)))
                    .isEqualTo(java.time.LocalDate.of(2026, 12, 8));
        } finally {
            java.util.TimeZone.setDefault(before);
        }
    }

    @Test
    void danfeFallsBackToTheEffectiveCfopWhenTheRectifiedXmlIsUnreadableOrHasNoItems() throws IOException {
        document.setRectifiedFilePath("s3://bucket/fiscal-xml/retificado.xml");
        document.setLastRectificationCheckedAt(java.time.LocalDateTime.of(2026, 12, 7, 13, 35));
        FiscalDocumentItem item = TestNotes.item(1).code("P1").cfop("6105").build();
        document.addItem(item);
        document.refreshEffectiveCfops(i -> "2556");
        when(itemRepository.findByDocument_IdOrderByItemNumberAsc(document.getId())).thenReturn(java.util.List.of(item));

        when(fileStorage.read("s3://bucket/fiscal-xml/retificado.xml")).thenThrow(new IOException("gone"));
        assertThat(service.findDanfeItems(document.getId()).produtos().get(0).cfop()).isEqualTo("2556");

        org.mockito.Mockito.doReturn(XML.getBytes(StandardCharsets.UTF_8)).when(fileStorage).read("s3://bucket/fiscal-xml/retificado.xml"); // no <det>
        var items = service.findDanfeItems(document.getId());
        assertThat(items.produtos().get(0).cfop()).isEqualTo("2556");
        assertThat(items.rectifiedOn()).isNotNull();
    }
}
