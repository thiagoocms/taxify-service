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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HexFormat;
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
 * Exportação em XML com o CFOP espelho (spec 2026-12-10) ponta a ponta no MySQL local, com XML fictício assinado: prévia,
 * ZIP, notas de fora, histórico, isolamento, escritório bloqueado e o storage intocado. CNPJ fictícios válidos.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {"taxify.dominio-export.enabled=true", "taxify.dominio-export.xml-mirror-enabled=true"})
@ExtendWith(OutputCaptureExtension.class)
class DominioXmlExportIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 9, 0);
    private static final String EXPORTS = BASE + "/dominio-exports";
    private static final String F1 = "11444777000161";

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
    private String companyE;
    private String companyZ;
    private String admin;
    private String adminE2;
    private String adminZ;
    private String fiscalWithoutE;
    private int keySerial = 0;
    private final Map<String, String> ids = new LinkedHashMap<>();
    private final Map<String, Path> originals = new LinkedHashMap<>();
    private final Map<String, Path> rectified = new LinkedHashMap<>();

    private record Item(int number, String code, String supplierCfop, String effectiveCfop, String fileCfop) {
    }

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "itxm");
        it.assumeLocalDatabase();
        String e1 = it.firm("Escritório Exemplo", "ACTIVE");
        companyE = it.company(e1, "Comércio Exemplo Ltda", "11222333000181", null);
        String e2 = it.firm("Escritório Dois", "ACTIVE");
        it.company(e2, "Empresa Dois Ltda", ReformItSupport.randomCnpj(), null);
        String z = it.firm("Escritório Bloqueado", "BLOCKED");
        companyZ = it.company(z, "Empresa Bloqueada Ltda", ReformItSupport.randomCnpj(), null);
        it.user(e1, "admin", "ADMIN", null);
        it.user(e1, "fiscal2", "EMPLOYEE", "FISCAL");
        it.user(e2, "admin.e2", "ADMIN", null);
        it.user(z, "admin.z", "ADMIN", null);
        admin = it.token("admin");
        fiscalWithoutE = it.token("fiscal2");
        adminE2 = it.token("admin.e2");
        adminZ = it.token("admin.z");

        // CT-XES-01: 6124 retificado para 2124 (espelho igual ao do fornecedor)
        note(companyE, "9101", "2026-11-03T10:00", "AUTHORIZED", "RECIPIENT", null, true, new Item(1, "KIT-01", "6124", "2124", "2124"));
        // CT-XES-02: 6102 retificado para 2556 e um item sem regra
        note(companyE, "9102", "2026-11-04T10:00", "AUTHORIZED", "RECIPIENT", null, true,
                new Item(1, "PARAF-8", "6102", "2556", "2556"), new Item(2, "CABO-01", "6102", "6102", "6102"));
        // CT-XES-05: nunca retificada
        note(companyE, "9104", "2026-11-05T10:00", "AUTHORIZED", "RECIPIENT", null, false, new Item(1, "KIT-01", "6124", "6124", "6124"));
        // CT-XES-06: retificada só em NCM (CFOP igual ao original)
        note(companyE, "9105", "2026-11-06T10:00", "AUTHORIZED", "RECIPIENT", null, true, new Item(1, "KIT-01", "6102", "6102", "6102"));
        // CT-XES-07: regra de saída
        note(companyE, "9106", "2026-11-07T10:00", "AUTHORIZED", "RECIPIENT", null, true, new Item(1, "KIT-01", "5405", "6405", "6405"));
        // CT-XES-09: o arquivo retificado diz 2102 e o banco 2124
        note(companyE, "9108", "2026-11-08T10:00", "AUTHORIZED", "RECIPIENT", null, true, new Item(1, "KIT-01", "6102", "2124", "2102"));
        // CT-XES-11: retificado ilegível (some do storage); o original existe e NÃO entra no lugar
        note(companyE, "9110", "2026-11-09T10:00", "AUTHORIZED", "RECIPIENT", null, true, new Item(1, "KIT-01", "6102", "2124", "2124"));
        Files.delete(rectified.get("9110"));
        note(companyE, "9111", "2026-11-10T10:00", "CANCELED", "RECIPIENT", null, false, new Item(1, "KIT-01", "6124", "6124", "6124"));
        note(companyE, "9112", "2026-12-01T00:10", "AUTHORIZED", "RECIPIENT", null, false, new Item(1, "KIT-01", "6124", "6124", "6124"));
        note(companyZ, "9201", "2026-11-10T10:00", "AUTHORIZED", "RECIPIENT", null, false, new Item(1, "KIT-01", "6124", "6124", "6124"));
    }

    @AfterEach
    void tearDown() {
        if (it != null) {
            it.removeAll();
        }
    }

    @Test
    void thePreviewShowsVersionsMirroredItemsAndReasons() throws Exception {
        JsonNode preview = it.ok(post(EXPORTS + "/xml/preview").contentType(MediaType.APPLICATION_JSON).content(body(Map.of())), admin);
        assertThat(preview.get("notesInFilter").asInt()).isEqualTo(8);
        assertThat(preview.get("exportableNotes").asInt()).isEqualTo(6);
        assertThat(preview.get("byVersion").get("ORIGINAL").asInt()).isEqualTo(1);
        assertThat(preview.get("byVersion").get("RETIFICADA").asInt()).isEqualTo(1);
        assertThat(preview.get("byVersion").get("RETIFICADA_COM_ESPELHO").asInt()).isEqualTo(4);
        assertThat(preview.get("mirroredItems").asInt()).isEqualTo(4);
        assertThat(preview.get("excludedByReason").toString()).contains("CANCELADA").contains("CFOP_RETIFICADO_SAIDA");
        assertThat(preview.get("warnings").toString()).contains("ESPELHO_DIFERENTE_DO_FORNECEDOR");
        JsonNode items = preview.get("items");
        assertThat(items.get("totalElements").asInt()).isEqualTo(5);
        JsonNode first = items.get("content").get(0);
        assertThat(first.get("number").asText()).isEqualTo("9101");
        assertThat(first.get("supplierCfop").asText()).isEqualTo("6124");
        assertThat(first.get("rectifiedCfop").asText()).isEqualTo("2124");
        assertThat(first.get("mirrorCfop").asText()).isEqualTo("6124");
        assertThat(first.get("sameAsSupplier").asBoolean()).isTrue();
        assertThat(first.get("operationChanged").asBoolean()).isFalse();
        assertThat(items.get("content").get(1).get("operationChanged").asBoolean()).isTrue(); // 9102: 6102 -> 6556
        assertThat(preview.get("mirrorSummary").toString()).contains("\"operationChanged\":true");
        assertThat(first.get("status").asText()).isEqualTo("ESPELHO");
        JsonNode exit = items.get("content").get(2);
        assertThat(exit.get("status").asText()).isEqualTo("CFOP_RETIFICADO_SAIDA");
        assertThat(exit.get("mirrorCfop").isNull()).isTrue();
    }

    @Test
    void theItemsArePaged() throws Exception {
        JsonNode page = it.ok(post(EXPORTS + "/xml/preview").contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("page", 1, "size", 2))), admin).get("items");
        assertThat(page.get("content")).hasSize(2);
        assertThat(page.get("page").asInt()).isEqualTo(1);
        MvcResult tooBig = it.call(post(EXPORTS + "/xml/preview").contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("size", 201))), admin);
        assertThat(ReformItSupport.status(tooBig)).isEqualTo(400);
        assertThat(it.body(tooBig).get("invalidField").asText()).isEqualTo("size");
    }

    @Test
    void theZipHasTheXmlsTheMemoryAndWhatStayedOut(CapturedOutput output) throws Exception {
        Map<String, byte[]> before = snapshot();
        long filesBefore = storageFiles();
        String retifiedBefore = jdbc.queryForObject("SELECT rectified_file_path FROM fiscal_documents WHERE id = ?", String.class, ids.get("9101"));
        MvcResult result = it.call(post(EXPORTS + "/xml").contentType(MediaType.APPLICATION_JSON).content(body(Map.of())), admin);
        assertThat(ReformItSupport.status(result)).isEqualTo(200);
        assertThat(result.getResponse().getContentType()).isEqualTo("application/zip");
        assertThat(result.getResponse().getHeader("Content-Disposition")).contains("dominio-entradas-xml-11222333000181-20261101-a-20261130.zip");
        assertThat(result.getResponse().getHeader("X-Export-Notes")).isEqualTo("4");
        assertThat(result.getResponse().getHeader("X-Export-Mirrored-Notes")).isEqualTo("2");
        assertThat(result.getResponse().getHeader("X-Export-Mirrored-Items")).isEqualTo("2");
        assertThat(result.getResponse().getHeader("X-Export-Excluded")).isEqualTo("4");

        Map<String, byte[]> zip = unzip(result.getResponse().getContentAsByteArray());
        assertThat(zip.keySet()).contains("_arquivos.csv", "_memoria-cfop-espelho.csv", "_fora-da-exportacao.csv", "_leia-me.txt").hasSize(8);
        List<String> xmls = zip.keySet().stream().filter(name -> name.endsWith(".xml")).toList();
        assertThat(xmls).hasSize(4);

        // CT-XES-01: 9101 differs from the rectified file in exactly one byte (2 -> 6)
        byte[] mirrored = zip.get(nameOf("9101"));
        byte[] base = Files.readAllBytes(rectified.get("9101"));
        assertThat(mirrored).hasSameSizeAs(base);
        assertThat(differences(base, mirrored)).isEqualTo(1);
        assertThat(new String(mirrored, StandardCharsets.UTF_8)).contains("<CFOP>6124</CFOP>");
        // CT-XES-02: item 1 -> 6556, item 2 stays 6102
        String second = new String(zip.get(nameOf("9102")), StandardCharsets.UTF_8);
        assertThat(second).contains("<CFOP>6556</CFOP>").contains("<CFOP>6102</CFOP>").doesNotContain("<CFOP>2556</CFOP>");
        // CT-XES-05 and 06: same bytes as the original / the rectified file
        assertThat(sha(zip.get(nameOf("9104")))).isEqualTo(sha(Files.readAllBytes(originals.get("9104"))));
        assertThat(sha(zip.get(nameOf("9105")))).isEqualTo(sha(Files.readAllBytes(rectified.get("9105"))));

        String files = new String(zip.get("_arquivos.csv"), StandardCharsets.UTF_8);
        assertThat(files).contains("RETIFICADA_COM_ESPELHO").contains(";ORIGINAL;").contains(";RETIFICADA;");
        String memory = new String(zip.get("_memoria-cfop-espelho.csv"), StandardCharsets.UTF_8);
        assertThat(memory).contains(";2124;6124;S;").contains(";2556;6556;N;");
        String out = new String(zip.get("_fora-da-exportacao.csv"), StandardCharsets.UTF_8);
        assertThat(out).contains("CANCELADA").contains("CFOP_RETIFICADO_SAIDA").contains("1:6405")
                .contains("RETIFICADA_INCONSISTENTE").contains("XML_ILEGIVEL");
        assertThat(new String(zip.get("_leia-me.txt"), StandardCharsets.UTF_8)).contains("assinatura digital").contains("NÃO é válida");

        // CT-XES-12: nothing stored, nothing changed
        assertThat(storageFiles()).isEqualTo(filesBefore);
        assertThat(snapshot()).containsAllEntriesOf(before.entrySet().stream().filter(entry -> Files.exists(Path.of(entry.getKey())))
                .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)));
        assertThat(jdbc.queryForObject("SELECT rectified_file_path FROM fiscal_documents WHERE id = ?", String.class, ids.get("9101")))
                .isEqualTo(retifiedBefore);
        assertThat(jdbc.queryForObject("SELECT effective_cfop FROM fiscal_document_items WHERE document_id = ?", String.class, ids.get("9101")))
                .isEqualTo("2124");

        // CT-XES-26: history and logs
        Map<String, Object> history = jdbc.queryForMap("SELECT format, mirrored_notes, mirrored_items, exported_notes, file_sha256 FROM dominio_exports WHERE company_id = ?", companyE);
        assertThat(history.get("format")).isEqualTo("XML_ESPELHO");
        assertThat(((Number) history.get("mirrored_notes")).intValue()).isEqualTo(2);
        assertThat(((Number) history.get("mirrored_items")).intValue()).isEqualTo(2);
        assertThat(history.get("file_sha256")).isEqualTo(sha(zip.get("_arquivos.csv")));
        assertThat(output.getAll()).doesNotContain("11222333000181").doesNotContain(F1).doesNotContain("2626114447770001");
        JsonNode list = it.ok(get(EXPORTS + "?companyId=" + companyE), admin);
        assertThat(list.get("content").get(0).get("format").asText()).isEqualTo("XML_ESPELHO");
        assertThat(list.get("content").get(0).get("mirroredItems").asInt()).isEqualTo(2);
    }

    @Test
    void anotherFirmOrACompanyOutOfThePortfolioIsA404AndABlockedFirmStillExports() throws Exception {
        for (String token : new String[]{adminE2, fiscalWithoutE}) {
            for (String route : new String[]{"/xml/preview", "/xml"}) {
                MvcResult result = it.call(post(EXPORTS + route).contentType(MediaType.APPLICATION_JSON).content(body(Map.of())), token);
                assertThat(ReformItSupport.status(result)).isEqualTo(404);
                assertThat(it.code(result)).isEqualTo("error.Company.not.found");
            }
        }
        MvcResult blocked = it.call(post(EXPORTS + "/xml").contentType(MediaType.APPLICATION_JSON).content(body(companyZ, Map.of())), adminZ);
        assertThat(ReformItSupport.status(blocked)).isEqualTo(200);
    }

    @Test
    void settingsOfferOnlyTheXmlWhenTheTxtLayoutIsEmpty() throws Exception {
        JsonNode settings = it.ok(get(EXPORTS + "/settings"), admin);
        assertThat(settings.get("formats")).hasSize(1);
        assertThat(settings.get("formats").get(0).asText()).isEqualTo("XML_ESPELHO");
        assertThat(settings.get("defaultFormat").asText()).isEqualTo("XML_ESPELHO");
        assertThat(settings.get("txtAvailable").asBoolean()).isFalse();
        assertThat(settings.get("xmlMirrorAvailable").asBoolean()).isTrue();
    }

    // ------------------------------------------------------------------ helpers

    private String nameOf(String number) {
        return jdbc.queryForObject("SELECT access_key FROM fiscal_documents WHERE id = ?", String.class, ids.get(number)) + ".xml";
    }

    /** Files in the folders of the fictitious notes (the storage must not gain any, XES-RN-12). */
    private long storageFiles() throws Exception {
        long total = 0;
        for (Path folder : java.util.stream.Stream.concat(originals.values().stream(), rectified.values().stream()).map(Path::getParent).distinct().toList()) {
            try (var files = Files.walk(folder)) {
                total += files.filter(Files::isRegularFile).count();
            }
        }
        return total;
    }

    private Map<String, byte[]> snapshot() throws Exception {
        Map<String, byte[]> all = new LinkedHashMap<>();
        for (Path path : java.util.stream.Stream.concat(originals.values().stream(), rectified.values().stream()).toList()) {
            if (Files.exists(path)) {
                all.put(path.toString(), Files.readAllBytes(path));
            }
        }
        return all;
    }

    private String body(Map<String, Object> extra) throws Exception {
        return body(companyE, extra);
    }

    private String body(String company, Map<String, Object> extra) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("companyId", company);
        body.put("dataEmissaoInicio", "2026-11-01");
        body.put("dataEmissaoFim", "2026-11-30");
        body.putAll(extra);
        return json.writeValueAsString(body);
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

    private static int differences(byte[] first, byte[] second) {
        int count = 0;
        for (int index = 0; index < first.length; index++) {
            if (first[index] != second[index]) {
                count++;
            }
        }
        return count;
    }

    private static String sha(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    private static String xml(String key, Item[] items, boolean useFileCfop) {
        StringBuilder det = new StringBuilder();
        for (Item item : items) {
            det.append("<det nItem=\"").append(item.number()).append("\"><prod><cProd>").append(item.code()).append("</cProd><CFOP>")
                    .append(useFileCfop ? item.fileCfop() : item.supplierCfop()).append("</CFOP><vProd>10.00</vProd></prod></det>\n");
        }
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<nfeProc xmlns=\"http://www.portalfiscal.inf.br/nfe\"><NFe><infNFe Id=\"NFe"
                + key + "\"><ide><idDest>2</idDest></ide><emit><CNPJ>" + F1 + "</CNPJ></emit>\n" + det
                + "</infNFe><Signature><SignatureValue>AAAA</SignatureValue></Signature></NFe></nfeProc>\n";
    }

    private void note(String company, String number, String issuedAt, String status, String role, String review, boolean isRectified,
                      Item... items) throws Exception {
        String id = UUID.randomUUID().toString();
        String key = String.format("26261144477700016155001%09d1%08d0", Integer.parseInt(number), ++keySerial);
        Path original = Path.of(storage.store(UUID.fromString(company), key, xml(key, items, false).getBytes(StandardCharsets.UTF_8)));
        originals.put(number, original);
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " xml_file_path, direction, company_role, status, issue_date, metadata_version, number, series, access_key,"
                        + " issuer_name, issuer_document, issuer_document_type, recipient_name, recipient_document, recipient_document_type,"
                        + " review_status, total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount,"
                        + " header_destination_type)"
                        + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, ?, 'INBOUND', ?, ?, ?, 0, ?, '1', ?, 'Fornecedor Exemplo', ?, 'CNPJ',"
                        + " 'Comércio Exemplo Ltda', '11222333000181', 'CNPJ', ?, 10, 0, 0, 0, 0, 0, '2')",
                id, Timestamp.valueOf(NOW), company, original.toString(), role, status, Timestamp.valueOf(LocalDateTime.parse(issuedAt)), number,
                key, F1, review);
        for (Item item : items) {
            jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, description, cfop, effective_cfop,"
                            + " total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?, 10, 0, 0, 0, 0, 0)",
                    UUID.randomUUID().toString(), id, item.number(), item.code(), "Produto " + item.code(), item.supplierCfop(),
                    item.effectiveCfop());
        }
        if (isRectified) {
            Path file = Path.of(storage.store(UUID.fromString(company), "RECT" + key, xml(key, items, true).getBytes(StandardCharsets.UTF_8)));
            rectified.put(number, file);
            jdbc.update("UPDATE fiscal_documents SET rectified_file_path = ?, last_rectification_checked_at = ? WHERE id = ?",
                    file.toString(), Timestamp.valueOf(LocalDateTime.of(2026, 12, 9, 9, 0)), id);
        }
        ids.put(number, id);
    }
}
