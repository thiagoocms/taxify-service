package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.NsuXmls;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA helper (not a regression test): seeds fictitious data in a LOCAL MySQL and keeps the real HTTP server up on port 5078
 * (JVM in UTC, schedulers off, rectification listener on) so the front can be exercised in a browser; stops when the file
 * named by -Dqa.stopFile appears. Runs only with -Dqa.live=true. Login goes to -Dqa.infoFile.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.DEFINED_PORT)
@TestPropertySource(properties = {"server.port=5078", "fiscal-xml.rectification.enabled=true", "fiscal-xml.rectification.cron=-"})
class DisplayTimeLiveServer {

    private static final String BASE = "http://localhost:5078/taxify-service/api/v1";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    private final HttpClient http = HttpClient.newHttpClient();
    private int serial = 2000;

    @Test
    void serve() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Boolean.getBoolean("qa.live"));
        ReformItSupport it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, LocalDateTime.now(), "qalt");
        it.assumeLocalDatabase();
        String firm = it.firm("Escritorio Live Exemplo", "ACTIVE");
        String planId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano QA', ?)",
                planId, Timestamp.valueOf(LocalDateTime.now()), firm);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'FISCAL_XML_IMPORT')", planId);
        it.user(firm, "admin", "ADMIN", null);
        String token = it.token("admin");
        String cnpj = ReformItSupport.randomCnpj();
        String company = it.company(firm, "Alfa Fuso Exemplo Ltda", cnpj, null);
        String subId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id, next_due_date, last_synced_at, fee)"
                + " VALUES (?, 0, ?, 'it', ?, ?, ?, ?, '2026-12-31', '2026-12-07 13:35:10', 150.00)", subId, Timestamp.valueOf(LocalDateTime.now()),
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), company, planId);
        String rectified = importNote(token, company, cnpj, "6105", 0);
        String plain = importNote(token, company, cnpj, "2556", 1);
        for (int i = 2; i < 8; i++) {
            importNote(token, company, cnpj, "2556", i);
        }
        String rule = json.writeValueAsString(Map.of("companyId", company, "codigoProduto", "1", "descricaoProduto", "PRODUTO FICTICIO", "cfopCorreto", "2556"));
        HttpResponse<String> created = post("/product-fiscal-rules", token, rule);
        assertThat(created.statusCode()).as(created.body()).isIn(200, 201);
        for (int i = 0; i < 60; i++) {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE id = ? AND rectified_file_path IS NOT NULL", Integer.class, rectified);
            if (n != null && n > 0) {
                break;
            }
            Thread.sleep(500);
        }
        String keyPlain = jdbc.queryForObject("SELECT COALESCE(access_key, id) FROM fiscal_documents WHERE id = ?", String.class, plain);
        for (String[] a : new String[][]{{"2026-12-07 13:35:00", "Acao as 13:35 UTC"}, {"2026-12-08 01:30:00", "Acao as 01:30 UTC de 08/12"}}) {
            jdbc.update("INSERT INTO invoice_audit_log (id, deleted, created_date, created_by, last_modified_date, last_modified_by, external_invoice_key, company_id, status, notes)"
                    + " VALUES (?, 0, ?, 'it', ?, 'it', ?, ?, 'OK', ?)", UUID.randomUUID().toString(), a[0], a[0], keyPlain, company, a[1]);
        }
        jdbc.update("INSERT INTO fiscal_document_sources (id, document_id, company_id, source, retrieval_mode, first_seen_at, last_seen_at)"
                + " VALUES (?, ?, ?, 'SIEG', 'PERIOD', '2026-12-07 10:35:00', '2026-12-07 10:35:00')", UUID.randomUUID().toString(), plain, company);
        post("/pendencias/atualizar?companyId=" + company, token, null);
        Files.writeString(Path.of(System.getProperty("qa.infoFile")), "login=" + it.login("admin") + "\npassword=" + ReformItSupport.PASSWORD
                + "\ncompany=" + company + "\nrectified=" + rectified + "\nplain=" + plain + "\ncnpj=" + cnpj + "\nsub=" + subId + "\n");
        Path stop = Path.of(System.getProperty("qa.stopFile"));
        for (int i = 0; i < 14400 && !Files.exists(stop); i++) {
            Thread.sleep(500);
        }
        jdbc.update("DELETE FROM pendencies WHERE company_id = ?", company);
        jdbc.update("DELETE FROM invoice_audit_log WHERE company_id = ?", company);
        jdbc.update("DELETE FROM fiscal_document_sources WHERE company_id = ?", company);
        jdbc.update("DELETE FROM product_fiscal_rules WHERE company_id = ?", company);
        jdbc.update("DELETE FROM subscriptions WHERE plan_id = ?", planId);
        jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", planId);
        jdbc.update("DELETE FROM plans WHERE id = ?", planId);
        it.removeAll();
    }

    private HttpResponse<String> post(String path, String token, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(BASE + path)).header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .POST(body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private String importNote(String token, String companyId, String cnpj, String cfop, int i) throws Exception {
        int number = ++serial;
        String dhEmi = "2026-12-05T21:" + String.format("%02d", 15 + i) + ":00-03:00";
        String issuer = ReformItSupport.randomCnpj();
        String xml = new String(NsuXmls.nfe("55", issuer, cnpj, dhEmi, number, cfop, "100.00"), StandardCharsets.UTF_8)
                .replace("<tpNF>1</tpNF>", "<tpNF>1</tpNF><idDest>2</idDest>");
        String boundary = "----qalt" + UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"companyId\"\r\n\r\n" + companyId + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"nota.xml\"\r\nContent-Type: application/xml\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(xml.getBytes(StandardCharsets.UTF_8));
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(BASE + "/integrations/xmls/importar"))
                .header("Authorization", "Bearer " + token).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return jdbc.queryForObject("SELECT id FROM fiscal_documents WHERE company_id = ? AND number = ? AND deleted = 0", String.class, companyId, String.valueOf(number));
    }
}
