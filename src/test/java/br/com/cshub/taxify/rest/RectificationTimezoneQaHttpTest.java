package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.service.FiscalXmlRectificationScheduler;
import br.com.cshub.taxify.support.NsuXmls;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA of the rectification time-zone fix (branch fix/retificacao-fuso-horario) over REAL HTTP, JVM in UTC (the container's
 * zone; the test is skipped otherwise, run with -DargLine=-Duser.timezone=UTC): a product rule created/edited through
 * the API rectifies the note by itself (listener), list/filter/products/PDF/XML serve the rectified version, the scheduler
 * does not recheck a note up to date and fixes one stamped in Recife time, other firms get 404, own/canceled notes are
 * not rectified. Fictitious data only, local MySQL only, removed at the end.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"fiscal-xml.rectification.enabled=true", "fiscal-xml.rectification.cron=-"})
class RectificationTimezoneQaHttpTest {

    private static final String BASE = "http://localhost:%d/taxify-service/api/v1";
    private static final DateTimeFormatter BR = DateTimeFormatter.ofPattern("dd/MM/yyyy");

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
    private FiscalXmlRectificationScheduler scheduler;

    private final HttpClient http = HttpClient.newHttpClient();
    private ReformItSupport it;
    private ListAppender<ILoggingEvent> logs;
    private final List<String> sensitive = new ArrayList<>();
    private String companyId;
    private String cnpj;
    private String admin;
    private String adminB;
    private int serial = 100;
    private String planId;

    record Resp(int status, byte[] body, ObjectMapper mapper) {
        String text() {
            return new String(body, StandardCharsets.UTF_8);
        }

        JsonNode json() {
            return mapper.readTree(body);
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        Assumptions.assumeTrue("UTC".equals(ZoneId.systemDefault().getId()) || TimeZone.getDefault().getRawOffset() == 0,
                "JVM must be in UTC (the container's zone)");
        logs = new ListAppender<>();
        logs.start();
        ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).addAppender(logs);
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, LocalDateTime.now(), "qarf");
        it.assumeLocalDatabase();
        String e1 = it.firm("Escritorio Retif Exemplo", "ACTIVE");
        cnpj = ReformItSupport.randomCnpj();
        companyId = it.company(e1, "Empresa Retif Exemplo Ltda", cnpj, null);
        planId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano QA', ?)",
                planId, Timestamp.valueOf(LocalDateTime.now()), e1);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'FISCAL_XML_IMPORT')", planId);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'it', ?, ?, ?, ?)", UUID.randomUUID().toString(), Timestamp.valueOf(LocalDateTime.now()),
                LocalDate.now().minusDays(30), LocalDate.now().plusDays(30), companyId, planId);
        String e2 = it.firm("Escritorio Retif Dois", "ACTIVE");
        it.company(e2, "Outra Retif Exemplo Ltda", ReformItSupport.randomCnpj(), null);
        it.user(e1, "admin", "ADMIN", null);
        it.user(e2, "admin2", "ADMIN", null);
        admin = it.token("admin");
        adminB = it.token("admin2");
        sensitive.addAll(List.of(cnpj, "Empresa Retif Exemplo", "Outra Retif Exemplo", "@exemplo.test"));
    }

    @AfterEach
    void tearDown() {
        if (logs != null) {
            ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).detachAppender(logs);
            List<String> offenders = new ArrayList<>();
            for (ILoggingEvent event : logs.list) {
                String message = event.getFormattedMessage();
                if (!(message.contains("ectification") || message.contains("Rule for product"))) {
                    continue;
                }
                for (String s : sensitive) {
                    if (message.contains(s)) {
                        offenders.add(s + " in: " + message);
                    }
                }
            }
            assertThat(offenders).as("sensitive data in the rectification logs").isEmpty();
        }
        if (it != null) {
            jdbc.update("DELETE FROM invoice_audit_log WHERE company_id = ?", companyId);
            jdbc.update("DELETE FROM product_fiscal_rules WHERE company_id = ?", companyId);
            jdbc.update("DELETE FROM subscriptions WHERE company_id = ?", companyId);
            jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", planId);
            jdbc.update("DELETE FROM plans WHERE id = ?", planId);
            it.removeAll();
        }
    }

    // ============================================================================ CA-1, 2, 3, 4, 6

    @Test
    void ruleCreatedAndEditedRectifiesTheNoteAndEveryViewServesTheNewVersion() throws Exception {
        String id = importNote("6105");
        assertThat(cfopsOf(id)).containsExactly("6105");

        Resp created = send("POST", "/product-fiscal-rules", admin, body("1", "2556", null));
        assertThat(created.status).as(created.text()).isIn(200, 201);
        String ruleId = created.json().get("id").asText();

        // no manual click: the listener rectifies in a few seconds
        waitFor(() -> "2556".equals(effective(id)), 30);
        assertThat(cfopsOf(id)).containsExactly("2556");
        JsonNode summary = summaryOf(id, Map.of("cfops", List.of("2556")));
        assertThat(summary).as("filter by the new CFOP finds the note").isNotNull();
        assertThat(summary.get("retificada").asBoolean()).isTrue();
        assertThat(summary.get("divergencias") == null || summary.get("divergencias").isNull()
                || summary.get("divergencias").get("errors").asInt() == 0).as("no CFOP divergence").isTrue();
        assertThat(summaryOf(id, Map.of("cfops", List.of("6105")))).as("filter by the old CFOP no longer finds it").isNull();
        assertThat(summaryOf(id, Map.of("divergencia", true))).as("no divergence left").isNull();
        JsonNode produtos = send("GET", "/integrations/xmls/" + id + "/produtos", admin, null).json();
        assertThat(produtos.get(0).get("cfop").asText()).isEqualTo("2556");
        System.out.println("QA-RF stamp=" + jdbc.queryForObject("SELECT last_rectification_checked_at FROM fiscal_documents WHERE id = ?",
                Timestamp.class, id) + " ruleModified=" + jdbc.queryForObject(
                "SELECT last_modified_date FROM product_fiscal_rules WHERE id = ?", Timestamp.class, ruleId) + " nowJvm=" + LocalDateTime.now());

        // CA-3 PDF with the notice, date in Recife
        String expectedDate = LocalDate.now(ZoneId.of("America/Recife")).format(BR);
        String pdf = pdfText(id);
        assertThat(pdf).contains("2556").doesNotContain("6105");
        assertThat(pdf.replaceAll("\\s+", " ")).doesNotContain("reflete o XML original").contains("reflete a versão retificada");
        assertThat(pdf.replaceAll("\\s+", " ")).contains("Versão retificada pelo Taxify em " + expectedDate)
                .contains("difere do XML autorizado na SEFAZ");

        // CA-4 XML: rectified by default, original with retificado=false
        assertThat(send("GET", "/integrations/xmls/" + id + "/xml", admin, null).text()).contains("<CFOP>2556</CFOP>");
        assertThat(send("GET", "/integrations/xmls/" + id + "/xml?retificado=true", admin, null).text()).contains("<CFOP>2556</CFOP>");
        assertThat(send("GET", "/integrations/xmls/" + id + "/xml?retificado=false", admin, null).text())
                .contains("<CFOP>6105</CFOP>").doesNotContain("<CFOP>2556</CFOP>");

        // CA-6 isolation: another firm
        assertThat(send("GET", "/integrations/xmls/" + id + "/pdf", adminB, null).status).isEqualTo(404);
        assertThat(send("GET", "/integrations/xmls/" + id + "/xml", adminB, null).status).isEqualTo(404);
        assertThat(send("GET", "/integrations/xmls/" + id + "/pdf", null, null).status).isEqualTo(401);
        assertThat(send("GET", "/integrations/xmls/" + id + "/xml", null, null).status).isEqualTo(401);

        // CA-2 edit the rule to another CFOP: the note is updated again
        Map<String, Object> edit = new LinkedHashMap<>(json.readValue(body("1", "2102", ruleId), Map.class));
        Resp put = send("PUT", "/product-fiscal-rules/" + ruleId, admin, json.writeValueAsString(edit));
        assertThat(put.status).as(put.text()).isEqualTo(200);
        waitFor(() -> "2102".equals(effective(id)), 30);
        assertThat(cfopsOf(id)).containsExactly("2102");
        assertThat(summaryOf(id, Map.of("divergencia", true))).isNull();
        assertThat(pdfText(id)).contains("2102").doesNotContain("2556");
        assertThat(pdfText(id).replaceAll("\\s+", " ")).doesNotContain("reflete o XML original");
        assertThat(send("GET", "/integrations/xmls/" + id + "/xml", admin, null).text()).contains("<CFOP>2102</CFOP>");
        assertThat(send("GET", "/integrations/xmls/" + id + "/xml?retificado=false", admin, null).text()).contains("<CFOP>6105</CFOP>");
    }

    // ============================================================================ CA-3/4 note without rectification

    @Test
    void noteWithoutRectificationKeepsPdfWithoutNoticeAndXmlOriginalInBothModes() throws Exception {
        String id = importNote("6102");
        String pdf = pdfText(id).replaceAll("\\s+", " ");
        assertThat(pdf).contains("6102").doesNotContain("Versão retificada");
        for (String q : new String[]{"", "?retificado=false", "?retificado=true"}) {
            assertThat(send("GET", "/integrations/xmls/" + id + "/xml" + q, admin, null).text()).as(q).contains("<CFOP>6102</CFOP>");
        }
    }

    // ============================================================================ CA-5 scheduler

    @Test
    void schedulerSkipsNoteUpToDateAndFixesNoteStampedInRecifeTime() throws Exception {
        String upToDate = importNote("6105");
        String stale = importNote("6105");
        Resp created = send("POST", "/product-fiscal-rules", admin, body("1", "2556", null));
        String ruleId = created.json().get("id").asText();
        waitFor(() -> "2556".equals(effective(upToDate)) && "2556".equals(effective(stale)), 30);
        Thread.sleep(500);

        // already rectified and up to date: a round does not touch it (stamp and audit rows unchanged)
        Timestamp stampBefore = stamp(upToDate);
        int auditBefore = audit(upToDate);
        scheduler.rectifyAllCompanies();
        assertThat(stamp(upToDate)).as("note up to date is not rechecked").isEqualTo(stampBefore);
        assertThat(audit(upToDate)).isEqualTo(auditBefore);

        // the old bug's state: stamp written in Recife wall time (3 h behind UTC), rule edited 1 h ago (UTC); the rule
        // diverges again (the CFOP stored in the rule changed, the note pointer was lost)
        LocalDateTime utcNow = LocalDateTime.now();
        jdbc.update("UPDATE fiscal_documents SET last_rectification_checked_at = ? WHERE id = ?", Timestamp.valueOf(utcNow.minusHours(3)), stale);
        jdbc.update("UPDATE product_fiscal_rules SET cfop_correto = '2102', last_modified_date = ? WHERE id = ?",
                Timestamp.valueOf(utcNow.minusHours(1)), ruleId);
        jdbc.update("UPDATE fiscal_document_items SET effective_cfop = cfop WHERE document_id = ?", stale);
        assertThat(cfopsOf(stale)).containsExactly("6105");

        scheduler.rectifyAllCompanies();
        assertThat(effective(stale)).as("scheduler corrects the stale note in one round").isEqualTo("2102");
        assertThat(cfopsOf(stale)).containsExactly("2102");
        assertThat(stamp(stale).toLocalDateTime()).as("new stamp in the JVM (UTC) clock").isAfter(utcNow.minusMinutes(1));
        // second round: nothing left to do for the same note
        Timestamp afterFix = stamp(stale);
        scheduler.rectifyAllCompanies();
        assertThat(stamp(stale)).isEqualTo(afterFix);
    }

    // ============================================================================ CA-7

    @Test
    void ownIssueAndCanceledNotesAreNotRectified() throws Exception {
        String own = importNote("6105");
        String canceled = importNote("6105");
        jdbc.update("UPDATE fiscal_documents SET direction = 'OUTBOUND', company_role = 'ISSUER' WHERE id = ?", own);
        jdbc.update("UPDATE fiscal_documents SET status = 'CANCELED' WHERE id = ?", canceled);
        String ok = importNote("6105");
        send("POST", "/product-fiscal-rules", admin, body("1", "2556", null));
        waitFor(() -> "2556".equals(effective(ok)), 30);
        Thread.sleep(1000);
        assertThat(effective(own)).isEqualTo("6105");
        assertThat(effective(canceled)).isEqualTo("6105");
        assertThat(jdbc.queryForObject("SELECT rectified_file_path FROM fiscal_documents WHERE id = ?", String.class, own)).isNull();
        assertThat(jdbc.queryForObject("SELECT rectified_file_path FROM fiscal_documents WHERE id = ?", String.class, canceled)).isNull();
        // manual endpoint refuses them too
        assertThat(send("POST", "/integrations/xmls/" + own + "/retificar", admin, null).status).isEqualTo(400);
        assertThat(send("POST", "/integrations/xmls/" + canceled + "/retificar", admin, null).status).isEqualTo(400);
    }

    // ============================================================================ helpers

    private String body(String product, String cfop, String id) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (id != null) {
            m.put("id", id);
        }
        m.put("companyId", companyId);
        m.put("codigoProduto", product);
        m.put("descricaoProduto", "PRODUTO FICTICIO");
        m.put("cfopCorreto", cfop);
        return json.writeValueAsString(m);
    }

    /** Imports a received NF-e (interstate, idDest 2) issued two days ago, with the given CFOP on its only item (cProd 1). */
    private String importNote(String cfop) throws Exception {
        int number = ++serial + (int) (System.nanoTime() % 5000) * 10;
        String dhEmi = LocalDateTime.now().minusDays(2).withNano(0) + "-03:00";
        String issuer = ReformItSupport.randomCnpj();
        String xml = new String(NsuXmls.nfe("55", issuer, cnpj, dhEmi, number, cfop, "100.00"), StandardCharsets.UTF_8)
                .replace("<tpNF>1</tpNF>", "<tpNF>1</tpNF><idDest>2</idDest>");
        String boundary = "----qarf" + UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"companyId\"\r\n\r\n" + companyId + "\r\n")
                .getBytes(StandardCharsets.UTF_8));
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"nota.xml\"\r\n"
                + "Content-Type: application/xml\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(xml.getBytes(StandardCharsets.UTF_8));
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create(BASE.formatted(port) + "/integrations/xmls/importar"))
                .header("Authorization", "Bearer " + admin).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        String key = NsuXmls.key(issuer, "2611", "55", number);
        List<String> ids = jdbc.queryForList("SELECT id FROM fiscal_documents WHERE company_id = ? AND number = ? AND deleted = 0",
                String.class, companyId, String.valueOf(number));
        assertThat(ids).as("imported note " + number + " (" + key.length() + ")").hasSize(1);
        sensitive.add(issuer);
        return ids.get(0);
    }

    private String effective(String id) {
        List<String> v = jdbc.queryForList("SELECT effective_cfop FROM fiscal_document_items WHERE document_id = ?", String.class, id);
        return v.isEmpty() ? null : v.get(0);
    }

    private Timestamp stamp(String id) {
        return jdbc.queryForObject("SELECT last_rectification_checked_at FROM fiscal_documents WHERE id = ?", Timestamp.class, id);
    }

    private int audit(String id) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM invoice_audit_log WHERE external_invoice_key = "
                + "(SELECT COALESCE(access_key, id) FROM fiscal_documents WHERE id = ?)", Integer.class, id);
        return n == null ? 0 : n;
    }

    /** The list's CFOP of the note (what the screen shows), by HTTP. */
    private List<String> cfopsOf(String id) throws Exception {
        JsonNode row = summaryOf(id, Map.of());
        assertThat(row).as("note in the list").isNotNull();
        List<String> cfops = new ArrayList<>();
        row.get("cfops").forEach(n -> cfops.add(n.asText()));
        return cfops;
    }

    private JsonNode summaryOf(String id, Map<String, Object> extra) throws Exception {
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("companyId", companyId);
        filter.put("dataEmissaoInicio", LocalDate.now().minusDays(10).toString());
        filter.put("dataEmissaoFim", LocalDate.now().plusDays(1).toString());
        filter.putAll(extra);
        filter.put("pagination", Map.of("page", 0, "size", 100));
        Resp r = send("POST", "/integrations/xmls", admin, json.writeValueAsString(filter));
        assertThat(r.status).as(r.text()).isEqualTo(200);
        for (JsonNode n : r.json().get("content")) {
            if (id.equals(n.get("id").asText())) {
                return n;
            }
        }
        return null;
    }

    private String pdfText(String id) throws Exception {
        Resp r = send("GET", "/integrations/xmls/" + id + "/pdf", admin, null);
        assertThat(r.status).isEqualTo(200);
        try (var doc = Loader.loadPDF(r.body)) {
            return new PDFTextStripper().getText(doc);
        }
    }

    private void waitFor(BooleanSupplier condition, int seconds) throws Exception {
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(200);
        }
        assertThat(condition.getAsBoolean()).as("condition within " + seconds + "s").isTrue();
    }

    private Resp send(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(BASE.formatted(port) + path))
                .header("Content-Type", "application/json").header("Accept-Language", "pt-BR");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<byte[]> response = http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        return new Resp(response.statusCode(), response.body(), json);
    }
}
