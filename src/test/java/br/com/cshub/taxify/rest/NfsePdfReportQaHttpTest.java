package br.com.cshub.taxify.rest;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA (Q-01 to Q-03) of "Ver PDF da NFS-e" and "Relatorio de NFS-e em PDF" by real HTTP (random port, java.net.http): the
 * CT-NR-01 numbers against {@code /totais}, the PDF of both layouts (notice, CANCELADA on every page, only tags the XML
 * carries, Recife time, masked CPF, no phone/e-mail), isolation, permissions, blocked firm, refusals, a volume of 10,000
 * notes (constant number of SELECTs, p50/p95, 429 under parallel load) and a log check for sensitive data. The PDFs
 * are written to {@code qa.nfse.out} (default target/qa-nfse-pdf) for the visual check. Fictitious data, removed at the end.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class NfsePdfReportQaHttpTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 30, 9, 0);
    private static final Path OUT = Path.of(System.getProperty("qa.nfse.out", "target/qa-nfse-pdf"));
    private static final String KEY = "26116062112233300018100000000000012345678901234567";
    private static final String COMPANY_CNPJ = "11222333000181";

    private static final String NATIONAL_FULL = """
            <NFSe xmlns="http://www.sped.fazenda.gov.br/nfse"><infNFSe Id="NFS%s">
              <nNFSe>101</nNFSe><cLocIncid>2611606</cLocIncid>
              <emit><CNPJ>11222333000181</CNPJ><xNome>Empresa Exemplo Servicos Ltda</xNome><IM>SENTINELAIM</IM></emit>
              <valores><vBC>10000.00</vBC><pAliqAplic>5.00</pAliqAplic><vISSQN>500.00</vISSQN><vLiq>9000.00</vLiq></valores>
              <DPS><infDPS Id="D1"><nDPS>7777</nDPS><serie>SENTINELASERIE</serie><dhEmi>2027-01-01T00:30:00-02:00</dhEmi><dCompet>2026-12-01</dCompet><cLocEmi>2611606</cLocEmi>
                <toma><CPF>11144477735</CPF><xNome>Pessoa Exemplo</xNome><fone>81988887777</fone><email>pf@exemplo.test</email></toma>
                <interm><CNPJ>55444333000122</CNPJ><xNome>SENTINELAINTERM</xNome></interm>
                <serv><cServ><cTribNac>010101</cTribNac><cTribMun>001</cTribMun><xDescServ>Servico de teste</xDescServ></cServ><infoCompl><xInfComp>SENTINELACOMPL</xInfComp></infoCompl></serv>
                <valores><vServPrest><vServ>10000.00</vServ></vServPrest><vDedRed><vDR>0.50</vDR></vDedRed>
                  <trib><tribMun><tpRetISSQN>2</tpRetISSQN></tribMun>
                  <tribFed><vRetIRRF>150.00</vRetIRRF><vRetCSLL>100.00</vRetCSLL><vRetCP>330.00</vRetCP>
                    <piscofins><vPis>65.00</vPis><vCofins>300.00</vCofins><tpRetPisCofins>1</tpRetPisCofins></piscofins></tribFed></trib></valores>
              </infDPS></DPS></infNFSe></NFSe>
            """.formatted(KEY);
    private static final String NATIONAL_MIN = """
            <NFSe xmlns="http://www.sped.fazenda.gov.br/nfse"><infNFSe Id="NFS%s"><nNFSe>55</nNFSe>
              <emit><CNPJ>11222333000181</CNPJ><xNome>Empresa Exemplo Servicos Ltda</xNome></emit>
              <DPS><infDPS Id="D1"><cLocEmi>2611606</cLocEmi></infDPS></DPS></infNFSe></NFSe>
            """.formatted(KEY);
    private static final String ABRASF_V1 = """
            <?xml version="1.0" encoding="ISO-8859-1"?>
            <CompNfse xmlns="http://www.abrasf.org.br/nfse.xsd"><Nfse><InfNfse>
              <Numero>4567</Numero><CodigoVerificacao>ABC123</CodigoVerificacao><DataEmissao>2026-10-05T14:00:00</DataEmissao>
              <Servico><Valores><ValorServicos>2000.00</ValorServicos><IssRetido>1</IssRetido><ValorIssRetido>40.00</ValorIssRetido>
                <ValorIss>40.00</ValorIss><Aliquota>0.05</Aliquota><BaseCalculo>2000.00</BaseCalculo></Valores>
                <Discriminacao>Assessoria técnica à ação</Discriminacao></Servico>
              <PrestadorServico><RazaoSocial>Consultoria Exemplo ME</RazaoSocial><IdentificacaoPrestador><Cnpj>55444333000122</Cnpj></IdentificacaoPrestador></PrestadorServico>
              <TomadorServico><RazaoSocial>Tomador Exemplo PF</RazaoSocial><IdentificacaoTomador><CpfCnpj><Cpf>11144477735</Cpf></CpfCnpj></IdentificacaoTomador>
                <Contato><Telefone>81977776666</Telefone><Email>tomador@exemplo.test</Email></Contato></TomadorServico>
            </InfNfse></Nfse></CompNfse>
            """;
    private static final String ABRASF_V2 = """
            <CompNfse xmlns="http://www.abrasf.org.br/nfse.xsd"><Nfse versao="2.02"><InfNfse Id="n1">
              <Numero>88</Numero><DataEmissao>2026-12-02T10:00:00</DataEmissao>
              <ValoresNfse><BaseCalculo>100.00</BaseCalculo><Aliquota>5.00</Aliquota><ValorIss>5.00</ValorIss></ValoresNfse>
              <PrestadorServico><RazaoSocial>Consultoria Exemplo ME</RazaoSocial><Cnpj>55444333000122</Cnpj></PrestadorServico>
              <Servico><Valores><ValorServicos>100.00</ValorServicos></Valores><Discriminacao>Servico simples</Discriminacao></Servico>
              <TomadorServico><RazaoSocial>Tomador Exemplo Ltda</RazaoSocial></TomadorServico>
            </InfNfse></Nfse></CompNfse>
            """;

    @LocalServerPort
    private int port;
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

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private ReformItSupport it;
    private ListAppender<ILoggingEvent> logs;
    private String companyA;
    private String companyA2;
    private String companyB;
    private String companyZ;
    private String admin;
    private String fiscal;
    private String fiscalNoPortfolio;
    private String management;
    private String financial;
    private String adminE2;
    private String adminZ;
    private String natFull;
    private String abrasfV1;
    private int serial;
    private final List<String> extraCompanies = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "qanp");
        it.assumeLocalDatabase();
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        assertThat(url).startsWith("jdbc:mysql://localhost:");
        System.out.println("QA jdbc=" + url.replaceAll("\\?.*", ""));
        Files.createDirectories(OUT);
        logs = new ListAppender<>();
        logs.start();
        ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).addAppender(logs);

        String e1 = it.firm("Escritorio Exemplo", "ACTIVE");
        companyA = it.company(e1, "Empresa Exemplo Servicos Ltda", COMPANY_CNPJ, null);
        companyA2 = it.company(e1, "Outra Exemplo Ltda", ReformItSupport.randomCnpj(), null);
        String e2 = it.firm("Escritorio Dois", "ACTIVE");
        companyB = it.company(e2, "Empresa Dois Ltda", ReformItSupport.randomCnpj(), null);
        String firmZ = it.firm("Escritorio Bloqueado", "BLOCKED");
        companyZ = it.company(firmZ, "Empresa Bloqueada Ltda", ReformItSupport.randomCnpj(), null);

        natFull = note(companyA, "101", "ISSUER", "AUTHORIZED", at(12, 5, 10, 0), "10000.00", "500.00", false, "150.00", "65.00", "300.00",
                true, "100.00", null, "NATIONAL", NATIONAL_FULL);
        note(companyA, "102", "ISSUER", "AUTHORIZED", at(12, 10, 9, 0), "2000.00", "100.00", true, null, null, null, false, null, null,
                "NATIONAL", NATIONAL_MIN);
        note(companyA, "103", "ISSUER", "CANCELED", at(12, 15, 9, 0), "5000.00", "250.00", false, null, null, null, false, null, null,
                "NATIONAL", NATIONAL_FULL);
        note(companyA, "9001", "TAKER", "AUTHORIZED", at(12, 20, 9, 0), "3000.00", "90.00", true, null, "19.50", "90.00", false, null,
                "330.00", "NATIONAL", NATIONAL_MIN);
        note(companyA, "9002", "TAKER", "AUTHORIZED", at(12, 31, 23, 30), "1000.00", "50.00", false, null, null, null, false, null, null,
                "NATIONAL", NATIONAL_MIN);
        note(companyA, "9003", "TAKER", "AUTHORIZED", LocalDateTime.of(2027, 1, 1, 0, 0), "700.00", "35.00", false, null, null, null, false,
                null, null, "NATIONAL", NATIONAL_MIN);
        abrasfV1 = note(companyA2, "4567", "ISSUER", "AUTHORIZED", at(10, 5, 14, 0), "2000.00", "40.00", false, null, null, null, false,
                null, null, "ABRASF", ABRASF_V1);
        note(companyB, "1", "ISSUER", "AUTHORIZED", at(12, 5, 10, 0), "100.00", "5.00", false, null, null, null, false, null, null,
                "NATIONAL", NATIONAL_MIN);
        note(companyZ, "1", "ISSUER", "AUTHORIZED", at(12, 5, 10, 0), "100.00", "5.00", false, null, null, null, false, null, null,
                "NATIONAL", NATIONAL_MIN);

        it.user(e1, "admin", "ADMIN", null);
        it.portfolio(it.user(e1, "fiscal", "EMPLOYEE", "FISCAL"), companyA);
        it.user(e1, "fiscal.sem", "EMPLOYEE", "FISCAL");
        it.portfolio(it.user(e1, "gestao", "EMPLOYEE", "MANAGEMENT"), companyA);
        it.user(e1, "financeiro", "EMPLOYEE", "FINANCIAL");
        it.user(e2, "admin.e2", "ADMIN", null);
        it.user(firmZ, "admin.z", "ADMIN", null);
        admin = it.token("admin");
        fiscal = it.token("fiscal");
        fiscalNoPortfolio = it.token("fiscal.sem");
        management = it.token("gestao");
        financial = it.token("financeiro");
        adminE2 = it.token("admin.e2");
        adminZ = it.token("admin.z");
    }

    @AfterEach
    void tearDown() {
        try {
            if (logs != null) {
                ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).detachAppender(logs);
                List<String> sensitive = List.of(COMPANY_CNPJ, "11.222.333/0001-81", "Empresa Exemplo Servicos", "Pessoa Exemplo", "11144477735",
                        "exemplo.test", "81988887777", "55444333000122", "Tomador Exemplo", "Assessoria", "Servico de teste", KEY, "Bearer ", "eyJ");
                synchronized (logs.list) {
                    for (ILoggingEvent event : logs.list) {
                        String line = event.getFormattedMessage();
                        for (String value : sensitive) {
                            assertThat(line).as("log line leaks sensitive data: " + event.getLoggerName()).doesNotContain(value);
                        }
                    }
                }
            }
        } finally {
            for (String company : extraCompanies) {
                jdbc.update("DELETE FROM fiscal_documents WHERE company_id = ?", company);
            }
            if (it != null) {
                it.removeAll();
            }
        }
    }

    // ================================================================== PDF of the note

    @Test
    void nationalPdfHasOnlyTheTagsOfTheXmlAndNothingElse() throws Exception {
        HttpResponse<byte[]> r = get("/notas-servico/" + natFull + "/pdf", fiscal);
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.headers().firstValue("Content-Type")).hasValue("application/pdf");
        assertThat(r.headers().firstValue("Content-Disposition")).hasValue("inline; filename=\"nfse-101.pdf\"");
        assertThat(r.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        Files.write(OUT.resolve("nfse-nacional.pdf"), r.body());
        String text = text(r.body());
        Files.writeString(OUT.resolve("nfse-nacional.txt"), text);
        assertThat(text).contains("NFS-e — visualização (padrão nacional)", "Não substitui a NFS-e", "Retido (2)", "500,00", "10.000,00",
                        "31/12/2026 23:30:00", "***.444.777-**", "11.222.333/0001-81", "2611 6062 1122", "150,00", "100,00", "330,00", "65,00",
                        "300,00", "0,50")
                .doesNotContainIgnoringCase("danfse").doesNotContain("81988887777", "exemplo.test", "CANCELADA")
                .doesNotContain("SENTINELA", "7777");
    }

    @Test
    void nationalWithoutValuesDoesNotInventAnyZero() throws Exception {
        String minimal = note(companyA, "55", "ISSUER", "AUTHORIZED", at(12, 6, 9, 0), "1.00", "0.05", false, null, null, null, false, null,
                null, "NATIONAL", NATIONAL_MIN);
        String text = text(get("/notas-servico/" + minimal + "/pdf", admin).body());
        assertThat(text).doesNotContain("0,00").doesNotContain("Valor do serviço", "ISS", "Retenção");
    }

    @Test
    void abrasfV1PdfCarriesRateAsInTheXmlRetentionMaskedCpfAndLatin1Text() throws Exception {
        HttpResponse<byte[]> r = get("/notas-servico/" + abrasfV1 + "/pdf", admin);
        assertThat(r.statusCode()).isEqualTo(200);
        Files.write(OUT.resolve("nfse-abrasf.pdf"), r.body());
        String text = text(r.body());
        Files.writeString(OUT.resolve("nfse-abrasf.txt"), text);
        assertThat(text).contains("Documento auxiliar gerado pelo Taxify — não substitui a NFS-e", "Alíquota (como no XML)", "0,05", "40,00",
                        "Sim", "***.444.777-**", "ABC123", "Assessoria técnica à ação", "55.444.333/0001-22")
                .doesNotContainIgnoringCase("danfse").doesNotContain("81977776666", "tomador@exemplo.test", "11144477735");
    }

    @Test
    void abrasfV2WithoutOptionalTagsHidesTheLabelsAndMinusCancellationByTheXmlTag() throws Exception {
        String plain = note(companyA, "88", "TAKER", "AUTHORIZED", at(12, 2, 10, 0), "100.00", "5.00", false, null, null, null, false, null,
                null, "ABRASF", ABRASF_V2);
        String text = text(get("/notas-servico/" + plain + "/pdf", admin).body());
        assertThat(text).doesNotContain("Código de verificação", "Município gerador", "CANCELADA", "Deduções", "Valor líquido", "ISS retido");

        String canceledByXml = note(companyA, "89", "TAKER", "AUTHORIZED", at(12, 2, 11, 0), "100.00", "5.00", false, null, null, null, false,
                null, null, "ABRASF", ABRASF_V2.replace("</Nfse>", "</Nfse><NfseCancelamento/>"));
        assertThat(text(get("/notas-servico/" + canceledByXml + "/pdf", admin).body())).contains("CANCELADA");
    }

    @Test
    void canceledNoteHasTheMarkOnEveryPageAndLongTextIsCutWithNotice() throws Exception {
        String longText = "Linha de servico exemplo numero um. ".repeat(700); // ~25,200 characters
        assertThat(longText.length()).isGreaterThan(25_000);
        String xml = ABRASF_V2.replace("Servico simples", longText);
        String big = note(companyA, "90", "ISSUER", "CANCELED", at(12, 3, 9, 0), "100.00", "5.00", false, null, null, null, false, null, null,
                "ABRASF", xml);
        HttpResponse<byte[]> r = get("/notas-servico/" + big + "/pdf", admin);
        assertThat(r.statusCode()).isEqualTo(200);
        Files.write(OUT.resolve("nfse-cancelada-longa.pdf"), r.body());
        PdfReader reader = new PdfReader(r.body());
        assertThat(reader.getNumberOfPages()).isGreaterThan(1);
        PdfTextExtractor extractor = new PdfTextExtractor(reader);
        StringBuilder all = new StringBuilder();
        for (int page = 1; page <= reader.getNumberOfPages(); page++) {
            String pageText = extractor.getTextFromPage(page);
            assertThat(pageText).as("page " + page).contains("CANCELADA").contains("não substitui a NFS-e");
            all.append(pageText);
        }
        assertThat(all).contains("(texto cortado na visualização; veja o XML)");
    }

    @Test
    void fileProblemsAreAnswered409And422WithoutLeakingAndOddNumbersGiveASafeFileName() throws Exception {
        String purged = note(companyA, "800", "ISSUER", "AUTHORIZED", at(12, 6, 9, 0), "1.00", "0.05", false, null, null, null, false, null,
                null, "NATIONAL", NATIONAL_MIN);
        jdbc.update("UPDATE fiscal_documents SET xml_file_path = 'xml/expurgado.xml' WHERE id = ?", purged);
        HttpResponse<byte[]> gone = get("/notas-servico/" + purged + "/pdf", admin);
        assertThat(gone.statusCode()).isEqualTo(409);
        assertThat(code(gone)).isEqualTo("error.nfse.pdf.xml.unavailable");
        assertThat(new String(gone.body(), StandardCharsets.UTF_8)).doesNotContain("Exception", "at br.com", "xml/expurgado");

        for (String junk : new String[]{"\u0001\u0002 not xml ÿ", "<NFSe><infNFSe", "<a/>", "<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><a>&e;</a>"}) {
            String corrupted = note(companyA, "802", "ISSUER", "AUTHORIZED", at(12, 6, 9, 0), "1.00", "0.05", false, null, null, null, false,
                    null, null, "NATIONAL", junk);
            HttpResponse<byte[]> bad = get("/notas-servico/" + corrupted + "/pdf", admin);
            assertThat(bad.statusCode()).as(junk).isEqualTo(422);
            assertThat(code(bad)).isEqualTo("error.nfse.pdf.unreadable");
            assertThat(new String(bad.body(), StandardCharsets.UTF_8)).doesNotContain("passwd", "Exception");
        }
        String odd = note(companyA, "1%';--\r\n\"/\\", "ISSUER", "AUTHORIZED", at(12, 6, 9, 0), "1.00", "0.05", false, null,
                null, null, false, null, null, "NATIONAL", NATIONAL_MIN);
        HttpResponse<byte[]> r = get("/notas-servico/" + odd + "/pdf", admin);
        assertThat(r.statusCode()).isEqualTo(200);
        String disposition = r.headers().firstValue("Content-Disposition").orElseThrow();
        assertThat(disposition).matches("inline; filename=\"nfse-[A-Za-z0-9]+\\.pdf\"");
    }

    @Test
    void accessIsolationPermissionsAndBlockedFirm() throws Exception {
        String url = "/notas-servico/" + natFull + "/pdf";
        assertThat(get(url, null).statusCode()).isEqualTo(401);
        for (String token : new String[]{adminE2, fiscalNoPortfolio}) {
            HttpResponse<byte[]> r = get(url, token);
            assertThat(r.statusCode()).isEqualTo(404);
            assertThat(code(r)).isEqualTo("error.Company.not.found");
        }
        assertThat(get("/notas-servico/" + abrasfV1 + "/pdf", fiscal).statusCode()).isEqualTo(404);
        assertThat(get(url, financial).statusCode()).isEqualTo(403);
        assertThat(get(url, management).statusCode()).isEqualTo(200);
        String blocked = jdbc.queryForObject("SELECT id FROM fiscal_documents WHERE company_id = ?", String.class, companyZ);
        assertThat(get("/notas-servico/" + blocked + "/pdf", adminZ).statusCode()).isEqualTo(200);
        assertThat(get("/notas-servico/not-a-uuid/pdf", admin).statusCode()).isEqualTo(400);
        assertThat(get("/notas-servico/" + UUID.randomUUID() + "/pdf", admin).statusCode()).isEqualTo(400);
    }

    // ================================================================== report

    @Test
    void reportOfDecember2026MatchesTheSpecNumbersAndTheCards() throws Exception {
        HttpResponse<byte[]> r = report(fiscal, companyA, "2026-12-01", "2026-12-31");
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.headers().firstValue("Content-Disposition")).hasValue("attachment; filename=\"relatorio-nfse-2026-12.pdf\"");
        assertThat(r.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        Files.write(OUT.resolve("relatorio-nfse.pdf"), r.body());
        String text = text(r.body());
        Files.writeString(OUT.resolve("relatorio-nfse.txt"), text);
        assertThat(text).contains("Relatório de NFS-e: Dezembro/2026", "Prestadas", "Tomadas", "Canceladas (não somadas)", "Total geral",
                        "Como os totais foram calculados", "Página 1", "11.222.333/0001-81", "Empresa Exemplo Servicos Ltda")
                .doesNotContain("9003").doesNotContain("19,50");
        assertThat(text).containsPattern("Gerado em \\d{2}/\\d{2}/\\d{4} \\d{2}:\\d{2} \\(horário de Recife\\)");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("Gerado em (\\d{2}/\\d{2}/\\d{4} \\d{2}:\\d{2})").matcher(text);
        assertThat(m.find()).isTrue();
        LocalDateTime shown = LocalDateTime.parse(m.group(1), java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"));
        assertThat(Duration.between(shown, LocalDateTime.now(ZoneId.of("America/Recife"))).abs()).isLessThan(Duration.ofMinutes(5));
        // rows of the three summary lines: count, service, ISS, ISS withheld, IRRF, PIS, COFINS, CSLL, INSS, total
        assertThat(rowAfter(text, "Prestadas", "2 12.000,00 600,00 100,00 150,00 65,00 300,00 100,00 0,00 715,00")).isTrue();
        assertThat(rowAfter(text, "Tomadas", "2 4.000,00 140,00 90,00 0,00 0,00 0,00 0,00 330,00 420,00")).isTrue();
        assertThat(rowAfter(text, "Total geral", "4 16.000,00 740,00 190,00 150,00 65,00 300,00 100,00 330,00 1.135,00")).isTrue();

        JsonNode totals = json.readTree(post("/notas-servico/totais", fiscal,
                "{\"companyId\":\"" + companyA + "\",\"dataEmissaoInicio\":\"2026-12-01\",\"dataEmissaoFim\":\"2026-12-31\"}").body());
        assertThat(totals.get("prestadas").get("totalRetido").decimalValue()).isEqualByComparingTo("715.00");
        assertThat(totals.get("tomadas").get("totalRetido").decimalValue()).isEqualByComparingTo("420.00");
        assertThat(totals.get("prestadas").get("federaisRetidos").decimalValue()).isEqualByComparingTo("615.00");
        assertThat(totals.get("tomadas").get("federaisRetidos").decimalValue()).isEqualByComparingTo("330.00");
        assertThat(totals.get("prestadas").get("valorServico").decimalValue()).isEqualByComparingTo("12000.00");
        assertThat(totals.get("tomadas").get("valorIss").decimalValue()).isEqualByComparingTo("140.00");
    }

    @Test
    void periodEdgesThirdPartyDeletedAndAllRefusals() throws Exception {
        note(companyA, "5000", "THIRD_PARTY", "AUTHORIZED", at(12, 12, 9, 0), "800.00", "40.00", false, null, null, null, false, null, null,
                "NATIONAL", NATIONAL_MIN);
        String deleted = note(companyA, "7777", "ISSUER", "AUTHORIZED", at(12, 8, 9, 0), "999.00", "9.00", false, null, null, null, false,
                null, null, "NATIONAL", NATIONAL_MIN);
        jdbc.update("UPDATE fiscal_documents SET deleted = 1 WHERE id = ?", deleted);
        String text = text(report(admin, companyA, "2026-12-01", "2026-12-31").body());
        assertThat(text).contains("Outras participações (não somadas)", "800,00").doesNotContain("7777", "999,00");
        // 31/12 23:30 is in, 01/01 00:00 is out; half month and the new year boundary
        assertThat(text(report(admin, companyA, "2026-12-01", "2026-12-15").body())).contains("01/12/2026 a 15/12/2026", "Nenhuma nota no período");
        HttpResponse<byte[]> january = report(admin, companyA, "2027-01-01", "2027-01-31");
        assertThat(january.headers().firstValue("Content-Disposition")).hasValue("attachment; filename=\"relatorio-nfse-2027-01.pdf\"");
        assertThat(text(january.body())).contains("9003").doesNotContain("9002");
        assertThat(report(admin, companyA, "2026-12-01", "2026-12-15").headers().firstValue("Content-Disposition"))
                .hasValue("attachment; filename=\"relatorio-nfse-2026-12-01_2026-12-15.pdf\"");
        assertThat(report(admin, companyA, "2026-01-01", "2026-12-31").statusCode()).isEqualTo(200); // 365 days
        assertThat(report(admin, companyA, "2024-01-01", "2024-12-31").statusCode()).isEqualTo(200); // leap year, 366 days
        assertThat(report(admin, companyA, "2024-01-01", "2025-01-01").statusCode()).isEqualTo(400); // 367 days

        HttpResponse<byte[]> none = get("/notas-servico/relatorio.pdf?companyId=" + companyA, admin);
        assertThat(none.statusCode()).isEqualTo(400);
        assertThat(code(none)).isEqualTo("error.nfse.report.period.required");
        for (String[] p : new String[][]{{"2026-12-31", "2026-12-01"}, {"2026-01-01", "2027-02-06"}}) {
            HttpResponse<byte[]> invalid = report(admin, companyA, p[0], p[1]);
            assertThat(invalid.statusCode()).isEqualTo(400);
            assertThat(code(invalid)).isEqualTo("error.nfse.report.period.invalid");
        }
        assertThat(get("/notas-servico/relatorio.pdf?dataEmissaoInicio=2026-12-01&dataEmissaoFim=2026-12-31", admin).statusCode()).isEqualTo(400);
        assertThat(get("/notas-servico/relatorio.pdf?companyId=xx%27%20OR%201%3D1&dataEmissaoInicio=2026-12-01&dataEmissaoFim=2026-12-31", admin)
                .statusCode()).isEqualTo(400);
        assertThat(get("/notas-servico/relatorio.pdf?companyId=" + companyA + "&dataEmissaoInicio=%25&dataEmissaoFim=2026-12-31", admin)
                .statusCode()).isEqualTo(400);
    }

    @Test
    void reportIsolationPermissionsAndBlockedFirmGetsTheSamePdf() throws Exception {
        assertThat(report(null, companyA, "2026-12-01", "2026-12-31").statusCode()).isEqualTo(401);
        for (Object[] caller : new Object[][]{{adminE2, companyA}, {fiscalNoPortfolio, companyA}, {fiscal, companyA2}}) {
            HttpResponse<byte[]> r = report((String) caller[0], (String) caller[1], "2026-12-01", "2026-12-31");
            assertThat(r.statusCode()).isEqualTo(404);
            assertThat(code(r)).isEqualTo("error.Company.not.found");
        }
        assertThat(report(financial, companyA, "2026-12-01", "2026-12-31").statusCode()).isEqualTo(403);
        assertThat(report(management, companyA, "2026-12-01", "2026-12-31").statusCode()).isEqualTo(200);
        HttpResponse<byte[]> blocked = report(adminZ, companyZ, "2026-12-01", "2026-12-31");
        assertThat(blocked.statusCode()).isEqualTo(200);
        assertThat(text(blocked.body())).contains("Relatório de NFS-e: Dezembro/2026");
        // the platform-visible data of the other firm never shows in this firm's report
        assertThat(text(report(admin, companyA, "2026-12-01", "2026-12-31").body())).doesNotContain("Empresa Dois").doesNotContain("Bloqueada");
    }

    @Test
    void volumeOf10000NotesKeepsTheSelectsConstantAndRefusesOnlyWithBusyOr422() throws Exception {
        String big = seedVolume(10_000);
        long smallSelects = selectsOf(() -> report(admin, companyA, "2026-12-01", "2026-12-31"));
        long bigSelects = selectsOf(() -> report(admin, big, "2026-12-01", "2026-12-31"));
        System.out.println("QA Com_select small=" + smallSelects + " big=" + bigSelects);
        assertThat(bigSelects).isEqualTo(smallSelects);

        List<Long> times = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            long t = System.nanoTime();
            HttpResponse<byte[]> r = report(admin, big, "2026-12-01", "2026-12-31");
            times.add((System.nanoTime() - t) / 1_000_000);
            assertThat(r.statusCode()).isEqualTo(200);
            if (i == 0) {
                Files.write(OUT.resolve("relatorio-10mil.pdf"), r.body());
                System.out.println("QA report10k bytes=" + r.body().length + " pages=" + new PdfReader(r.body()).getNumberOfPages());
            }
        }
        Collections.sort(times);
        System.out.println("QA report10k ms p50=" + times.get(times.size() / 2) + " p95=" + times.get((int) Math.ceil(times.size() * 0.95) - 1)
                + " max=" + times.getLast());
        assertThat(times.get((int) Math.ceil(times.size() * 0.95) - 1)).isLessThan(10_000);

        // one more than the ceiling: 422 with count and max
        seedVolume(0);
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id, access_key,"
                + " number, xml_file_path, status, metadata_version, issuer_document, issuer_document_type, issuer_name, recipient_document,"
                + " recipient_document_type, recipient_name, total_amount, nfse_layout, company_role, direction, issue_date)"
                + " SELECT UUID(), 0, created_date, 'qa', document_type, source_system, company_id, CONCAT('X', UUID()), 'x', xml_file_path, status,"
                + " metadata_version, issuer_document, issuer_document_type, issuer_name, recipient_document, recipient_document_type,"
                + " recipient_name, total_amount, nfse_layout, company_role, direction, issue_date FROM fiscal_documents WHERE company_id = ? LIMIT 1",
                big);
        HttpResponse<byte[]> tooLarge = report(admin, big, "2026-12-01", "2026-12-31");
        assertThat(tooLarge.statusCode()).isEqualTo(422);
        JsonNode body = json.readTree(tooLarge.body());
        assertThat(body.get("code").asText()).isEqualTo("error.nfse.report.too.large");
        assertThat(body.get("count").asInt()).isEqualTo(10_001);
        assertThat(body.get("max").asInt()).isEqualTo(10_000);
        jdbc.update("DELETE FROM fiscal_documents WHERE company_id = ? AND access_key LIKE 'X%'", big);

        // 8 at once on a 10,000-note company: ceiling of 2 per instance -> some 429, never 5xx, and the semaphore is released
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                calls.add(pool.submit(() -> report(admin, big, "2026-12-01", "2026-12-31").statusCode()));
            }
            int ok = 0;
            int busy = 0;
            for (Future<Integer> call : calls) {
                int status = call.get();
                assertThat(status).isIn(200, 429);
                if (status == 200) {
                    ok++;
                } else {
                    busy++;
                }
            }
            System.out.println("QA concurrent 8 => 200:" + ok + " 429:" + busy);
            assertThat(ok).isGreaterThanOrEqualTo(2);
            assertThat(busy).isGreaterThanOrEqualTo(1);
        } finally {
            pool.shutdown();
        }
        assertThat(report(admin, big, "2026-12-01", "2026-12-31").statusCode()).isEqualTo(200);
        HttpResponse<byte[]> sample = report(admin, companyA, "2026-12-01", "2026-12-31");
        assertThat(sample.statusCode()).isEqualTo(200);
        long perNote = selectsOf(() -> get("/notas-servico/" + natFull + "/pdf", admin));
        System.out.println("QA Com_select per pdf of the note=" + perNote);
        List<Long> pdfTimes = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            long t = System.nanoTime();
            assertThat(get("/notas-servico/" + natFull + "/pdf", admin).statusCode()).isEqualTo(200);
            pdfTimes.add((System.nanoTime() - t) / 1_000_000);
        }
        Collections.sort(pdfTimes);
        System.out.println("QA pdf-nota ms p50=" + pdfTimes.get(15) + " p95=" + pdfTimes.get(28));
        // the logs line of a refusal and of a generation carry only ids and counts (checked by the @AfterEach)
        synchronized (logs.list) {
            assertThat(logs.list.stream().map(ILoggingEvent::getFormattedMessage))
                    .anyMatch(m -> m.startsWith("nfse.report refused company=") && m.contains("reason=BUSY"))
                    .anyMatch(m -> m.startsWith("nfse.report generated company="))
                    .anyMatch(m -> m.startsWith("nfse.pdf generated id="));
        }
    }

    // ================================================================== helpers

    private String seedVolume(int count) {
        String firm = jdbc.queryForObject("SELECT accounting_firm_id FROM companies WHERE id = ?", String.class, companyA);
        String company = it.company(firm, "Empresa Volume Ltda", ReformItSupport.randomCnpj(), null);
        extraCompanies.add(company);
        List<Object[]> batch = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String id = UUID.randomUUID().toString();
            boolean issuer = i % 2 == 0;
            batch.add(new Object[]{id, Timestamp.valueOf(NOW), company, "QAVOL-" + id, String.valueOf(i + 1),
                    issuer ? "ISSUER" : "TAKER", issuer ? "OUTBOUND" : "INBOUND",
                    Timestamp.valueOf(LocalDateTime.of(2026, 12, 1, 0, 0).plusMinutes(i * 4L)), new BigDecimal(100 + i % 50), i % 7 == 0});
        }
        jdbc.batchUpdate("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                + " access_key, number, xml_file_path, status, metadata_version, issuer_document, issuer_document_type, issuer_name,"
                + " recipient_document, recipient_document_type, recipient_name, total_amount, iss_amount, iss_withheld,"
                + " nfse_pis_cofins_withheld, nfse_layout, nfse_incidence_city_code, company_role, direction, issue_date, withheld_irrf_amount)"
                + " VALUES (?, 0, ?, 'qa', 'NFSE', 'SIEG', ?, ?, ?, 'xml/x.xml', 'AUTHORIZED', 6, '11222333000181', 'CNPJ',"
                + " 'Prestador Ficticio', '44555666000199', 'CNPJ', 'Tomador Ficticio', ?, 5.00, 0, 0, 'NATIONAL', '2611606', ?, ?, ?, 1.50)",
                batch.stream().map(a -> new Object[]{a[0], a[1], a[2], a[3], a[4], a[8], a[5], a[6], a[7]}).toList());
        return company;
    }

    private long selectsOf(Callable<?> call) throws Exception {
        long before = selects();
        call.call();
        return selects() - before - 1; // minus the SHOW STATUS read itself is not a Com_select; kept for the SELECT that reads it
    }

    private long selects() {
        return Long.parseLong(String.valueOf(jdbc.queryForList("SHOW GLOBAL STATUS LIKE 'Com_select'").get(0).get("Value")));
    }

    private static boolean rowAfter(String text, String label, String numbers) {
        String wanted = numbers.replace(" ", "");
        return java.util.Arrays.stream(text.split("\n")).anyMatch(l -> l.trim().startsWith(label) && l.replace(" ", "").contains(wanted));
    }

    private HttpResponse<byte[]> report(String token, String company, String from, String to) throws Exception {
        return get("/notas-servico/relatorio.pdf?companyId=" + company + "&dataEmissaoInicio=" + from + "&dataEmissaoFim=" + to, token);
    }

    private HttpResponse<byte[]> get(String path, String bearer) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service" + ReformItSupport.BASE + path))
                .timeout(Duration.ofSeconds(120));
        if (bearer != null) {
            b.header("Authorization", "Bearer " + bearer);
        }
        return http.send(b.GET().build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<byte[]> post(String path, String bearer, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service" + ReformItSupport.BASE + path))
                .header("Authorization", "Bearer " + bearer).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private String code(HttpResponse<byte[]> r) throws Exception {
        return json.readTree(r.body()).get("code").asText();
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

    private static LocalDateTime at(int month, int day, int hour, int minute) {
        return LocalDateTime.of(2026, month, day, hour, minute);
    }

    private String note(String company, String number, String role, String status, LocalDateTime issuedAt, String service, String iss,
                        boolean issWithheld, String irrf, String pis, String cofins, boolean pisCofinsWithheld, String csll,
                        String inss, String layout, String xml) {
        String id = UUID.randomUUID().toString();
        Charset charset = xml.contains("ISO-8859-1") ? StandardCharsets.ISO_8859_1 : StandardCharsets.UTF_8;
        String path = storage.store(UUID.fromString(company), "nfse-" + (serial++) + "-qa", xml.getBytes(charset));
        boolean taker = "TAKER".equals(role);
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                        + " access_key, number, xml_file_path, direction, status, issue_date, company_role, metadata_version, issuer_document,"
                        + " issuer_document_type, issuer_name, recipient_document, recipient_document_type, recipient_name, total_amount,"
                        + " nfse_competence, nfse_layout, nfse_incidence_city_code, iss_amount, iss_withheld, withheld_iss_amount,"
                        + " withheld_irrf_amount, pis_amount, cofins_amount, nfse_pis_cofins_withheld, withheld_csll_amount, withheld_inss_amount)"
                        + " VALUES (?, 0, ?, 'qa', 'NFSE', 'SIEG', ?, ?, ?, ?, ?, ?, ?, ?, 6, ?, 'CNPJ', ?, ?, ?, ?, ?, ?, ?, '2611606', ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, Timestamp.valueOf(NOW), company, "QANFSE-" + id, number, path,
                taker ? "INBOUND" : ("ISSUER".equals(role) ? "OUTBOUND" : null), status, Timestamp.valueOf(issuedAt), role,
                taker ? "33444555000181" : COMPANY_CNPJ, taker ? "Prestador Exemplo Ltda" : "Empresa Exemplo Servicos Ltda",
                taker ? COMPANY_CNPJ : "11144477735", taker ? "CNPJ" : "CPF", taker ? "Empresa Exemplo Servicos Ltda" : "Tomador Exemplo",
                new BigDecimal(service), Date.valueOf(issuedAt.toLocalDate()), layout, new BigDecimal(iss), issWithheld,
                issWithheld ? new BigDecimal(iss) : null, irrf == null ? null : new BigDecimal(irrf), pis == null ? null : new BigDecimal(pis),
                cofins == null ? null : new BigDecimal(cofins), pisCofinsWithheld, csll == null ? null : new BigDecimal(csll),
                inss == null ? null : new BigDecimal(inss));
        return id;
    }
}
