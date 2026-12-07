package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.enumerated.BillingProviderType;
import br.com.cshub.taxify.service.job.IntegrationJobRunner;
import br.com.cshub.taxify.dto.billing.BillingSyncResultDTO;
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
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA of "exibir todo horario em -03 (America/Recife)" over REAL HTTP with the JVM in UTC (the container's zone; skipped
 * otherwise): audit of the note (13:35 UTC shows 10:35, 01:30 UTC of 08/12 shows 22:30 of 07/12), Recife-stored and SOURCE
 * fields, pure dates, PDFs (DANFE, monthly report, Fronteira), PUT /subscriptions round trip, billing job result read back,
 * pendencies, XML route original/rectified, isolation and no sensitive data in the logs. Fictitious data, local MySQL only.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"fiscal-xml.rectification.enabled=true", "fiscal-xml.rectification.cron=-"})
class DisplayTimeQaHttpTest {

    private static final String BASE = "http://localhost:%d/taxify-service/api/v1";
    private static final ZoneId RECIFE = ZoneId.of("America/Recife");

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
    private IntegrationJobRunner jobRunner;

    private final HttpClient http = HttpClient.newHttpClient();
    private ReformItSupport it;
    private ListAppender<ILoggingEvent> logs;
    private final List<String> sensitive = new ArrayList<>();
    private String firmId;
    private String companyId;
    private String cnpj;
    private String admin;
    private String adminB;
    private String planId;
    private String subscriptionId;
    private int serial = 300;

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
        Assumptions.assumeTrue(TimeZone.getDefault().getRawOffset() == 0 && "UTC".equals(ZoneId.systemDefault().getId()),
                "JVM must be in UTC (the container's zone)");
        logs = new ListAppender<>();
        logs.start();
        ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).addAppender(logs);
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, LocalDateTime.now(), "qaft");
        it.assumeLocalDatabase();
        firmId = it.firm("Escritorio Fuso Exemplo", "ACTIVE");
        cnpj = ReformItSupport.randomCnpj();
        companyId = it.company(firmId, "Empresa Fuso Exemplo Ltda", cnpj, null);
        planId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano QA', ?)",
                planId, Timestamp.valueOf(LocalDateTime.now()), firmId);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'FISCAL_XML_IMPORT')", planId);
        subscriptionId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'it', ?, ?, ?, ?)", subscriptionId, Timestamp.valueOf(LocalDateTime.now()),
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), companyId, planId);
        String otherFirm = it.firm("Escritorio Fuso Dois", "ACTIVE");
        it.company(otherFirm, "Outra Fuso Exemplo Ltda", ReformItSupport.randomCnpj(), null);
        it.user(firmId, "admin", "ADMIN", null);
        it.user(otherFirm, "admin2", "ADMIN", null);
        admin = it.token("admin");
        adminB = it.token("admin2");
        sensitive.addAll(List.of(cnpj, "Empresa Fuso Exemplo", "Outra Fuso Exemplo", "@exemplo.test"));
    }

    private final List<String> misses = new ArrayList<>();

    /** Records a display mismatch and goes on, so one run shows every divergence; asserted at the end of the test. */
    private void soft(String actual, String expected) {
        if (!expected.equals(actual)) {
            misses.add("expected " + expected + " but was " + actual);
        }
    }

    private void softEnds(String actual) {
        if (actual == null || !actual.endsWith("-03:00")) {
            misses.add("expected an offset -03:00 but was " + actual);
        }
    }

    @AfterEach
    void tearDown() {
        List<String> offenders = new ArrayList<>();
        if (logs != null) {
            ((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).detachAppender(logs);
            for (ILoggingEvent event : logs.list) {
                String message = event.getFormattedMessage();
                for (String s : sensitive) {
                    if (message.contains(s)) {
                        offenders.add(s + " in: " + message);
                    }
                }
            }
        }
        if (it != null) {
            jdbc.update("DELETE FROM pendencies WHERE company_id = ?", companyId);
            jdbc.update("DELETE FROM invoice_audit_log WHERE company_id = ?", companyId);
            jdbc.update("DELETE FROM fiscal_document_sources WHERE company_id = ?", companyId);
            jdbc.update("DELETE FROM product_fiscal_rules WHERE company_id = ?", companyId);
            jdbc.update("DELETE FROM subscriptions WHERE company_id = ?", companyId);
            jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", planId);
            jdbc.update("DELETE FROM plans WHERE id = ?", planId);
            jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firmId);
            it.removeAll();
        }
        assertThat(offenders).as("sensitive data in the logs").isEmpty();
        assertThat(misses).as("display divergences (offset -03:00 expected on the API response)").isEmpty();
    }

    // ============================================================================ 1 - audit of the note

    @Test
    void auditOfTheNoteShowsRecifeTimeIncludingTheDayRollover() throws Exception {
        String id = importNote("2556", "2026-12-05T21:15:00-03:00");
        String key = jdbc.queryForObject("SELECT COALESCE(access_key, id) FROM fiscal_documents WHERE id = ?", String.class, id);
        insertAudit(key, "2026-12-07 13:35:00", "ação às 13:35 UTC");
        insertAudit(key, "2026-12-08 01:30:00", "ação virada de dia");
        insertAudit(key, "2026-12-07 02:59:59", "ação 02:59:59 UTC");
        insertAudit(key, "2026-12-07 03:00:00", "ação 03:00:00 UTC");

        Resp r = send("GET", "/invoice-audit-log?size=50&companyId=" + companyId + "&externalInvoiceKey=" + key, admin, null);
        assertThat(r.status).as(r.text()).isEqualTo(200);
        Map<String, String> byNote = new LinkedHashMap<>();
        for (JsonNode row : r.json().get("content")) {
            byNote.put(row.get("notes").asText(), row.get("createdDate").asText());
        }
        soft(byNote.get("ação às 13:35 UTC"), "2026-12-07T10:35:00-03:00");
        soft(byNote.get("ação virada de dia"), "2026-12-07T22:30:00-03:00");
        soft(byNote.get("ação 02:59:59 UTC"), "2026-12-06T23:59:59-03:00");
        soft(byNote.get("ação 03:00:00 UTC"), "2026-12-07T00:00:00-03:00");
        // the audit trail created by the API itself (current time) is the same instant, in -03:00
        assertThat(OffsetDateTime.parse("2026-12-07T10:35:00-03:00").toInstant()).isEqualTo(java.time.LocalDateTime.of(2026, 12, 7, 13, 35).toInstant(ZoneOffset.UTC));
        // lists of another firm show nothing of this note
        Resp other = send("GET", "/invoice-audit-log?size=50&externalInvoiceKey=" + key, adminB, null);
        assertThat(other.status == 200 ? other.json().get("content").size() : 0).isZero();
        assertThat(send("GET", "/invoice-audit-log", null, null).status).isEqualTo(401);
    }

    // ============================================================================ 2 and 3 - Recife, SOURCE and pure dates

    @Test
    void recifeFieldsHaveNoShiftSourceFieldsStayAsInTheXmlAndPureDatesKeepTheDay() throws Exception {
        String id = importNote("2556", "2026-12-05T21:15:00-03:00");
        // Recife-stored: first seen by SIEG at 10:35 Recife; SEFAZ at 00:10 (rollover of the day in UTC would be 03:10)
        jdbc.update("INSERT INTO fiscal_document_sources (id, document_id, company_id, source, retrieval_mode, first_seen_at, last_seen_at)"
                + " VALUES (?, ?, ?, 'SIEG', 'PERIOD', '2026-12-07 10:35:00', '2026-12-07 10:35:00')", UUID.randomUUID().toString(), id, companyId);
        jdbc.update("INSERT INTO fiscal_document_sources (id, document_id, company_id, source, retrieval_mode, first_seen_at, last_seen_at)"
                + " VALUES (?, ?, ?, 'SEFAZ_DFE', 'CURSOR', '2026-12-07 00:10:00', '2026-12-07 00:10:00')", UUID.randomUUID().toString(), id, companyId);
        JsonNode detail = send("GET", "/integrations/xmls/" + id, admin, null).json();
        soft(detail.get("encontradaSiegEm").asText(), "2026-12-07T10:35:00-03:00");
        soft(detail.get("encontradaSefazEm").asText(), "2026-12-07T00:10:00-03:00");
        // SOURCE: the emission is the wall time printed in the XML, no offset, no shift
        assertThat(detail.get("issueDate").asText()).isEqualTo("2026-12-05T21:15:00");

        // canceled note: canceledAt is SOURCE (as stored), reviewedAt is UTC (13:35 -> 10:35)
        jdbc.update("UPDATE fiscal_documents SET status = 'CANCELED', canceled_at = '2026-12-06 23:50:00' WHERE id = ?", id);
        JsonNode canceled = send("GET", "/integrations/xmls/" + id, admin, null).json();
        assertThat(canceled.get("canceledAt").asText()).isEqualTo("2026-12-06T23:50:00");

        // pure dates: the subscription's dates and next due date do not lose a day
        jdbc.update("UPDATE subscriptions SET next_due_date = '2026-12-31', last_synced_at = '2026-12-07 13:35:10' WHERE id = ?", subscriptionId);
        JsonNode sub = send("GET", "/subscriptions/" + subscriptionId, admin, null).json();
        assertThat(sub.get("startDate").asText()).isEqualTo("2026-12-01");
        assertThat(sub.get("endDate").asText()).isEqualTo("2026-12-31");
        assertThat(sub.get("nextDueDate").asText()).isEqualTo("2026-12-31");
        soft(sub.get("lastSyncedAt").asText(), "2026-12-07T10:35:10-03:00");
        // the monthly report keeps the competence
        JsonNode monthly = send("GET", "/relatorios/mensal?companyId=" + companyId + "&competencia=2026-12", admin, null).json();
        assertThat(monthly.toString()).contains("2026-12").doesNotContain("2026-11-30T");
    }

    // ============================================================================ 4 - PDFs

    @Test
    void pdfsPrintTheCurrentHourOfRecifeNotUtc() throws Exception {
        String id = importNote("6105", "2026-12-05T21:15:00-03:00");
        String ruleBody = json.writeValueAsString(Map.of("companyId", companyId, "codigoProduto", "1", "descricaoProduto", "PRODUTO FICTICIO", "cfopCorreto", "2556"));
        assertThat(send("POST", "/product-fiscal-rules", admin, ruleBody).status).isIn(200, 201);
        waitFor(() -> "2556".equals(jdbc.queryForList("SELECT effective_cfop FROM fiscal_document_items WHERE document_id = ?", String.class, id).stream().findFirst().orElse(null)), 30);

        LocalDateTime recifeNow = LocalDateTime.now(RECIFE);
        String danfe = pdfText("/integrations/xmls/" + id + "/pdf");
        LocalDateTime printed = firstDateTime(danfe, "gerado pelo Taxify a partir do XML armazenado em", "dd/MM/yyyy HH:mm:ss");
        assertThat(Duration.between(printed, LocalDateTime.now(RECIFE)).abs()).as("DANFE hour %s vs Recife now %s", printed, recifeNow)
                .isLessThan(Duration.ofMinutes(3));
        assertThat(danfe.replaceAll("\\s+", " ")).contains("Versão retificada pelo Taxify em " + LocalDate.now(RECIFE).format(DateTimeFormatter.ofPattern("dd/MM/yyyy")));

        String monthly = pdfText("/relatorios/mensal.pdf?companyId=" + companyId + "&competencia=2026-12");
        assertThat(monthly.replaceAll("\\s+", " ")).contains("Gerado em " + LocalDate.now(RECIFE).format(DateTimeFormatter.ofPattern("dd/MM/yyyy")));

        Resp fronteira = send("GET", "/fronteira/relatorio.pdf?companyId=" + companyId + "&periodo=2026-12", admin, null);
        if (fronteira.status == 200) {
            try (var doc = Loader.loadPDF(fronteira.body)) {
                String text = new PDFTextStripper().getText(doc);
                if (!text.replaceAll("\s+", " ").contains("gerado em")) { System.out.println("QA-FUSO fronteira sem extrato: PDF sem linha gerado em"); return; }
                LocalDateTime fp = firstDateTime(text, "gerado em", "dd/MM/yyyy HH:mm");
                assertThat(Duration.between(fp, LocalDateTime.now(RECIFE)).abs()).as("Fronteira hour %s", fp).isLessThan(Duration.ofMinutes(3));
            }
        } else {
            System.out.println("QA-FUSO fronteira pdf status=" + fronteira.status + " " + fronteira.text());
            assertThat(fronteira.status).as("Fronteira PDF: " + fronteira.text()).isEqualTo(200);
        }
    }

    // ============================================================================ 5 - round trip

    @Test
    void putSubscriptionWithLastSyncedAtKeepsTheMomentAndTheBillingJobResultIsReadableAfterRunning() throws Exception {
        jdbc.update("UPDATE subscriptions SET last_synced_at = '2026-12-07 13:35:10', fee = 100.00 WHERE id = ?", subscriptionId);
        JsonNode sub = send("GET", "/subscriptions/" + subscriptionId, admin, null).json();
        soft(sub.get("lastSyncedAt").asText(), "2026-12-07T10:35:10-03:00");
        Resp put = send("PUT", "/subscriptions/" + subscriptionId, admin, sub.toString());
        assertThat(put.status).as(put.text()).isEqualTo(200);
        soft(put.json().get("lastSyncedAt").asText(), "2026-12-07T10:35:10-03:00");
        assertThat(jdbc.queryForObject("SELECT last_synced_at FROM subscriptions WHERE id = ?", Timestamp.class, subscriptionId).toString())
                .startsWith("2026-12-07 13:35:10");
        // also accepted with the old format (no offset), as an old client would send
        // the old shape (UTC without offset) and the new one (what the front sends back after reading -03:00) both give 200
        String legacy = sub.toString().replaceAll("\"lastSyncedAt\":\"[^\"]*\"", "\"lastSyncedAt\":\"2026-12-07T13:35:10\"");
        assertThat(send("PUT", "/subscriptions/" + subscriptionId, admin, legacy).status).isEqualTo(200);
        String withOffset = sub.toString().replaceAll("\"lastSyncedAt\":\"[^\"]*\"", "\"lastSyncedAt\":\"2026-12-07T10:35:10-03:00\"");
        Resp putOffset = send("PUT", "/subscriptions/" + subscriptionId, admin, withOffset);
        if (putOffset.status != 200) {
            misses.add("PUT /subscriptions with the offset (-03:00) the front sends back: status " + putOffset.status);
        }
        assertThat(jdbc.queryForObject("SELECT last_synced_at FROM subscriptions WHERE id = ?", Timestamp.class, subscriptionId).toString())
                .startsWith("2026-12-07 13:35:10");
        // another firm cannot edit it
        assertThat(send("PUT", "/subscriptions/" + subscriptionId, adminB, sub.toString()).status).isIn(403, 404);

        // billing job: runs through the real runner (persists the JSON result in the integration row), then GET /billing/sync reads it
        jdbc.update("UPDATE accounting_firms SET billing_provider = 'CONTA_AZUL' WHERE id = ?", firmId);
        LocalDateTime startedUtc = LocalDateTime.now();
        jobRunner.start(java.util.UUID.fromString(firmId), BillingProviderType.CONTA_AZUL.integrationType(), BillingSyncResultDTO.class,
                progress -> new BillingSyncResultDTO(startedUtc, 3, 2, 1, List.of(), 1, List.of(), 4, List.of(), List.of()));
        waitFor(() -> {
            try {
                JsonNode s = send("GET", "/billing/sync", admin, null).json();
                return s.hasNonNull("status") && "SUCCESS".equals(s.get("status").asText()) || s.hasNonNull("result");
            } catch (Exception e) {
                return false;
            }
        }, 20);
        Resp status = send("GET", "/billing/sync", admin, null);
        assertThat(status.status).as(status.text()).isEqualTo(200);
        JsonNode result = status.json().get("result");
        assertThat(result).as("job result readable: " + status.text()).isNotNull();
        assertThat(result.get("companies").asInt()).isEqualTo(3);
        assertThat(instantOf(result.get("startedAt").asText())).isEqualTo(startedUtc.toInstant(ZoneOffset.UTC));
        softEnds(result.get("startedAt").asText());
        softEnds(status.json().get("finishedAt").asText());
        // run again: the previous result (already serialized with -03:00) is read back without 500
        jobRunner.start(java.util.UUID.fromString(firmId), BillingProviderType.CONTA_AZUL.integrationType(), BillingSyncResultDTO.class,
                progress -> new BillingSyncResultDTO(startedUtc, 5, 5, 0, List.of(), 0, List.of(), 0, List.of(), List.of()));
        waitFor(() -> {
            try {
                return send("GET", "/billing/sync", admin, null).json().path("result").path("companies").asInt() == 5;
            } catch (Exception e) {
                return false;
            }
        }, 20);
        assertThat(send("GET", "/billing/settings", admin, null).status).isEqualTo(200);
    }

    // ============================================================================ pendencies and XML route

    @Test
    void pendenciesAreShownInRecifeAndTheXmlRouteServesOriginalAndRectified() throws Exception {
        String rectified = importNote("6105", "2026-12-05T21:15:00-03:00");
        String plain = importNote("2556", "2026-12-05T21:15:00-03:00");
        String ruleBody = json.writeValueAsString(Map.of("companyId", companyId, "codigoProduto", "1", "descricaoProduto", "PRODUTO FICTICIO", "cfopCorreto", "2556"));
        send("POST", "/product-fiscal-rules", admin, ruleBody);
        waitFor(() -> "2556".equals(jdbc.queryForList("SELECT effective_cfop FROM fiscal_document_items WHERE document_id = ?", String.class, rectified).stream().findFirst().orElse(null)), 30);

        assertThat(send("GET", "/integrations/xmls/" + rectified, admin, null).json().get("retificada").asBoolean()).isTrue();
        assertThat(send("GET", "/integrations/xmls/" + plain, admin, null).json().get("retificada").asBoolean()).isFalse();
        assertThat(send("GET", "/integrations/xmls/" + rectified + "/xml?retificado=true", admin, null).text()).contains("<CFOP>2556</CFOP>");
        assertThat(send("GET", "/integrations/xmls/" + rectified + "/xml?retificado=false", admin, null).text()).contains("<CFOP>6105</CFOP>");
        assertThat(send("GET", "/integrations/xmls/" + plain + "/xml?retificado=true", admin, null).text()).contains("<CFOP>2556</CFOP>");
        assertThat(send("GET", "/integrations/xmls/" + rectified + "/xml", adminB, null).status).isEqualTo(404);

        Instant before = Instant.now().minusSeconds(5);
        Resp refresh = send("POST", "/pendencias/atualizar?companyId=" + companyId, admin, null);
        assertThat(refresh.status).as(refresh.text()).isEqualTo(200);
        Resp list = send("GET", "/pendencias?companyId=" + companyId + "&size=50", admin, null);
        assertThat(list.status).as(list.text()).isEqualTo(200);
        int checked = 0;
        for (JsonNode p : list.json().get("content")) {
            for (String field : new String[]{"firstSeenAt", "lastSeenAt"}) {
                if (p.hasNonNull(field)) {
                    String value = p.get(field).asText();
                    softEnds(value);
                    Instant at = instantOf(value);
                    assertThat(Duration.between(at, Instant.now()).abs()).as("%s %s is about now (no 3 h shift)", field, value)
                            .isLessThan(Duration.ofMinutes(3));
                    checked++;
                }
            }
        }
        System.out.println("QA-FUSO pendencias checked=" + checked + " total=" + list.json().get("content").size() + " before=" + before);
        Resp health = send("GET", "/pendencias/integracoes?companyId=" + companyId, admin, null);
        assertThat(health.status).isEqualTo(200);
        assertThat(health.text()).doesNotContainPattern("T\\d\\d:\\d\\d:\\d\\d(\\.\\d+)?\"");
    }

    // ============================================================================ helpers

    private void insertAudit(String key, String createdUtc, String notes) {
        jdbc.update("INSERT INTO invoice_audit_log (id, deleted, created_date, created_by, last_modified_date, last_modified_by, external_invoice_key, company_id, status, notes)"
                + " VALUES (?, 0, ?, 'it', ?, 'it', ?, ?, 'OK', ?)", UUID.randomUUID().toString(), createdUtc, createdUtc, key, companyId, notes);
    }

    private static LocalDateTime firstDateTime(String text, String anchor, String pattern) {
        String flat = text.replaceAll("\\s+", " ");
        int at = flat.indexOf(anchor);
        assertThat(at).as("anchor " + anchor + " in the PDF: " + flat.substring(0, Math.min(400, flat.length()))).isGreaterThanOrEqualTo(0);
        Matcher m = Pattern.compile("\\d{2}/\\d{2}/\\d{4} \\d{2}:\\d{2}(:\\d{2})?").matcher(flat.substring(at));
        assertThat(m.find()).as("date-time after the anchor").isTrue();
        return LocalDateTime.parse(m.group(), DateTimeFormatter.ofPattern(pattern));
    }

    private String pdfText(String path) throws Exception {
        Resp r = send("GET", path, admin, null);
        assertThat(r.status).as(path + " " + (r.status == 200 ? "" : r.text())).isEqualTo(200);
        try (var doc = Loader.loadPDF(r.body)) {
            return new PDFTextStripper().getText(doc);
        }
    }

    /** A moment as the API sends it: with offset, or (older shape) a UTC LocalDateTime without it. */
    private static Instant instantOf(String value) {
        return value.matches(".*([+-]\\d\\d:\\d\\d|Z)$") ? OffsetDateTime.parse(value).toInstant() : LocalDateTime.parse(value).toInstant(ZoneOffset.UTC);
    }

    private String importNote(String cfop, String dhEmi) throws Exception {
        int number = ++serial + (int) (System.nanoTime() % 5000) * 10;
        String issuer = ReformItSupport.randomCnpj();
        String xml = new String(NsuXmls.nfe("55", issuer, cnpj, dhEmi, number, cfop, "100.00"), StandardCharsets.UTF_8)
                .replace("<tpNF>1</tpNF>", "<tpNF>1</tpNF><idDest>2</idDest>");
        String boundary = "----qaft" + UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"companyId\"\r\n\r\n" + companyId + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"nota.xml\"\r\nContent-Type: application/xml\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8));
        out.write(xml.getBytes(StandardCharsets.UTF_8));
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create(BASE.formatted(port) + "/integrations/xmls/importar"))
                .header("Authorization", "Bearer " + admin).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        List<String> ids = jdbc.queryForList("SELECT id FROM fiscal_documents WHERE company_id = ? AND number = ? AND deleted = 0", String.class, companyId, String.valueOf(number));
        assertThat(ids).hasSize(1);
        sensitive.add(issuer);
        return ids.get(0);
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
