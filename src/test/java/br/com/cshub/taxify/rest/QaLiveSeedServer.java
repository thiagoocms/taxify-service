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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA helper (not a regression test): seeds fictitious data in a LOCAL MySQL, keeps the real HTTP server up on port 5077
 * (schedulers off, rectification listener on) so the front can be exercised in a browser, and stops when the file named
 * by -Dqa.stopFile appears. Runs only when -Dqa.live=true. Writes the login into -Dqa.infoFile.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.DEFINED_PORT)
@TestPropertySource(properties = {"server.port=5077", "fiscal-xml.rectification.enabled=true", "fiscal-xml.rectification.cron=-"})
class QaLiveSeedServer {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    private final HttpClient http = HttpClient.newHttpClient();
    private int serial = 1000;

    @Test
    void serve() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Boolean.getBoolean("qa.live"));
        ReformItSupport it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, LocalDateTime.now(), "qalv");
        it.assumeLocalDatabase();
        String firm = it.firm("Escritorio Live Exemplo", "ACTIVE");
        String planId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano QA', ?)",
                planId, Timestamp.valueOf(LocalDateTime.now()), firm);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'FISCAL_XML_IMPORT')", planId);
        it.user(firm, "admin", "ADMIN", null);
        String token = it.token("admin");
        String[][] companies = {{"Alfa Lista Exemplo Ltda", "A"}, {"Beta Pagina Exemplo Ltda", "B"}, {"Gama Retif Exemplo Ltda", "D"}};
        StringBuilder info = new StringBuilder("login=" + it.login("admin") + "\npassword=" + ReformItSupport.PASSWORD + "\n");
        for (String[] c : companies) {
            String cnpj = ReformItSupport.randomCnpj();
            String id = it.company(firm, c[0], cnpj, null);
            jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                    + " VALUES (?, 0, ?, 'it', ?, ?, ?, ?)", UUID.randomUUID().toString(), Timestamp.valueOf(LocalDateTime.now()),
                    LocalDate.now().minusDays(30), LocalDate.now().plusDays(30), id, planId);
            int count = switch (c[1]) { case "A" -> 35; case "B" -> 11; default -> 3; };
            for (int i = 0; i < count; i++) {
                importNote(token, id, cnpj, "55", "6105", i);
            }
            if (c[1].equals("A")) {
                for (int i = 0; i < 3; i++) {
                    importNote(token, id, cnpj, "65", "5102", i);
                }
            }
            info.append(c[1]).append(" ").append(c[0]).append(" ").append(cnpj).append(" ").append(id).append("\n");
        }
        Files.writeString(Path.of(System.getProperty("qa.infoFile")), info.toString());
        Path stop = Path.of(System.getProperty("qa.stopFile"));
        for (int i = 0; i < 7200 && !Files.exists(stop); i++) {
            Thread.sleep(500);
        }
        jdbc.update("DELETE FROM invoice_audit_log WHERE company_id IN (SELECT id FROM companies WHERE accounting_firm_id = ?)", firm);
        jdbc.update("DELETE FROM product_fiscal_rules WHERE company_id IN (SELECT id FROM companies WHERE accounting_firm_id = ?)", firm);
        jdbc.update("DELETE FROM subscriptions WHERE plan_id = ?", planId);
        jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", planId);
        jdbc.update("DELETE FROM plans WHERE id = ?", planId);
        it.removeAll();
    }

    private void importNote(String token, String companyId, String cnpj, String model, String cfop, int i) throws Exception {
        int number = ++serial;
        String dhEmi = LocalDateTime.now().minusDays(2).minusMinutes(i).withNano(0) + "-03:00";
        String issuer = ReformItSupport.randomCnpj();
        String xml = new String(NsuXmls.nfe(model, issuer, cnpj, dhEmi, number, cfop, "100.00"), StandardCharsets.UTF_8)
                .replace("<tpNF>1</tpNF>", "<tpNF>1</tpNF><idDest>2</idDest>");
        String boundary = "----qalv" + UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"companyId\"\r\n\r\n" + companyId + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"nota.xml\"\r\nContent-Type: application/xml\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(xml.getBytes(StandardCharsets.UTF_8));
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create("http://localhost:5077/taxify-service/api/v1/integrations/xmls/importar"))
                .header("Authorization", "Bearer " + token).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
    }
}
