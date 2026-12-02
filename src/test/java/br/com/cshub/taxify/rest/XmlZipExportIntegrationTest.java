package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.common.DocumentNumbers;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The XML ZIP of the lists (spec 2026-12-02) end to end on the local MySQL with real files in the storage: the filters of
 * the three screens, the numbers of CT-EXZ-01 to 21 (limit 4 here), the refusals with their extra fields at the top of the
 * JSON, the headers, the isolation between firms and the portfolio, the blocked firm. Fictitious data, removed at the end.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = "taxify.xml-export.max-documents=4")
class XmlZipExportIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 2, 9, 0);
    private static final LocalDateTime NOV = LocalDateTime.of(2026, 11, 10, 10, 0);
    private static final String NOTES_ZIP = BASE + "/integrations/xmls/zip";
    private static final String CTE_ZIP = BASE + "/transport-documents/zip";
    private static final String NFSE_ZIP = BASE + "/notas-servico/zip";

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
    private String cnpj;
    private String a;
    private String a2;
    private String b;
    private String z;
    private String admin;
    private String fiscal1;
    private String adminE2;
    private String adminZ;
    private int serial;
    private String o1;
    private String o2;
    private String lateNight;
    private String afterMidnight;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "itxz");
        it.assumeLocalDatabase();
        String e1 = it.firm("Escritorio Exemplo", "ACTIVE");
        cnpj = ReformItSupport.randomCnpj();
        a = it.company(e1, "Comercial Exemplo Ltda", cnpj, null);
        a2 = it.company(e1, "Outra Exemplo Ltda", ReformItSupport.randomCnpj(), null);
        String e2 = it.firm("Escritorio Dois", "ACTIVE");
        b = it.company(e2, "Empresa Dois Ltda", ReformItSupport.randomCnpj(), null);
        String zFirm = it.firm("Escritorio Bloqueado", "BLOCKED");
        z = it.company(zFirm, "Empresa Bloqueada Ltda", ReformItSupport.randomCnpj(), null);

        // CT-EXZ-01 / 03 / 04 / 05: NF-e of company A in 11/2026
        o1 = nfe(a, "NFE", "OUTBOUND", "1", NOV, "5102", "<o1/>", false, false, false);
        o2 = nfe(a, "NFE", "OUTBOUND", "2", NOV, "6102", "<o2-original/>", true, false, false);
        nfe(a, "NFE", "OUTBOUND", "3", NOV, "5405", "<o3/>", false, false, false);
        nfe(a, "NFE", "INBOUND", "4", NOV, "1102", "<i1/>", false, false, false);
        nfe(a, "NFE", "INBOUND", "5", NOV, "1102", "<i2/>", false, true, false);
        nfe(a, "NFE", "OUTBOUND", "6", NOV, "5102", "<deleted/>", false, false, true);
        nfe(a, "NFCE", "OUTBOUND", "7", NOV, "5102", "<nfce/>", false, false, false);
        cte(a, "8", "TAKER", "AUTHORIZED", "<cte-taker-ok/>");
        cte(a, "9", "TAKER", "CANCELED", "<cte-taker-canceled/>");
        cte(a, "10", "ISSUER", "CANCELED", "<cte-issuer-canceled/>");
        // CT-EXZ-17: the turn of the month
        lateNight = nfe(a, "NFE", "OUTBOUND", "11", LocalDateTime.of(2026, 11, 30, 23, 30), "5102", "<late/>", false, false, false);
        afterMidnight = nfe(a, "NFE", "OUTBOUND", "12", LocalDateTime.of(2026, 12, 1, 0, 10), "5102", "<next/>", false, false, false);
        // CT-EXZ-21 / 15: NFS-e
        nfse(a, "20", "TAKER", true, "SP/3550308/20", "<nfse-taker-retained/>");
        nfse(a, "21", "TAKER", false, "SP/3550308/21", "<nfse-taker/>");
        nfse(a, "22", "ISSUER", false, "SP/3550308/22", "<nfse-issued/>");
        // other company of the same firm, another firm, a blocked firm
        nfe(a2, "NFE", "OUTBOUND", "1", NOV, "5102", "<a2/>", false, false, false);
        nfe(b, "NFE", "OUTBOUND", "1", NOV, "5102", "<b/>", false, false, false);
        nfe(z, "NFE", "OUTBOUND", "1", NOV, "5102", "<z/>", false, false, false);

        it.user(e1, "admin", "ADMIN", null);
        String fiscal = it.user(e1, "fiscal1", "EMPLOYEE", "FISCAL");
        it.portfolio(fiscal, a);
        it.user(e2, "admin.e2", "ADMIN", null);
        it.user(zFirm, "admin.z", "ADMIN", null);
        admin = it.token("admin");
        fiscal1 = it.token("fiscal1");
        adminE2 = it.token("admin.e2");
        adminZ = it.token("admin.z");
    }

    @AfterEach
    void tearDown() {
        if (it != null) {
            it.removeAll();
        }
    }

    // ================================================================== NF-e / NFC-e

    @Test
    void theNotesZipFollowsTheTabTheCfopsAndTheTypeAndDropsTheDeletedAndTheRectifiedIsServed() throws Exception {
        jdbc.update("UPDATE fiscal_documents SET rectified_file_path = ? WHERE id = ?",
                storage.store(UUID.fromString(a), "retificada-" + serial, "<o2-retificado/>".getBytes(StandardCharsets.UTF_8)), o2);

        MvcResult result = notes(admin, Map.of("documentTypes", List.of("NFE"), "direction", "OUTBOUND", "cfops", List.of("5.102", "6102"),
                "dataEmissaoInicio", "2026-11-01", "dataEmissaoFim", "2026-11-10"));

        assertThat(ReformItSupport.status(result)).isEqualTo(200);
        assertThat(result.getResponse().getContentType()).isEqualTo("application/zip");
        assertThat(result.getResponse().getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"nfe-" + cnpj + "-20261101-a-20261110.zip\"");
        assertThat(result.getResponse().getHeader("X-Export-Total")).isEqualTo("2");
        assertThat(result.getResponse().getHeader("X-Export-Without-Xml")).isEqualTo("0");
        assertThat(result.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        Map<String, String> zip = unzip(result);
        assertThat(zip.keySet()).containsExactlyInAnyOrder(keyOf(o1) + ".xml", keyOf(o2) + ".xml", "_filtros.txt");
        assertThat(zip.get(keyOf(o1) + ".xml")).isEqualTo("<o1/>");
        assertThat(zip.get(keyOf(o2) + ".xml")).isEqualTo("<o2-retificado/>");
        assertThat(zip.get("_filtros.txt")).contains("Aba: Saídas").contains("CFOP: 5102, 6102").contains("Tipos: NF-e")
                .contains("Total de documentos: 2")
                .contains("(" + DocumentNumbers.format(cnpj) + ")");
    }

    @Test
    void theTypeOfTheScreenNeverBringsAnotherType() throws Exception {
        Map<String, Object> november = Map.of("dataEmissaoInicio", "2026-11-01", "dataEmissaoFim", "2026-11-10");
        MvcResult nfce = notes(admin, merge(november, Map.of("documentTypes", List.of("NFCE"))));
        assertThat(nfce.getResponse().getHeader("Content-Disposition")).contains("filename=\"nfce-" + cnpj);
        assertThat(unzip(nfce).keySet()).hasSize(2); // the NFC-e and _filtros.txt

        MvcResult both = notes(admin, merge(november, Map.of("documentTypes", List.of("NFE", "NFCE"), "direction", "OUTBOUND")));
        assertThat(both.getResponse().getHeader("Content-Disposition")).contains("filename=\"nfe-nfce-" + cnpj);
        assertThat(both.getResponse().getHeader("X-Export-Total")).isEqualTo("4"); // o1, o2, o3, the NFC-e - never a CT-e
    }

    @Test
    void theSameMonthExportsDifferentAmountsPerDirectionAndPerType() throws Exception {
        Map<String, Object> november = Map.of("dataEmissaoInicio", "2026-11-01", "dataEmissaoFim", "2026-11-10");
        Map<String, Object> nfe = merge(november, Map.of("documentTypes", List.of("NFE")));

        assertThat(notes(admin, merge(nfe, Map.of("direction", "OUTBOUND"))).getResponse().getHeader("X-Export-Total")).isEqualTo("3");
        assertThat(notes(admin, merge(nfe, Map.of("direction", "INBOUND"))).getResponse().getHeader("X-Export-Total")).isEqualTo("2");
        MvcResult both = notes(admin, nfe); // 5 NF-e: over the limit of 4, counted by the filter of the screen and not by every type
        assertThat(ReformItSupport.status(both)).isEqualTo(422);
        assertThat(it.body(both).get("total").asInt()).isEqualTo(5);
        assertThat(notes(admin, merge(november, Map.of("documentTypes", List.of("NFCE")))).getResponse().getHeader("X-Export-Total")).isEqualTo("1");
        assertThat(notes(admin, merge(november, Map.of("documentTypes", List.of("NFE", "NFCE"), "direction", "OUTBOUND")))
                .getResponse().getHeader("X-Export-Total")).isEqualTo("4");
    }

    @Test
    void thePeriodFollowsTheListAtTheTurnOfTheMonth() throws Exception {
        Map<String, Object> types = Map.of("documentTypes", List.of("NFE"), "direction", "OUTBOUND");
        MvcResult november = notes(admin, merge(types, Map.of("dataEmissaoInicio", "2026-11-30", "dataEmissaoFim", "2026-11-30")));
        assertThat(unzip(november).keySet()).containsExactlyInAnyOrder(keyOf(lateNight) + ".xml", "_filtros.txt");
        MvcResult december = notes(admin, merge(types, Map.of("dataEmissaoInicio", "2026-12-01", "dataEmissaoFim", "2026-12-31")));
        assertThat(unzip(december).keySet()).containsExactlyInAnyOrder(keyOf(afterMidnight) + ".xml", "_filtros.txt");
    }

    @Test
    void onlyDivergentFollowsTheList() throws Exception {
        jdbc.update("UPDATE fiscal_documents SET review_status = 'DIVERGENT' WHERE id = ?", o1);

        MvcResult result = notes(admin, Map.of("documentTypes", List.of("NFE"), "direction", "OUTBOUND", "divergencia", true,
                "dataEmissaoInicio", "2026-11-01", "dataEmissaoFim", "2026-11-10"));

        assertThat(unzip(result).keySet()).containsExactlyInAnyOrder(keyOf(o1) + ".xml", "_filtros.txt");
        assertThat(result.getResponse().getHeader("X-Export-Total")).isEqualTo("1");
    }

    @Test
    void aPurgedDocumentGoesToTheCsvAndIfAllArePurgedItIsA422() throws Exception {
        Map<String, Object> inbound = Map.of("documentTypes", List.of("NFE"), "direction", "INBOUND");

        MvcResult partial = notes(admin, inbound);
        assertThat(partial.getResponse().getHeader("X-Export-Total")).isEqualTo("2");
        assertThat(partial.getResponse().getHeader("X-Export-Without-Xml")).isEqualTo("1");
        Map<String, String> zip = unzip(partial);
        assertThat(zip.keySet().stream().filter(n -> n.endsWith(".xml"))).hasSize(1);
        assertThat(zip).containsKeys("_sem-xml.csv", "_filtros.txt");
        assertThat(zip.get("_sem-xml.csv")).startsWith("﻿tipo;numero;serie;emissao;chave;motivo").contains("NFE;5;1;10/11/2026;").contains(";EXPURGADO");

        MvcResult onlyPurged = notes(admin, merge(inbound, Map.of("numero", "5")));
        assertThat(ReformItSupport.status(onlyPurged)).isEqualTo(422);
        JsonNode error = it.body(onlyPurged);
        assertThat(error.get("code").asText()).isEqualTo("error.export.no.xml");
        assertThat(error.get("total").asInt()).isEqualTo(1);
        assertThat(error.get("withoutXml").asInt()).isEqualTo(1);
    }

    @Test
    void theRefusalsAreJsonWithTheExtraFieldsAtTheTop() throws Exception {
        MvcResult empty = notes(admin, Map.of("numero", "9999"));
        assertThat(ReformItSupport.status(empty)).isEqualTo(422);
        assertThat(it.code(empty)).isEqualTo("error.export.empty");
        assertThat(it.body(empty).get("total").asInt()).isZero();
        assertThat(empty.getResponse().getContentType()).startsWith("application/json");

        // the whole of 11/2026 has 7 NF-e/NFC-e/CT-e in the screen's three types, over the limit of 4 (CT-EXZ-08)
        MvcResult many = notes(admin, Map.of("dataEmissaoInicio", "2026-11-01", "dataEmissaoFim", "2026-11-10"));
        assertThat(ReformItSupport.status(many)).isEqualTo(422);
        JsonNode body = it.body(many);
        assertThat(body.get("code").asText()).isEqualTo("error.export.too.many");
        assertThat(body.get("total").asInt()).isGreaterThan(4);
        assertThat(body.get("limit").asInt()).isEqualTo(4);
        assertThat(body.has("details")).isTrue();
    }

    // ================================================================== CT-e

    @Test
    void theCteZipFollowsTheRoleAndTheStatusAndValidatesThePeriod() throws Exception {
        MvcResult result = it.call(get(CTE_ZIP).param("companyId", a).param("issuedFrom", "2026-11-01").param("issuedTo", "2026-11-30")
                .param("roles", "TAKER").param("status", "CANCELED").param("page", "5").param("size", "1").param("sort", "x,y"), admin);

        assertThat(ReformItSupport.status(result)).isEqualTo(200);
        assertThat(result.getResponse().getHeader("Content-Disposition")).isEqualTo("attachment; filename=\"cte-" + cnpj + "-20261101-a-20261130.zip\"");
        Map<String, String> zip = unzip(result);
        assertThat(zip.values()).contains("<cte-taker-canceled/>").doesNotContain("<cte-taker-ok/>", "<cte-issuer-canceled/>");
        assertThat(zip.get("_filtros.txt")).contains("Papel: Tomador").contains("Situação: Cancelado");

        MvcResult tooLong = it.call(get(CTE_ZIP).param("companyId", a).param("issuedFrom", "2026-01-01").param("issuedTo", "2027-01-05"), admin);
        assertThat(ReformItSupport.status(tooLong)).isEqualTo(400);
        assertThat(it.code(tooLong)).isEqualTo("error.transport.filter.invalid");
        assertThat(it.body(tooLong).get("invalidField").asText()).isEqualTo("issuedTo");
    }

    // ================================================================== NFS-e

    @Test
    void theServiceInvoiceZipFollowsTheDirectionAndTheWithholdingAndNeverNamesAnEntryByASyntheticKey() throws Exception {
        MvcResult result = nfseZip(admin, Map.of("direction", "TOMADA", "somenteComRetencao", true));

        assertThat(ReformItSupport.status(result)).isEqualTo(200);
        assertThat(result.getResponse().getHeader("Content-Disposition")).startsWith("attachment; filename=\"nfse-" + cnpj + "-20261101-a-20261130.zip\"");
        Map<String, String> zip = unzip(result);
        assertThat(zip.values()).contains("<nfse-taker-retained/>").doesNotContain("<nfse-taker/>", "<nfse-issued/>");
        assertThat(zip.keySet()).allSatisfy(name -> assertThat(name).doesNotContain("/", "\\", ".."));
        assertThat(zip.keySet().stream().filter(name -> name.endsWith(".xml"))).hasSize(1)
                .allSatisfy(name -> assertThat(name).matches("[0-9a-f-]{36}\\.xml"));

        assertThat(nfseZip(admin, Map.of("direction", "TOMADA")).getResponse().getHeader("X-Export-Total")).isEqualTo("2");
        assertThat(nfseZip(admin, Map.of("direction", "PRESTADA")).getResponse().getHeader("X-Export-Total")).isEqualTo("1");
        MvcResult none = nfseZip(admin, Map.of("direction", "INEXISTENTE"));
        assertThat(ReformItSupport.status(none)).isEqualTo(422);
        assertThat(it.code(none)).isEqualTo("error.export.empty");
    }

    // ================================================================== access

    @Test
    void anotherFirmAndAFiscalOutsideThePortfolioGetA404OnTheThreeRoutes() throws Exception {
        for (Object[] caller : new Object[][]{{adminE2, a}, {fiscal1, a2}, {admin, b}}) {
            String token = (String) caller[0];
            String company = (String) caller[1];
            assertThat(ReformItSupport.status(it.call(post(NOTES_ZIP).contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(Map.of("companyId", company))), token))).isEqualTo(404);
            MvcResult cte = it.call(get(CTE_ZIP).param("companyId", company).param("issuedFrom", "2026-11-01").param("issuedTo", "2026-11-30"), token);
            assertThat(ReformItSupport.status(cte)).isEqualTo(404);
            assertThat(it.code(cte)).isEqualTo("error.Company.not.found");
            assertThat(ReformItSupport.status(it.call(post(NFSE_ZIP).contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(Map.of("companyId", company))), token))).isEqualTo(404);
        }
        // the FISCAL of the portfolio exports company A
        assertThat(ReformItSupport.status(notes(fiscal1, Map.of("documentTypes", List.of("NFE"), "direction", "INBOUND")))).isEqualTo(200);
    }

    @Test
    void aBlockedFirmStillExports() throws Exception {
        MvcResult result = it.call(post(NOTES_ZIP).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("companyId", z))), adminZ);

        assertThat(ReformItSupport.status(result)).isEqualTo(200);
        assertThat(unzip(result).values()).contains("<z/>");
    }

    @Test
    void theLimitsEndpointAnswersTheConfiguredLimit() throws Exception {
        assertThat(it.ok(get(BASE + "/exports/xml/limits"), fiscal1).get("maxDocuments").asInt()).isEqualTo(4);
    }

    @Test
    void theOldZipRouteStillAnswers() throws Exception {
        MvcResult old = it.call(post(BASE + "/integrations/xmls/exportar/zip").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("companyId", a, "xmlType", 1))), admin);

        assertThat(ReformItSupport.status(old)).isEqualTo(200);
    }

    // ================================================================== helpers

    private static Map<String, Object> merge(Map<String, Object> first, Map<String, Object> second) {
        Map<String, Object> all = new LinkedHashMap<>(first);
        all.putAll(second);
        return all;
    }

    private MvcResult notes(String token, Map<String, Object> filter) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("companyId", a);
        body.put("dataEmissaoInicio", "2026-11-01");
        body.put("dataEmissaoFim", "2026-11-30");
        body.putAll(filter);
        body.put("pagination", Map.of("page", 3, "size", 1)); // ignored
        return it.call(post(NOTES_ZIP).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)), token);
    }

    private MvcResult nfseZip(String token, Map<String, Object> filter) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("companyId", a);
        body.put("dataEmissaoInicio", "2026-11-01");
        body.put("dataEmissaoFim", "2026-11-30");
        body.putAll(filter);
        return it.call(post(NFSE_ZIP).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)), token);
    }

    private static Map<String, String> unzip(MvcResult result) throws IOException {
        Map<String, String> entries = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(result.getResponse().getContentAsByteArray()))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                entries.put(entry.getName(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return entries;
    }

    private String keyOf(String documentId) {
        return jdbc.queryForObject("SELECT access_key FROM fiscal_documents WHERE id = ?", String.class, documentId);
    }

    private String nextKey() {
        return String.format("26261098765432000198%s%03d%09d1%08d0", "55", 1, ++serial, serial);
    }

    private String nfe(String company, String type, String direction, String number, LocalDateTime issuedAt, String cfop, String content,
                       boolean rectifiedLater, boolean purged, boolean deleted) {
        String id = UUID.randomUUID().toString();
        String key = nextKey();
        String path = purged ? "xml/expurgado.xml" : storage.store(UUID.fromString(company), key, content.getBytes(StandardCharsets.UTF_8));
        boolean outbound = "OUTBOUND".equals(direction);
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " access_key, xml_file_path, xml_purged_at, direction, company_role, status, issue_date, metadata_version, number, series,"
                        + " issuer_name, issuer_document, issuer_document_type, recipient_name, recipient_document, recipient_document_type,"
                        + " total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                        + " VALUES (?, ?, ?, 'it', ?, ?, 'SIEG', ?, ?, ?, ?, ?, ?, 'AUTHORIZED', ?, 0, ?, '1', 'Fornecedor Ficticio',"
                        + " '12345678000195', 'CNPJ', 'Comercio Ficticio', '11222333000181', 'CNPJ', 100, 12, 0, 0, 0, 0)",
                id, deleted, Timestamp.valueOf(NOW), type, "NFCE".equals(type) ? "65" : "55", company, key, path,
                purged ? Timestamp.valueOf(NOW.minusDays(1)) : null, direction, outbound ? "ISSUER" : "RECIPIENT",
                Timestamp.valueOf(issuedAt), number);
        jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, cfop, effective_cfop, total_amount,"
                        + " icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount) VALUES (?, ?, 1, 'P-1', ?, ?, 100, 12, 0, 0, 0, 0)",
                UUID.randomUUID().toString(), id, cfop, cfop);
        return id;
    }

    private void cte(String company, String number, String role, String status, String content) {
        String key = nextKey().replace("55", "57");
        String path = storage.store(UUID.fromString(company), key, content.getBytes(StandardCharsets.UTF_8));
        boolean taker = "TAKER".equals(role);
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " access_key, xml_file_path, direction, company_role, status, issue_date, metadata_version, number, series,"
                        + " issuer_name, issuer_document, issuer_document_type, total_amount, cte_is_issuer, cte_is_taker)"
                        + " VALUES (?, 0, ?, 'it', 'CTE', '57', 'SIEG', ?, ?, ?, ?, ?, ?, ?, 0, ?, '1', 'Transportadora Ficticia',"
                        + " '33444555000181', 'CNPJ', 80, ?, ?)",
                UUID.randomUUID().toString(), Timestamp.valueOf(NOW), company, key, path, taker ? "INBOUND" : "OUTBOUND",
                taker ? "RECIPIENT" : "ISSUER", status, Timestamp.valueOf(NOV), number, !taker, taker);
    }

    private void nfse(String company, String number, String role, boolean issWithheld, String syntheticKey, String content) {
        String path = storage.store(UUID.fromString(company), "nfse-" + number, content.getBytes(StandardCharsets.UTF_8));
        LocalDate competence = NOV.toLocalDate();
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                        + " access_key, model, number, xml_file_path, direction, status, issue_date, company_role, metadata_version,"
                        + " issuer_document, issuer_document_type, issuer_name, recipient_document, recipient_document_type,"
                        + " recipient_name, total_amount, nfse_competence, iss_withheld, withheld_iss_amount, nfse_pis_cofins_withheld)"
                        + " VALUES (?, 0, ?, 'it', 'NFSE', 'SIEG', ?, ?, NULL, ?, ?, ?, 'AUTHORIZED', ?, ?, 6, '11222333000181', 'CNPJ',"
                        + " 'Prestador Ficticio', '44555666000199', 'CNPJ', 'Tomador Ficticio', 1000.00, ?, ?, ?, 0)",
                UUID.randomUUID().toString(), Timestamp.valueOf(NOW), company, syntheticKey, number, path,
                "TAKER".equals(role) ? "INBOUND" : "OUTBOUND", Timestamp.valueOf(NOV), role, Date.valueOf(competence), issWithheld,
                issWithheld ? new java.math.BigDecimal("50.00") : null);
    }
}
