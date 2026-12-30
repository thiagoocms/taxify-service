package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The NFS-e PDF (NP) and the report (NR) end to end on the local MySQL, with real files in the storage: the CT-NR-01 numbers
 * against {@code /totais} (CA-NR-03), the turn of the month, the sections, isolation between firms and the portfolio, the
 * blocked firm and the refusals with their extra fields at the top. Fictitious data, removed at the end.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = "taxify.nfse-report.max-notes=5")
class NfsePdfReportIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 30, 9, 0);
    private static final String NATIONAL_KEY = "26116062112233300018100000000000012345678901234567";
    private static final String NATIONAL_XML = """
            <NFSe xmlns="http://www.sped.fazenda.gov.br/nfse"><infNFSe Id="NFS%s">
              <nNFSe>101</nNFSe><cLocIncid>2611606</cLocIncid>
              <emit><CNPJ>11222333000181</CNPJ><xNome>Empresa Exemplo Servicos Ltda</xNome></emit>
              <valores><vBC>10000.00</vBC><pAliqAplic>5.00</pAliqAplic><vISSQN>500.00</vISSQN><vLiq>9000.00</vLiq></valores>
              <DPS><infDPS Id="D1"><dhEmi>2026-12-31T22:30:00-04:00</dhEmi><dCompet>2026-12-01</dCompet><cLocEmi>2611606</cLocEmi>
                <toma><CPF>11144477735</CPF><xNome>Pessoa Exemplo</xNome><fone>81988887777</fone><email>pf@exemplo.test</email></toma>
                <serv><cServ><cTribNac>010101</cTribNac><xDescServ>Servico de teste</xDescServ></cServ></serv>
                <valores><vServPrest><vServ>10000.00</vServ></vServPrest><trib><tribMun><tpRetISSQN>2</tpRetISSQN></tribMun></trib></valores>
              </infDPS></DPS></infNFSe></NFSe>
            """.formatted(NATIONAL_KEY);
    private static final String ABRASF_XML = """
            <CompNfse xmlns="http://www.abrasf.org.br/nfse.xsd"><Nfse versao="2.02"><InfNfse Id="n1">
              <Numero>4567</Numero><DataEmissao>2026-10-05T14:00:00</DataEmissao>
              <ValoresNfse><BaseCalculo>2000.00</BaseCalculo><Aliquota>0.05</Aliquota><ValorIss>40.00</ValorIss></ValoresNfse>
              <PrestadorServico><RazaoSocial>Consultoria Exemplo ME</RazaoSocial><Cnpj>55444333000122</Cnpj></PrestadorServico>
              <Servico><Valores><ValorServicos>2000.00</ValorServicos></Valores><Discriminacao>Assessoria</Discriminacao></Servico>
              <TomadorServico><RazaoSocial>Tomador Exemplo Ltda</RazaoSocial><Cnpj>11222333000181</Cnpj></TomadorServico>
            </InfNfse></Nfse></CompNfse>
            """;

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private FiscalXmlFileStorage storage;

    private ReformItSupport it;
    private String companyA;
    private String companyA2;
    private String companyB;
    private String companyZ;
    private String admin;
    private String fiscal;
    private String fiscalNoPortfolio;
    private String adminE2;
    private String adminZ;
    private String nationalNote;
    private String abrasfNote;
    private String canceledNote;
    private int serial;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "itnp");
        it.assumeLocalDatabase();
        String e1 = it.firm("Escritorio Exemplo", "ACTIVE");
        companyA = it.company(e1, "Empresa Exemplo Servicos Ltda", "11222333000181", null);
        companyA2 = it.company(e1, "Outra Exemplo Ltda", ReformItSupport.randomCnpj(), null);
        String e2 = it.firm("Escritorio Dois", "ACTIVE");
        companyB = it.company(e2, "Empresa Dois Ltda", ReformItSupport.randomCnpj(), null);
        String firmZ = it.firm("Escritorio Bloqueado", "BLOCKED");
        companyZ = it.company(firmZ, "Empresa Bloqueada Ltda", ReformItSupport.randomCnpj(), null);

        // CT-NR-01 (company A, December 2026)
        nationalNote = note(companyA, "101", "ISSUER", "AUTHORIZED", LocalDateTime.of(2026, 12, 5, 10, 0), "10000.00", "500.00", false,
                "150.00", "65.00", "300.00", true, "100.00", null, "NATIONAL", NATIONAL_XML);
        note(companyA, "102", "ISSUER", "AUTHORIZED", LocalDateTime.of(2026, 12, 10, 9, 0), "2000.00", "100.00", true,
                null, null, null, false, null, null, "NATIONAL", NATIONAL_XML);
        canceledNote = note(companyA, "103", "ISSUER", "CANCELED", LocalDateTime.of(2026, 12, 15, 9, 0), "5000.00", "250.00", false,
                null, null, null, false, null, null, "NATIONAL", NATIONAL_XML);
        note(companyA, "9001", "TAKER", "AUTHORIZED", LocalDateTime.of(2026, 12, 20, 9, 0), "3000.00", "90.00", true,
                null, "19.50", "90.00", false, null, "330.00", "NATIONAL", NATIONAL_XML);
        note(companyA, "9002", "TAKER", "AUTHORIZED", LocalDateTime.of(2026, 12, 31, 23, 30), "1000.00", "50.00", false,
                null, null, null, false, null, null, "NATIONAL", NATIONAL_XML);
        note(companyA, "9003", "TAKER", "AUTHORIZED", LocalDateTime.of(2027, 1, 1, 0, 0), "700.00", "35.00", false,
                null, null, null, false, null, null, "NATIONAL", NATIONAL_XML);
        abrasfNote = note(companyA2, "4567", "ISSUER", "AUTHORIZED", LocalDateTime.of(2026, 10, 5, 14, 0), "2000.00", "40.00", false,
                null, null, null, false, null, null, "ABRASF", ABRASF_XML);
        note(companyB, "1", "ISSUER", "AUTHORIZED", LocalDateTime.of(2026, 12, 5, 10, 0), "100.00", "5.00", false,
                null, null, null, false, null, null, "NATIONAL", NATIONAL_XML);
        note(companyZ, "1", "ISSUER", "AUTHORIZED", LocalDateTime.of(2026, 12, 5, 10, 0), "100.00", "5.00", false,
                null, null, null, false, null, null, "NATIONAL", NATIONAL_XML);

        it.user(e1, "admin", "ADMIN", null);
        String fiscalId = it.user(e1, "fiscal", "EMPLOYEE", "FISCAL");
        it.portfolio(fiscalId, companyA);
        it.user(e1, "fiscal.sem", "EMPLOYEE", "FISCAL");
        it.user(e2, "admin.e2", "ADMIN", null);
        it.user(firmZ, "admin.z", "ADMIN", null);
        admin = it.token("admin");
        fiscal = it.token("fiscal");
        fiscalNoPortfolio = it.token("fiscal.sem");
        adminE2 = it.token("admin.e2");
        adminZ = it.token("admin.z");
    }

    @AfterEach
    void tearDown() {
        if (it != null) {
            it.removeAll();
        }
    }

    // ================================================================== PDF of the note

    @Test
    void caNp01TheNationalPdfIsServedInlineWithTheFieldsOfTheXml() throws Exception {
        MvcResult result = it.call(get(BASE + "/notas-servico/" + nationalNote + "/pdf"), fiscal);

        assertThat(ReformItSupport.status(result)).isEqualTo(200);
        assertThat(result.getResponse().getContentType()).isEqualTo("application/pdf");
        assertThat(result.getResponse().getHeader("Content-Disposition")).isEqualTo("inline; filename=\"nfse-101.pdf\"");
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
        String text = text(result.getResponse().getContentAsByteArray());
        assertThat(text).contains("Retido (2)", "500,00", "31/12/2026 23:30:00", "***.444.777-**", "Não substitui a NFS-e")
                .doesNotContainIgnoringCase("danfse").doesNotContain("81988887777", "exemplo.test").doesNotContain("CANCELADA");
    }

    @Test
    void caNp02AndCaNp03TheAbrasfPdfCarriesTheRateAsInTheXmlAndItsOwnNotice() throws Exception {
        MvcResult result = it.call(get(BASE + "/notas-servico/" + abrasfNote + "/pdf"), admin);

        assertThat(ReformItSupport.status(result)).isEqualTo(200);
        String text = text(result.getResponse().getContentAsByteArray());
        assertThat(text).contains("Alíquota (como no XML)", "0,05", "40,00", "Documento auxiliar gerado pelo Taxify")
                .doesNotContainIgnoringCase("danfse");
    }

    @Test
    void caNp04ACanceledNoteHasTheMark() throws Exception {
        MvcResult result = it.call(get(BASE + "/notas-servico/" + canceledNote + "/pdf"), admin);

        assertThat(ReformItSupport.status(result)).isEqualTo(200);
        assertThat(text(result.getResponse().getContentAsByteArray())).contains("CANCELADA");
    }

    @Test
    void caNp05AnotherFirmOrAFiscalOutsideThePortfolioGetsA404() throws Exception {
        for (String token : new String[]{adminE2, fiscalNoPortfolio}) {
            MvcResult result = it.call(get(BASE + "/notas-servico/" + nationalNote + "/pdf"), token);
            assertThat(ReformItSupport.status(result)).isEqualTo(404);
            assertThat(it.code(result)).isEqualTo("error.Company.not.found");
        }
        // a note of company A2 (not in the fiscal's portfolio) as well
        assertThat(ReformItSupport.status(it.call(get(BASE + "/notas-servico/" + abrasfNote + "/pdf"), fiscal))).isEqualTo(404);
    }

    @Test
    void caNp06AMissingFileIs409WithoutStackTraceAndTheUnreadableOneIs422() throws Exception {
        String purged = note(companyA, "800", "ISSUER", "AUTHORIZED", LocalDateTime.of(2026, 12, 6, 9, 0), "1.00", "0.05", false,
                null, null, null, false, null, null, "NATIONAL", NATIONAL_XML);
        jdbc.update("UPDATE fiscal_documents SET xml_file_path = 'xml/expurgado.xml' WHERE id = ?", purged);
        String noPath = note(companyA, "801", "ISSUER", "AUTHORIZED", LocalDateTime.of(2026, 12, 6, 9, 0), "1.00", "0.05", false,
                null, null, null, false, null, null, "NATIONAL", NATIONAL_XML);
        jdbc.update("UPDATE fiscal_documents SET xml_file_path = NULL WHERE id = ?", noPath);
        String corrupted = note(companyA, "802", "ISSUER", "AUTHORIZED", LocalDateTime.of(2026, 12, 6, 9, 0), "1.00", "0.05", false,
                null, null, null, false, null, null, "NATIONAL", "\u0001\u0002 not xml ÿ");

        for (String id : new String[]{purged, noPath}) {
            MvcResult result = it.call(get(BASE + "/notas-servico/" + id + "/pdf"), admin);
            assertThat(ReformItSupport.status(result)).isEqualTo(409);
            assertThat(it.code(result)).isEqualTo("error.nfse.pdf.xml.unavailable");
            assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("Exception", "at br.com");
        }
        MvcResult unreadable = it.call(get(BASE + "/notas-servico/" + corrupted + "/pdf"), admin);
        assertThat(ReformItSupport.status(unreadable)).isEqualTo(422);
        assertThat(it.code(unreadable)).isEqualTo("error.nfse.pdf.unreadable");
    }

    @Test
    void ctNp07AnUnknownIdOrOneOfAnotherTypeIs400() throws Exception {
        String nfe = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " access_key, direction, company_role, status, issue_date, metadata_version, number, series, issuer_name, issuer_document,"
                        + " issuer_document_type, recipient_name, recipient_document, recipient_document_type, total_amount)"
                        + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, ?, 'OUTBOUND', 'ISSUER', 'AUTHORIZED', ?, 0, '1', '1', 'Fornecedor Ficticio',"
                        + " '12345678000195', 'CNPJ', 'Comercio Ficticio', '11222333000181', 'CNPJ', 100)",
                nfe, Timestamp.valueOf(NOW), companyA, "5512" + ReformItSupport.digits(40), Timestamp.valueOf(NOW));

        for (String id : new String[]{nfe, UUID.randomUUID().toString()}) {
            MvcResult result = it.call(get(BASE + "/notas-servico/" + id + "/pdf"), admin);
            assertThat(ReformItSupport.status(result)).isEqualTo(400);
            assertThat(it.code(result)).isEqualTo("error.generic.bad.request");
        }
    }

    @Test
    void caNp09ABlockedFirmStillReadsThePdfAndTheReport() throws Exception {
        String blockedNote = jdbc.queryForObject("SELECT id FROM fiscal_documents WHERE company_id = ?", String.class, companyZ);

        assertThat(ReformItSupport.status(it.call(get(BASE + "/notas-servico/" + blockedNote + "/pdf"), adminZ))).isEqualTo(200);
        assertThat(ReformItSupport.status(report(adminZ, companyZ, "2026-12-01", "2026-12-31"))).isEqualTo(200);
    }

    // ================================================================== report

    @Test
    void ctNr01AndCaNr03TheReportTotalsAreTheOnesOfTheCards() throws Exception {
        MvcResult result = report(fiscal, companyA, "2026-12-01", "2026-12-31");

        assertThat(ReformItSupport.status(result)).isEqualTo(200);
        assertThat(result.getResponse().getContentType()).isEqualTo("application/pdf");
        assertThat(result.getResponse().getHeader("Content-Disposition")).isEqualTo("attachment; filename=\"relatorio-nfse-2026-12.pdf\"");
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
        String text = text(result.getResponse().getContentAsByteArray());
        assertThat(text).contains("Relatório de NFS-e: Dezembro/2026", "Empresa Exemplo Servicos Ltda", "11.222.333/0001-81",
                "Total geral", "16.000,00", "740,00", "190,00", "1.135,00", "Canceladas (não somadas)")
                .doesNotContain("9003") // 01/01/2027 00:00 is outside the period (CA-NR-04)
                .doesNotContain("19,50"); // PIS informed but not retained

        // the cards of the same screen and period (CA-NR-03): every number of the two sections is in the PDF
        JsonNode totals = it.ok(post(BASE + "/notas-servico/totais").contentType(MediaType.APPLICATION_JSON)
                .content("{\"companyId\":\"" + companyA + "\",\"dataEmissaoInicio\":\"2026-12-01\",\"dataEmissaoFim\":\"2026-12-31\"}"), fiscal);
        assertCard(totals.get("prestadas"), 2, "12000.00", "600.00", "100.00", "615.00", "715.00", text);
        assertCard(totals.get("tomadas"), 2, "4000.00", "140.00", "90.00", "330.00", "420.00", text);
    }

    private void assertCard(JsonNode card, int count, String service, String iss, String issWithheld, String federal, String total,
                            String pdfText) {
        assertThat(card.get("count").asInt()).isEqualTo(count);
        assertThat(card.get("valorServico").decimalValue()).isEqualByComparingTo(service);
        assertThat(card.get("valorIss").decimalValue()).isEqualByComparingTo(iss);
        assertThat(card.get("issRetido").decimalValue()).isEqualByComparingTo(issWithheld);
        assertThat(card.get("federaisRetidos").decimalValue()).isEqualByComparingTo(federal);
        assertThat(card.get("totalRetido").decimalValue()).isEqualByComparingTo(total);
        for (String value : new String[]{service, iss, issWithheld, total}) {
            assertThat(pdfText).contains(String.format(Locale.of("pt", "BR"), "%,.2f", new BigDecimal(value)));
        }
    }

    @Test
    void ctNr02AHalfMonthHasItsTitleFileNameAndAnEmptyTakenSection() throws Exception {
        MvcResult result = report(admin, companyA, "2026-12-01", "2026-12-15");

        assertThat(ReformItSupport.status(result)).isEqualTo(200);
        assertThat(result.getResponse().getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"relatorio-nfse-2026-12-01_2026-12-15.pdf\"");
        assertThat(text(result.getResponse().getContentAsByteArray())).contains("01/12/2026 a 15/12/2026", "Nenhuma nota no período");
    }

    @Test
    void ctNr03AndCtNr04TheIntermediaryIsInformativeAndADeletedNoteNeverAppears() throws Exception {
        note(companyA, "5000", "THIRD_PARTY", "AUTHORIZED", LocalDateTime.of(2026, 12, 12, 9, 0), "800.00", "40.00", false,
                null, null, null, false, null, null, "NATIONAL", NATIONAL_XML);
        String deleted = note(companyA, "7777", "ISSUER", "AUTHORIZED", LocalDateTime.of(2026, 12, 8, 9, 0), "999.00", "9.00", false,
                null, null, null, false, null, null, "NATIONAL", NATIONAL_XML);
        jdbc.update("UPDATE fiscal_documents SET deleted = 1 WHERE id = ?", deleted);
        jdbc.update("DELETE FROM fiscal_documents WHERE company_id = ? AND number = '9002'", companyA); // keeps the period within the ceiling of 5

        String text = text(report(admin, companyA, "2026-12-01", "2026-12-31").getResponse().getContentAsByteArray());

        assertThat(text).contains("Outras participações (não somadas)", "800,00").doesNotContain("7777", "999,00");
    }

    @Test
    void caNr05ThePeriodIsRequiredAndBounded() throws Exception {
        MvcResult none = it.call(get(BASE + "/notas-servico/relatorio.pdf").param("companyId", companyA), admin);
        assertThat(ReformItSupport.status(none)).isEqualTo(400);
        assertThat(it.code(none)).isEqualTo("error.nfse.report.period.required");

        for (String[] period : new String[][]{{"2026-12-31", "2026-12-01"}, {"2026-01-01", "2027-02-06"}}) {
            MvcResult invalid = report(admin, companyA, period[0], period[1]);
            assertThat(ReformItSupport.status(invalid)).isEqualTo(400);
            assertThat(it.code(invalid)).isEqualTo("error.nfse.report.period.invalid");
        }
        MvcResult noCompany = it.call(get(BASE + "/notas-servico/relatorio.pdf").param("dataEmissaoInicio", "2026-12-01")
                .param("dataEmissaoFim", "2026-12-31"), admin);
        assertThat(ReformItSupport.status(noCompany)).isEqualTo(400);
        assertThat(it.code(noCompany)).isEqualTo("error.generic.bad.request");
    }

    @Test
    void caNr06TooManyNotesIs422WithCountAndMaxAtTheTop() throws Exception {
        note(companyA, "9100", "TAKER", "AUTHORIZED", LocalDateTime.of(2026, 12, 21, 9, 0), "1.00", "0.05", false,
                null, null, null, false, null, null, "NATIONAL", NATIONAL_XML);

        MvcResult result = report(admin, companyA, "2026-12-01", "2026-12-31");

        assertThat(ReformItSupport.status(result)).isEqualTo(422);
        JsonNode body = it.body(result);
        assertThat(body.get("code").asText()).isEqualTo("error.nfse.report.too.large");
        assertThat(body.get("count").asInt()).isEqualTo(6);
        assertThat(body.get("max").asInt()).isEqualTo(5);
        assertThat(body.get("message").asText()).contains("6").contains("5");
    }

    @Test
    void caNr08AnotherFirmOrAFiscalOutsideThePortfolioGetsA404() throws Exception {
        for (Object[] caller : new Object[][]{{adminE2, companyA}, {fiscalNoPortfolio, companyA}, {fiscal, companyA2}}) {
            MvcResult result = report((String) caller[0], (String) caller[1], "2026-12-01", "2026-12-31");
            assertThat(ReformItSupport.status(result)).isEqualTo(404);
            assertThat(it.code(result)).isEqualTo("error.Company.not.found");
        }
    }

    // ================================================================== helpers

    private MvcResult report(String token, String company, String from, String to) throws Exception {
        return it.call(get(BASE + "/notas-servico/relatorio.pdf").param("companyId", company).param("dataEmissaoInicio", from)
                .param("dataEmissaoFim", to), token);
    }

    private static String text(byte[] pdf) throws IOException {
        PdfReader reader = new PdfReader(pdf);
        StringBuilder all = new StringBuilder();
        PdfTextExtractor extractor = new PdfTextExtractor(reader);
        for (int page = 1; page <= reader.getNumberOfPages(); page++) {
            all.append(extractor.getTextFromPage(page)).append('\n');
        }
        return all.toString();
    }

    private String note(String company, String number, String role, String status, LocalDateTime issuedAt, String service, String iss,
                        boolean issWithheld, String irrf, String pis, String cofins, boolean pisCofinsWithheld, String csll,
                        String inss, String layout, String xml) {
        String id = UUID.randomUUID().toString();
        String path = storage.store(UUID.fromString(company), "nfse-" + (serial++) + "-" + number, xml.getBytes(StandardCharsets.UTF_8));
        boolean taker = "TAKER".equals(role);
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                        + " access_key, number, xml_file_path, direction, status, issue_date, company_role, metadata_version, issuer_document,"
                        + " issuer_document_type, issuer_name, recipient_document, recipient_document_type, recipient_name, total_amount,"
                        + " nfse_competence, nfse_layout, nfse_incidence_city_code, iss_amount, iss_withheld, withheld_iss_amount,"
                        + " withheld_irrf_amount, pis_amount, cofins_amount, nfse_pis_cofins_withheld, withheld_csll_amount, withheld_inss_amount)"
                        + " VALUES (?, 0, ?, 'it', 'NFSE', 'SIEG', ?, ?, ?, ?, ?, ?, ?, ?, 6, ?, 'CNPJ', ?, ?, ?, ?, ?, ?, ?, '2611606', ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, Timestamp.valueOf(NOW), company, "ITNFSE-" + id, number, path, taker ? "INBOUND" : ("ISSUER".equals(role) ? "OUTBOUND" : null),
                status, Timestamp.valueOf(issuedAt), role, taker ? "33444555000181" : "11222333000181",
                taker ? "Prestador Exemplo Ltda" : "Empresa Exemplo Servicos Ltda", taker ? "11222333000181" : "11144477735",
                taker ? "CNPJ" : "CPF", taker ? "Empresa Exemplo Servicos Ltda" : "Tomador Exemplo", new BigDecimal(service),
                Date.valueOf(issuedAt.toLocalDate()), layout, new BigDecimal(iss), issWithheld, issWithheld ? new BigDecimal(iss) : null,
                irrf == null ? null : new BigDecimal(irrf), pis == null ? null : new BigDecimal(pis),
                cofins == null ? null : new BigDecimal(cofins), pisCofinsWithheld, csll == null ? null : new BigDecimal(csll),
                inss == null ? null : new BigDecimal(inss));
        return id;
    }
}
