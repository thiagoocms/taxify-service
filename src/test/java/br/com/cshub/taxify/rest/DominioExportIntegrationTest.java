package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Exportação das entradas para o Domínio (spec 2026-12-07) end to end on the local MySQL, with the fictitious scenario of
 * section 13: company E (11.222.333/0001-81, PE) of firm E1 with the notes 9001 to 9013 of the suppliers F1 (RN) and F2
 * (PE), company G of the same firm, firm E2 and a blocked firm Z. The layout codes below are TEST values - the real ones
 * come from the homologation (D-DOM-01). Fictitious data, removed at the end.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {"taxify.dominio-export.enabled=true", "taxify.dominio-export.layout.species-code-nfe=36",
        "taxify.dominio-export.layout.situation-code-regular=0", "taxify.dominio-export.layout.tax-code-icms=1",
        "taxify.dominio-export.layout.tax-code-ipi=2", "taxify.dominio-export.layout.tax-code-icms-st=3"})
@ExtendWith(OutputCaptureExtension.class)
class DominioExportIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 7, 9, 0);
    private static final String EXPORTS = BASE + "/dominio-exports";
    private static final String F1 = "11444777000161";
    private static final String F2 = "12345678000195";
    private static final Charset WIN = Charset.forName("windows-1252");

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
    private String e1;
    private String companyE;
    private String companyG;
    private String companyZ;
    private String admin;
    private String fiscal;
    private String fiscalWithoutE;
    private String adminE2;
    private String adminZ;
    private String retifiedPath;
    private String retifiedOriginalPath;
    private int keySerial = 0;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "itdm");
        it.assumeLocalDatabase();
        e1 = it.firm("Escritório Exemplo", "ACTIVE");
        companyE = it.company(e1, "Comércio Exemplo Ltda", "11222333000181", null);
        companyG = it.company(e1, "Outra Exemplo Ltda", ReformItSupport.randomCnpj(), null);
        String e2 = it.firm("Escritório Dois", "ACTIVE");
        it.company(e2, "Empresa Dois Ltda", ReformItSupport.randomCnpj(), null);
        String zFirm = it.firm("Escritório Bloqueado", "BLOCKED");
        companyZ = it.company(zFirm, "Empresa Bloqueada Ltda", ReformItSupport.randomCnpj(), null);

        it.user(e1, "admin", "ADMIN", null);
        String fiscalUser = it.user(e1, "fiscal1", "EMPLOYEE", "FISCAL");
        it.portfolio(fiscalUser, companyE);
        it.user(e1, "fiscal2", "EMPLOYEE", "FISCAL");
        it.user(e2, "admin.e2", "ADMIN", null);
        it.user(zFirm, "admin.z", "ADMIN", null);
        admin = it.token("admin");
        fiscal = it.token("fiscal1");
        fiscalWithoutE = it.token("fiscal2");
        adminE2 = it.token("admin.e2");
        adminZ = it.token("admin.z");

        rules();
        notes();
        accumulators();
        blockedFirmData();
    }

    @AfterEach
    void tearDown() {
        if (it != null) {
            for (String company : new String[]{companyE, companyG, companyZ}) {
                if (company != null) {
                    jdbc.update("DELETE FROM product_fiscal_rules WHERE company_id = ?", company);
                }
            }
            it.removeAll();
        }
    }

    // ================================================================== scenario

    private void rules() {
        rule(companyE, "KIT-01", null, "2124");
        rule(companyE, "LUVA-01", F2, "1556");
        rule(companyE, "LUVA-01", null, "1102");
        rule(companyE, "LUVA-02", null, "1556");
        rule(companyE, "CABO-01", null, "5102");
        rule(companyE, "RET-01", null, "1556");
    }

    private void notes() throws Exception {
        // CT-01: F1, idDest 2, KIT-01 6124, vProd 1.000,00 + IPI 50,00 = 1.050,00
        note("9001", F1, "2", "2026-11-10T10:00", "AUTHORIZED", "RECIPIENT", null, List.of(xmlItem(1, "KIT-01", "6124", "1000.00", "50.00", "0.00")));
        // CT-02: same rule, F2, idDest 1, 5124 -> 1124
        note("9002", F2, "1", "2026-11-11T10:00", "AUTHORIZED", "RECIPIENT", null, List.of(xmlItem(1, "KIT-01", "5124", "300.00", "0.00", "0.00")));
        // CT-03: F2's own rule wins: 1556 (the general rule would give 1102)
        note("9003", F2, "1", "2026-11-12T10:00", "AUTHORIZED", "RECIPIENT", null, List.of(xmlItem(1, "LUVA-01", "5102", "200.00", "0.00", "0.00")));
        // CT-04: F1 has no rule of its own: general 1102 -> 2102
        note("9004", F1, "2", "2026-11-13T10:00", "AUTHORIZED", "RECIPIENT", null, List.of(xmlItem(1, "LUVA-01", "6102", "400.00", "0.00", "0.00")));
        // CT-05: the rule is registered with an exit CFOP
        note("9005", F1, "2", "2026-11-14T10:00", "AUTHORIZED", "RECIPIENT", null, List.of(xmlItem(1, "CABO-01", "6102", "100.00", "0.00", "0.00")));
        // CT-06: one item with rule, one without
        note("9006", F1, "2", "2026-11-15T10:00", "AUTHORIZED", "RECIPIENT", null,
                List.of(xmlItem(1, "KIT-01", "6124", "100.00", "0.00", "0.00"), xmlItem(2, "PARAF-8", "6102", "50.00", "0.00", "0.00")));
        // CT-07: canceled, own issue and an NFC-e
        note("9007", F1, "2", "2026-11-16T10:00", "CANCELED", "RECIPIENT", null, List.of(xmlItem(1, "KIT-01", "6124", "100.00", "0.00", "0.00")));
        note("9008", F1, "2", "2026-11-17T10:00", "AUTHORIZED", "ISSUER", null, List.of(xmlItem(1, "KIT-01", "1124", "100.00", "0.00", "0.00")));
        noteOfType("9009", "NFCE", "65", "2026-11-18T10:00");
        // CT-08: marked divergent
        note("9010", F1, "2", "2026-11-19T10:00", "AUTHORIZED", "RECIPIENT", "DIVERGENT", List.of(xmlItem(1, "KIT-01", "6124", "100.00", "0.00", "0.00")));
        // CT-09: rectified on 01/12 under the old rule; the rule is 1556 now
        String retified = note("9011", F2, "1", "2026-11-20T10:00", "AUTHORIZED", "RECIPIENT", null, List.of(xmlItem(1, "RET-01", "5102", "100.00", "0.00", "0.00")));
        retifiedOriginalPath = jdbc.queryForObject("SELECT xml_file_path FROM fiscal_documents WHERE id = ?", String.class, retified);
        retifiedPath = storage.store(UUID.fromString(companyE), "RECT" + retified, "<NFe>rectified-1102</NFe>".getBytes(StandardCharsets.UTF_8));
        jdbc.update("UPDATE fiscal_documents SET rectified_file_path = ?, last_rectification_checked_at = ? WHERE id = ?", retifiedPath,
                Timestamp.valueOf(LocalDateTime.of(2026, 12, 1, 9, 0)), retified);
        // CT-11: two CFOPs in one note: KIT-01 -> 2124 (1.000,00 + IPI 50,00) and LUVA-02 -> 2556 (500,00); vNF 1.550,00
        note("9012", F1, "2", "2026-11-21T10:00", "AUTHORIZED", "RECIPIENT", null,
                List.of(xmlItem(1, "KIT-01", "6124", "1000.00", "50.00", "0.00"), xmlItem(2, "LUVA-02", "6102", "500.00", "0.00", "0.00")));
        // CT-13: the last minutes of November enter; the first of December does not
        note("9013", F2, "1", "2026-11-30T23:30", "AUTHORIZED", "RECIPIENT", null, List.of(xmlItem(1, "KIT-01", "5124", "100.00", "0.00", "0.00")));
        note("9014", F2, "1", "2026-12-01T00:10", "AUTHORIZED", "RECIPIENT", null, List.of(xmlItem(1, "KIT-01", "5124", "100.00", "0.00", "0.00")));
    }

    private void accumulators() {
        accumulator(e1, null, "2124", "30");
        accumulator(e1, null, "1124", "31");
        accumulator(e1, null, "1556", "12");
        accumulator(e1, companyE, "1556", "15");
        accumulator(e1, null, "2102", "40");
        accumulator(e1, null, "2556", "13");
    }

    private void blockedFirmData() throws Exception {
        String zFirm = jdbc.queryForObject("SELECT accounting_firm_id FROM companies WHERE id = ?", String.class, companyZ);
        rule(companyZ, "KIT-01", null, "2124");
        note(companyZ, "9101", F1, "2", "2026-11-10T10:00", "AUTHORIZED", "RECIPIENT", null, List.of(xmlItem(1, "KIT-01", "6124", "100.00", "0.00", "0.00")));
        accumulator(zFirm, null, "2124", "30");
    }

    // ================================================================== preview (CT-01 to 13)

    @Test
    void thePreviewCountsWhatGoesAndWhyTheRestStaysOut() throws Exception {
        JsonNode preview = it.ok(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON).content(body(Map.of())), admin);
        assertThat(preview.get("companyId").asText()).isEqualTo(companyE);
        assertThat(preview.get("periodStart").asText()).isEqualTo("2026-11-01");
        assertThat(preview.get("notesInFilter").asLong()).isEqualTo(12); // 9001..9008, 9010..9013: the NFC-e and December are not here
        assertThat(preview.get("exportableNotes").asLong()).isEqualTo(7);
        assertThat(preview.get("exportableItems").asLong()).isEqualTo(8);
        assertThat(reasons(preview)).containsExactly("CANCELADA=1", "EMISSAO_PROPRIA=1", "DIVERGENTE=1", "SEM_REGRA=1", "REGRA_INVALIDA=1");
        assertThat(preview.get("limit").asInt()).isEqualTo(5000);

        List<String> cfops = new ArrayList<>();
        for (JsonNode line : preview.get("cfops")) {
            cfops.add(line.get("cfop").asText() + "/" + line.get("notes").asInt() + "/" + line.get("items").asInt() + "/"
                    + line.get("productsAmount").asText() + "/" + line.get("accumulatorCode").asText() + "/"
                    + line.get("accumulatorScope").asText());
        }
        assertThat(cfops).containsExactly("1124/2/2/400.00/31/FIRM", "1556/2/2/300.00/15/COMPANY", "2102/1/1/400.00/40/FIRM",
                "2124/2/2/2000.00/30/FIRM", "2556/1/1/500.00/13/FIRM");

        assertThat(preview.get("productsWithoutRule")).hasSize(1);
        JsonNode missing = preview.get("productsWithoutRule").get(0);
        assertThat(missing.get("productCode").asText()).isEqualTo("PARAF-8");
        assertThat(missing.get("supplierCfop").asText()).isEqualTo("6102");
        assertThat(missing.get("supplierDocument").asText()).isEqualTo(F1);
        assertThat(missing.get("occurrences").asInt()).isEqualTo(1);
        assertThat(preview.get("productsWithoutRuleTotal").asInt()).isEqualTo(1);
        JsonNode invalid = preview.get("productsWithInvalidRule").get(0);
        assertThat(invalid.get("productCode").asText()).isEqualTo("CABO-01");
        assertThat(invalid.get("ruleCfop").asText()).isEqualTo("5102");
        assertThat(preview.get("warnings").get(0).get("code").asText()).isEqualTo("NOTA_DIVIDIDA_EM_CFOPS");
        assertThat(preview.toString()).doesNotContain("9009"); // the NFC-e is nowhere
    }

    /** CT-DOM-08. */
    @Test
    void aDivergentNoteEntersOnlyWithTheOption() throws Exception {
        JsonNode with = it.ok(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("includeDivergent", true))), admin);
        assertThat(with.get("exportableNotes").asLong()).isEqualTo(8);
        assertThat(reasons(with)).doesNotContain("DIVERGENTE=1");
    }

    /** CT-DOM-13 and 14. */
    @Test
    void thePeriodIsRequiredAndAtMost31DaysAndFollowsTheIssueDate() throws Exception {
        MvcResult tooLong = it.call(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("dataEmissaoFim", "2026-12-15"))), admin);
        assertThat(ReformItSupport.status(tooLong)).isEqualTo(400);
        assertThat(it.code(tooLong)).isEqualTo("error.dominioExport.filter.invalid");
        assertThat(it.body(tooLong).get("invalidField").asText()).isEqualTo("dataEmissaoFim");
        Map<String, Object> noStart = new LinkedHashMap<>(Map.of("companyId", companyE, "dataEmissaoFim", "2026-11-30"));
        MvcResult missing = it.call(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(noStart)), admin);
        assertThat(ReformItSupport.status(missing)).isEqualTo(400);
        assertThat(it.body(missing).get("invalidField").asText()).isEqualTo("dataEmissaoInicio");

        JsonNode december = it.ok(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("dataEmissaoInicio", "2026-12-01", "dataEmissaoFim", "2026-12-31"))), admin);
        assertThat(december.get("notesInFilter").asLong()).isEqualTo(1);
    }

    // ================================================================== the file

    @Test
    void theZipHasTheTxtTheMemoriesTheLeftOutAndTheReadMe(CapturedOutput output) throws Exception {
        byte[] originalBefore = Files.readAllBytes(Path.of(retifiedOriginalPath));
        byte[] rectifiedBefore = Files.readAllBytes(Path.of(retifiedPath));
        MvcResult result = it.call(post(EXPORTS).contentType(MediaType.APPLICATION_JSON).content(body(Map.of())), admin);
        assertThat(ReformItSupport.status(result)).isEqualTo(200);
        assertThat(result.getResponse().getContentType()).isEqualTo("application/zip");
        assertThat(result.getResponse().getHeader("Content-Disposition"))
                .contains("dominio-entradas-11222333000181-20261101-a-20261130.zip");
        assertThat(result.getResponse().getHeader("X-Export-Notes")).isEqualTo("7");
        assertThat(result.getResponse().getHeader("X-Export-Items")).isEqualTo("8");
        assertThat(result.getResponse().getHeader("X-Export-Excluded")).isEqualTo("5");

        Map<String, byte[]> zip = unzip(result.getResponse().getContentAsByteArray());
        assertThat(zip.keySet()).containsExactlyInAnyOrder("dominio-entradas-11222333000181-20261101-a-20261130.txt", "_memoria-cfop.csv",
                "_memoria-valor-contabil.csv", "_fora-da-exportacao.csv", "_leia-me.txt");
        byte[] txtBytes = zip.get("dominio-entradas-11222333000181-20261101-a-20261130.txt");
        List<String[]> lines = new String(txtBytes, WIN).lines().map(line -> line.split("\\|", -1)).toList();

        assertThat(lines.getFirst()).containsExactly("0000", "11222333000181");
        List<String[]> records = lines.stream().filter(line -> line[0].equals("1000")).toList();
        // no CFOP of exit leaves in the file, and every one is of entry (CA-DOM-04)
        assertThat(records).allSatisfy(record -> assertThat(record[5]).matches("[123]\\d{3}"));
        assertThat(new String(txtBytes, WIN)).doesNotContain("|6124|").doesNotContain("|5102|").doesNotContain("|6102|").doesNotContain("|5124|");
        // number, cfop, accumulator, accounting value
        assertThat(records.stream().map(record -> record[7] + "/" + record[5] + "/" + record[4] + "/" + record[12]).toList())
                .containsExactly("9001/2124/30/1050,00",   // CT-01: IPI 50,00 included in the vNF
                        "9002/1124/31/300,00",             // CT-02
                        "9003/1556/15/200,00",             // CT-03 + CT-10: the company's accumulator (15) wins over the firm's (12)
                        "9004/2102/40/400,00",             // CT-04
                        "9011/1556/15/100,00",             // CT-09: the rule today (1556), not the rectified file
                        "9012/2124/30/1050,00", "9012/2556/13/500,00", // CT-11: two records, 1.050,00 + 500,00 = 1.550,00
                        "9013/1124/31/100,00");            // CT-13
        String[] first = records.getFirst();
        assertThat(first[1]).isEqualTo("36");
        assertThat(first[2]).isEqualTo(F1);
        assertThat(first[16]).isEqualTo("T");
        assertThat(first[10]).isEqualTo("10/11/2026");
        assertThat(first[89]).isEqualTo("50,00");
        assertThat(first[43]).isEqualTo("123456789");
        assertThat(lines.stream().filter(line -> line[0].equals("1020")).count()).isGreaterThanOrEqualTo(8);

        String memory = new String(zip.get("_memoria-cfop.csv"), StandardCharsets.UTF_8);
        assertThat(memory).startsWith("﻿").contains("9001;1;").contains(";6124;2;GERAL;").contains(";2124;05/12/2026 09:00;2124;30;FIRM;")
                .contains("FORNECEDOR");
        String accounting = new String(zip.get("_memoria-valor-contabil.csv"), StandardCharsets.UTF_8);
        assertThat(accounting).contains("VNF").contains("FORMULA");
        String leftOut = new String(zip.get("_fora-da-exportacao.csv"), StandardCharsets.UTF_8);
        assertThat(leftOut).contains("9005;").contains("REGRA_INVALIDA").contains("9006;").contains("SEM_REGRA").contains("PARAF-8")
                .contains("9007;").contains("CANCELADA").contains("9008;").contains("EMISSAO_PROPRIA").contains("9010;").contains("DIVERGENTE")
                .doesNotContain("9009").doesNotContain("9014");
        String readMe = new String(zip.get("_leia-me.txt"), StandardCharsets.UTF_8);
        assertThat(readMe).contains("Leiaute Domínio Sistemas com Separador").contains("01/11/2026").contains("30/11/2026");

        // CA-DOM-09 / DOM-RN-18: the original and the rectified XML stay as they were
        assertThat(Files.readAllBytes(Path.of(retifiedOriginalPath))).isEqualTo(originalBefore);
        assertThat(Files.readAllBytes(Path.of(retifiedPath))).isEqualTo(rectifiedBefore);

        // CA-DOM-17: the history line has the counts and the SHA-256 of the TXT, and the log has no CNPJ, key or number
        String exportId = result.getResponse().getHeader("X-Export-Id");
        Map<String, Object> history = jdbc.queryForMap("SELECT * FROM dominio_exports WHERE id = ?", exportId);
        assertThat(history.get("file_sha256")).isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(txtBytes)));
        assertThat(history.get("exported_notes")).isEqualTo(7);
        assertThat(history.get("exported_items")).isEqualTo(8);
        assertThat(history.get("excluded_notes")).isEqualTo(5);
        assertThat((String) history.get("excluded_by_reason")).contains("\"SEM_REGRA\":1");
        assertThat(history.get("company_id")).isEqualTo(companyE);
        JsonNode list = it.ok(get(EXPORTS + "?companyId=" + companyE), admin);
        assertThat(list.get("content")).hasSize(1);
        assertThat(list.get("content").get(0).get("fileSha256").asText()).isEqualTo(history.get("file_sha256"));
        String logged = output.getAll();
        assertThat(logged).contains("dominio.export.done");
        for (String line : logged.lines().filter(line -> line.contains("dominio.")).toList()) {
            assertThat(line).doesNotContain("11222333000181").doesNotContain(F1).doesNotContain(F2).doesNotContain("KIT-01")
                    .doesNotContain("26261144477700016155");
        }
    }

    @Test
    void aTemporaryFileIsNeverLeftBehind() throws Exception {
        long before = tempZips();
        it.call(post(EXPORTS).contentType(MediaType.APPLICATION_JSON).content(body(Map.of())), admin);
        assertThat(tempZips()).isEqualTo(before);
    }

    /** CT-DOM-21: the XML of one note is gone from the storage - it leaves with XML_ILEGIVEL and the rest exports. */
    @Test
    void anUnreadableXmlLeavesOnlyThatNote() throws Exception {
        String path = jdbc.queryForObject("SELECT xml_file_path FROM fiscal_documents WHERE company_id = ? AND number = '9004'",
                String.class, companyE);
        Files.delete(Path.of(path));
        MvcResult result = it.call(post(EXPORTS).contentType(MediaType.APPLICATION_JSON).content(body(Map.of())), admin);
        assertThat(ReformItSupport.status(result)).isEqualTo(200);
        assertThat(result.getResponse().getHeader("X-Export-Notes")).isEqualTo("6");
        assertThat(result.getResponse().getHeader("X-Export-Excluded")).isEqualTo("6");
        Map<String, byte[]> zip = unzip(result.getResponse().getContentAsByteArray());
        assertThat(new String(zip.get("_fora-da-exportacao.csv"), StandardCharsets.UTF_8)).contains("9004;").contains("XML_ILEGIVEL");
    }

    /** CT-DOM-21: a purged XML is known in the preview already. */
    @Test
    void aPurgedXmlIsSemXmlInThePreview() throws Exception {
        jdbc.update("UPDATE fiscal_documents SET xml_purged_at = ? WHERE company_id = ? AND number = '9004'", Timestamp.valueOf(NOW), companyE);
        JsonNode preview = it.ok(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON).content(body(Map.of())), admin);
        assertThat(reasons(preview)).contains("SEM_XML=1");
        assertThat(preview.get("exportableNotes").asLong()).isEqualTo(6);
    }

    /** CA-DOM-10: without any accumulator the notes of the CFOP stay out. */
    @Test
    void withoutAccumulatorsEveryNoteIsSemAcumulador() throws Exception {
        jdbc.update("UPDATE dominio_accumulator_mappings SET deleted = 1, deleted_marker = id WHERE accounting_firm_id = ?", e1);
        JsonNode preview = it.ok(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON).content(body(Map.of())), admin);
        assertThat(preview.get("exportableNotes").asLong()).isZero();
        assertThat(reasons(preview)).contains("SEM_ACUMULADOR=7");
        assertThat(preview.get("cfops")).isNotEmpty();
        assertThat(preview.get("cfops").get(0).get("accumulatorCode").isNull()).isTrue();
        MvcResult export = it.call(post(EXPORTS).contentType(MediaType.APPLICATION_JSON).content(body(Map.of())), admin);
        assertThat(ReformItSupport.status(export)).isEqualTo(422);
        assertThat(it.code(export)).isEqualTo("error.dominioExport.nothing.exportable");
        assertThat(it.body(export).get("total").asInt()).isEqualTo(12);
        assertThat(it.body(export).get("excludedByReason").get("SEM_ACUMULADOR").asInt()).isEqualTo(7);
    }

    /** CT-DOM-10: G, of the same firm, has no mapping of its own and uses the firm's 12. */
    @Test
    void anotherCompanyOfTheFirmUsesTheFirmsAccumulator() throws Exception {
        rule(companyG, "LUVA-02", null, "1556");
        note(companyG, "1", F2, "1", "2026-11-10T10:00", "AUTHORIZED", "RECIPIENT", null, List.of(xmlItem(1, "LUVA-02", "5102", "100.00", "0.00", "0.00")));
        JsonNode preview = it.ok(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("companyId", companyG))), admin);
        JsonNode line = preview.get("cfops").get(0);
        assertThat(line.get("cfop").asText()).isEqualTo("1556");
        assertThat(line.get("accumulatorCode").asText()).isEqualTo("12");
        assertThat(line.get("accumulatorScope").asText()).isEqualTo("FIRM");
    }

    // ================================================================== filters, isolation, blocked firm

    @Test
    void theFiltersOfTheListNarrowTheExport() throws Exception {
        JsonNode byNumber = it.ok(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("numero", "9001"))), admin);
        assertThat(byNumber.get("notesInFilter").asLong()).isEqualTo(1);
        JsonNode bySupplier = it.ok(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("participant", F2))), admin);
        assertThat(bySupplier.get("notesInFilter").asLong()).isEqualTo(4); // 9002, 9003, 9011 and 9013
    }

    /** CA-DOM-15 / CT-DOM-17: another firm, or a company outside the portfolio, is a 404 everywhere. */
    @Test
    void anotherFirmOrACompanyOutsideThePortfolioIsA404() throws Exception {
        for (String token : new String[]{adminE2, fiscalWithoutE}) {
            assertThat(ReformItSupport.status(it.call(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON).content(body(Map.of())), token))).isEqualTo(404);
            MvcResult export = it.call(post(EXPORTS).contentType(MediaType.APPLICATION_JSON).content(body(Map.of())), token);
            assertThat(ReformItSupport.status(export)).isEqualTo(404);
            assertThat(it.code(export)).isEqualTo("error.Company.not.found");
            assertThat(ReformItSupport.status(it.call(get(EXPORTS + "/accumulators?companyId=" + companyE), token))).isEqualTo(404);
            assertThat(ReformItSupport.status(it.call(get(EXPORTS + "?companyId=" + companyE), token))).isEqualTo(404);
        }
        // the portfolio's FISCAL sees and exports E
        assertThat(ReformItSupport.status(it.call(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON).content(body(Map.of())), fiscal))).isEqualTo(200);
        // a mapping of another firm is a 404, not a 403
        String foreign = jdbc.queryForObject("SELECT id FROM dominio_accumulator_mappings WHERE accounting_firm_id = ? LIMIT 1", String.class, e1);
        MvcResult update = it.call(put(EXPORTS + "/accumulators/" + foreign).contentType(MediaType.APPLICATION_JSON).content("{\"accumulatorCode\":\"99\"}"), adminE2);
        assertThat(ReformItSupport.status(update)).isEqualTo(404);
        assertThat(ReformItSupport.status(it.call(delete(EXPORTS + "/accumulators/" + foreign), adminE2))).isEqualTo(404);
    }

    /** CA-DOM-16 / CT-DOM-18. */
    @Test
    void aBlockedFirmExportsButCannotWriteAnAccumulator() throws Exception {
        MvcResult export = it.call(post(EXPORTS).contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("companyId", companyZ))), adminZ);
        assertThat(ReformItSupport.status(export)).isEqualTo(200);
        assertThat(ReformItSupport.status(it.call(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("companyId", companyZ))), adminZ))).isEqualTo(200);
        MvcResult write = it.call(post(EXPORTS + "/accumulators").contentType(MediaType.APPLICATION_JSON)
                .content("{\"entryCfop\":\"1556\",\"accumulatorCode\":\"12\"}"), adminZ);
        assertThat(ReformItSupport.status(write)).isEqualTo(403);
        assertThat(it.code(write)).isEqualTo("error.firm.access.blocked");
    }

    // ================================================================== accumulators (CT-DOM-10 and 19)

    @Test
    void theAccumulatorsCrudKeepsTheRulesOfScopeAndAccess() throws Exception {
        // reading: the firm's own, and a company's with the effective one marked
        JsonNode firmOnly = it.ok(get(EXPORTS + "/accumulators"), admin);
        assertThat(firmOnly).hasSize(5);
        JsonNode forCompany = it.ok(get(EXPORTS + "/accumulators?companyId=" + companyE), fiscal);
        assertThat(forCompany).hasSize(6);
        for (JsonNode mapping : forCompany) {
            boolean firm1556 = mapping.get("entryCfop").asText().equals("1556") && mapping.get("scope").asText().equals("FIRM");
            assertThat(mapping.get("effective").asBoolean()).as(mapping.toString()).isEqualTo(!firm1556);
        }

        // create: the ADMIN in the firm's scope; a duplicate is a 409
        MvcResult created = it.call(post(EXPORTS + "/accumulators").contentType(MediaType.APPLICATION_JSON)
                .content("{\"entryCfop\":\"3949\",\"accumulatorCode\":\"77\"}"), admin);
        assertThat(ReformItSupport.status(created)).isEqualTo(201);
        String id = it.body(created).get("id").asText();
        assertThat(it.body(created).get("scope").asText()).isEqualTo("FIRM");
        MvcResult duplicate = it.call(post(EXPORTS + "/accumulators").contentType(MediaType.APPLICATION_JSON)
                .content("{\"entryCfop\":\"3949\",\"accumulatorCode\":\"78\"}"), admin);
        assertThat(ReformItSupport.status(duplicate)).isEqualTo(409);
        assertThat(it.code(duplicate)).isEqualTo("error.dominioExport.accumulator.duplicate");

        // validation: exit CFOP and a non-numeric code are 400 with the field
        MvcResult badCfop = it.call(post(EXPORTS + "/accumulators").contentType(MediaType.APPLICATION_JSON)
                .content("{\"entryCfop\":\"5102\",\"accumulatorCode\":\"12\"}"), admin);
        assertThat(ReformItSupport.status(badCfop)).isEqualTo(400);
        assertThat(it.code(badCfop)).isEqualTo("error.dominioExport.accumulator.cfop.invalid");
        MvcResult badCode = it.call(post(EXPORTS + "/accumulators").contentType(MediaType.APPLICATION_JSON)
                .content("{\"entryCfop\":\"1102\",\"accumulatorCode\":\"A1\"}"), admin);
        assertThat(ReformItSupport.status(badCode)).isEqualTo(400);
        assertThat(it.code(badCode)).isEqualTo("error.dominioExport.accumulator.invalid");
        assertThat(it.body(badCode).get("invalidField").asText()).isEqualTo("accumulatorCode");

        // the FISCAL of the portfolio edits its company's, but not the firm's (403); outside the portfolio is a 404
        MvcResult firmByFiscal = it.call(post(EXPORTS + "/accumulators").contentType(MediaType.APPLICATION_JSON)
                .content("{\"entryCfop\":\"1102\",\"accumulatorCode\":\"5\"}"), fiscal);
        assertThat(ReformItSupport.status(firmByFiscal)).isEqualTo(403);
        assertThat(it.code(firmByFiscal)).isEqualTo("error.dominioExport.accumulator.firm.admin.only");
        MvcResult own = it.call(post(EXPORTS + "/accumulators").contentType(MediaType.APPLICATION_JSON)
                .content("{\"companyId\":\"" + companyE + "\",\"entryCfop\":\"1102\",\"accumulatorCode\":\"5\"}"), fiscal);
        assertThat(ReformItSupport.status(own)).isEqualTo(201);
        assertThat(it.body(own).get("scope").asText()).isEqualTo("COMPANY");
        MvcResult notMine = it.call(post(EXPORTS + "/accumulators").contentType(MediaType.APPLICATION_JSON)
                .content("{\"companyId\":\"" + companyG + "\",\"entryCfop\":\"1102\",\"accumulatorCode\":\"5\"}"), fiscal);
        assertThat(ReformItSupport.status(notMine)).isEqualTo(404);
        assertThat(ReformItSupport.status(it.call(put(EXPORTS + "/accumulators/" + id).contentType(MediaType.APPLICATION_JSON)
                .content("{\"accumulatorCode\":\"1\"}"), fiscal))).isEqualTo(403);

        // update and delete; a deleted CFOP can be mapped again
        JsonNode updated = it.ok(put(EXPORTS + "/accumulators/" + id).contentType(MediaType.APPLICATION_JSON).content("{\"accumulatorCode\":\"88\"}"), admin);
        assertThat(updated.get("accumulatorCode").asText()).isEqualTo("88");
        assertThat(ReformItSupport.status(it.call(delete(EXPORTS + "/accumulators/" + id), admin))).isEqualTo(204);
        assertThat(ReformItSupport.status(it.call(delete(EXPORTS + "/accumulators/" + id), admin))).isEqualTo(404);
        assertThat(ReformItSupport.status(it.call(post(EXPORTS + "/accumulators").contentType(MediaType.APPLICATION_JSON)
                .content("{\"entryCfop\":\"3949\",\"accumulatorCode\":\"77\"}"), admin))).isEqualTo(201);
    }

    /** CT-DOM-19: two writes of the same CFOP and scope at once - one 201, the other 409 (the unique key). */
    @Test
    void twoWritersOfTheSameCfopAndScopeLeaveOneAnd409() throws Exception {
        String body = "{\"entryCfop\":\"3101\",\"accumulatorCode\":\"9\"}";
        List<Integer> statuses = java.util.Collections.synchronizedList(new ArrayList<>());
        List<Thread> threads = new ArrayList<>();
        for (int index = 0; index < 4; index++) {
            Thread thread = new Thread(() -> {
                try {
                    statuses.add(ReformItSupport.status(it.call(post(EXPORTS + "/accumulators").contentType(MediaType.APPLICATION_JSON).content(body), admin)));
                } catch (Exception failure) {
                    statuses.add(-1);
                }
            });
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertThat(statuses.stream().filter(status -> status == 201)).hasSize(1);
        assertThat(statuses.stream().filter(status -> status == 409)).hasSize(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM dominio_accumulator_mappings WHERE accounting_firm_id = ? AND entry_cfop = '3101' AND deleted = 0",
                Integer.class, e1)).isEqualTo(1);
    }

    @Test
    void settingsShowTheLimitsWhenOn() throws Exception {
        JsonNode settings = it.ok(get(EXPORTS + "/settings"), fiscal);
        assertThat(settings.get("enabled").asBoolean()).isTrue();
        assertThat(settings.get("maxDocuments").asInt()).isEqualTo(5000);
        assertThat(settings.get("accumulatorRequired").asBoolean()).isTrue();
    }

    // ================================================================== helpers

    private String body(Map<String, Object> extra) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("companyId", companyE);
        body.put("dataEmissaoInicio", "2026-11-01");
        body.put("dataEmissaoFim", "2026-11-30");
        body.putAll(extra);
        return json.writeValueAsString(body);
    }

    private static List<String> reasons(JsonNode preview) {
        List<String> found = new ArrayList<>();
        for (JsonNode line : preview.get("excludedByReason")) {
            found.add(line.get("reason").asText() + "=" + line.get("notes").asInt());
        }
        return found;
    }

    private static Map<String, byte[]> unzip(byte[] zip) throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip), StandardCharsets.UTF_8)) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                entries.put(entry.getName(), in.readAllBytes());
            }
        }
        return entries;
    }

    private static long tempZips() throws Exception {
        try (var stream = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return stream.filter(path -> path.getFileName().toString().startsWith("dominio-export-")).count();
        }
    }

    private void rule(String company, String code, String supplier, String cfop) {
        jdbc.update("INSERT INTO product_fiscal_rules (id, deleted, created_date, created_by, last_modified_date, company_id, codigo_produto,"
                        + " documento_fornecedor, cfop_correto) VALUES (?, 0, ?, 'it', ?, ?, ?, ?, ?)",
                UUID.randomUUID().toString(), Timestamp.valueOf(NOW), Timestamp.valueOf(LocalDateTime.of(2026, 12, 5, 12, 0)), company, code,
                supplier, cfop);
    }

    private void accumulator(String firm, String company, String cfop, String code) {
        jdbc.update("INSERT INTO dominio_accumulator_mappings (id, accounting_firm_id, company_id, scope_key, entry_cfop, accumulator_code,"
                        + " deleted_marker, deleted, created_by, created_date) VALUES (?, ?, ?, ?, ?, ?, '', 0, 'it', ?)",
                UUID.randomUUID().toString(), firm, company, company == null ? "FIRM" : company, cfop, code, Timestamp.valueOf(NOW));
    }

    /** One item of the fictitious XML: nItem, code, supplier CFOP, vProd, vIPI, vFrete. */
    private record XmlItem(int number, String code, String cfop, String products, String ipi, String freight) {
    }

    private static XmlItem xmlItem(int number, String code, String cfop, String products, String ipi, String freight) {
        return new XmlItem(number, code, cfop, products, ipi, freight);
    }

    private String note(String number, String supplier, String idDest, String issuedAt, String status, String role, String review,
                        List<XmlItem> items) throws Exception {
        return note(companyE, number, supplier, idDest, issuedAt, status, role, review, items);
    }

    private String note(String company, String number, String supplier, String idDest, String issuedAt, String status, String role,
                        String review, List<XmlItem> items) throws Exception {
        String id = UUID.randomUUID().toString();
        String key = String.format("26261144477700016155001%09d1%08d0", Integer.parseInt(number), ++keySerial);
        BigDecimal products = BigDecimal.ZERO;
        BigDecimal ipi = BigDecimal.ZERO;
        BigDecimal freight = BigDecimal.ZERO;
        StringBuilder det = new StringBuilder();
        for (XmlItem item : items) {
            products = products.add(new BigDecimal(item.products()));
            ipi = ipi.add(new BigDecimal(item.ipi()));
            freight = freight.add(new BigDecimal(item.freight()));
            det.append("<det nItem=\"").append(item.number()).append("\"><prod><cProd>").append(item.code()).append("</cProd><CFOP>")
                    .append(item.cfop()).append("</CFOP><vProd>").append(item.products()).append("</vProd><vFrete>").append(item.freight())
                    .append("</vFrete></prod><imposto><ICMS><ICMS00><orig>0</orig><CST>00</CST><vBC>").append(item.products())
                    .append("</vBC><pICMS>12.00</pICMS><vICMS>").append(new BigDecimal(item.products()).multiply(new BigDecimal("0.12"))
                            .setScale(2, java.math.RoundingMode.HALF_UP)).append("</vICMS></ICMS00></ICMS><IPI><IPITrib><CST>50</CST><vIPI>")
                    .append(item.ipi()).append("</vIPI></IPITrib></IPI></imposto></det>");
        }
        BigDecimal total = products.add(ipi).add(freight);
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><nfeProc xmlns=\"http://www.portalfiscal.inf.br/nfe\"><NFe><infNFe Id=\"NFe"
                + key + "\"><ide><idDest>" + idDest + "</idDest></ide><emit><CNPJ>" + supplier + "</CNPJ><IE>123456789</IE></emit>" + det
                + "<total><ICMSTot><vProd>" + products + "</vProd><vFrete>" + freight + "</vFrete><vSeg>0.00</vSeg><vDesc>0.00</vDesc>"
                + "<vOutro>0.00</vOutro><vIPI>" + ipi + "</vIPI><vST>0.00</vST><vFCPST>0.00</vFCPST><vNF>" + total
                + "</vNF></ICMSTot></total></infNFe></NFe></nfeProc>";
        String path = storage.store(UUID.fromString(company), key, xml.getBytes(StandardCharsets.UTF_8));
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " xml_file_path, direction, company_role, status, issue_date, metadata_version, number, series, access_key,"
                        + " issuer_name, issuer_document, issuer_document_type, recipient_name, recipient_document, recipient_document_type,"
                        + " review_status, total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount,"
                        + " header_destination_type)"
                        + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, ?, 'INBOUND', ?, ?, ?, 0, ?, '1', ?, 'Fornecedor Exemplo', ?, 'CNPJ',"
                        + " 'Comércio Exemplo Ltda', '11222333000181', 'CNPJ', ?, ?, 0, 0, 0, 0, 0, ?)",
                id, Timestamp.valueOf(NOW), company, path, role, status, Timestamp.valueOf(LocalDateTime.parse(issuedAt)), number, key,
                supplier, review, total, idDest);
        int index = 0;
        for (XmlItem item : items) {
            jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, description, cfop, effective_cfop,"
                            + " total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, 0, ?, 0, 0)",
                    UUID.randomUUID().toString(), id, ++index, item.code(), "Produto " + item.code(), item.cfop(), item.cfop(),
                    new BigDecimal(item.products()), new BigDecimal(item.ipi()));
        }
        return id;
    }

    private void noteOfType(String number, String type, String model, String issuedAt) {
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " xml_file_path, direction, company_role, status, issue_date, metadata_version, number, issuer_name, issuer_document,"
                        + " issuer_document_type, review_status, total_amount, header_destination_type)"
                        + " VALUES (?, 0, ?, 'it', ?, ?, 'SIEG', ?, 'xml/x.xml', 'INBOUND', 'RECIPIENT', 'AUTHORIZED', ?, 0, ?, 'Fornecedor', ?,"
                        + " 'CNPJ', NULL, 10, '1')",
                UUID.randomUUID().toString(), Timestamp.valueOf(NOW), type, model, companyE, Timestamp.valueOf(LocalDateTime.parse(issuedAt)),
                number, F1);
    }
}
