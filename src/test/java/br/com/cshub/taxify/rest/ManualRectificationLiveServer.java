package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.ObjectMapper;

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
import java.util.Base64;
import java.util.UUID;

/**
 * Auxiliar de QA (nao e teste de regressao): semeia dados ficticios da retificacao unitaria num MySQL LOCAL e deixa o servidor
 * HTTP real no ar na porta 5000 (agendadores desligados pelo perfil de teste) para o front no navegador. A feature fica ligada
 * com -Dqa.flag=true (padrao) ou desligada com -Dqa.flag=false. Para quando o arquivo -Dqa.stopFile aparecer; os logins vao
 * para -Dqa.infoFile. So roda com -Dqa.live=true.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.DEFINED_PORT)
@TestPropertySource(properties = {"server.port=5000", "taxify.manual-rectification.enabled=${qa.flag:true}",
        "fiscal-xml.rectification.enabled=true", "fiscal-xml.rectification.cron=-"})
class ManualRectificationLiveServer {

    private static final String SUPPLIER = "11222333000181";
    private static final String BASE = "http://localhost:5000/taxify-service/api/v1";
    private static final String XML = """
            <?xml version="1.0" encoding="UTF-8"?>
            <nfeProc xmlns="http://www.portalfiscal.inf.br/nfe" versao="4.00"><NFe><infNFe Id="NFe%s" versao="4.00">
              <ide><cUF>26</cUF><nNF>%s</nNF><serie>1</serie><dhEmi>2026-12-28T10:00:00-03:00</dhEmi><idDest>2</idDest></ide>
              <emit><CNPJ>%s</CNPJ><xNome>FORNECEDOR FICTICIO</xNome></emit>
              <det nItem="1"><prod><cProd>TEC-001</cProd><xProd>TECIDO FICTICIO</xProd><NCM>52081200</NCM><CEST>1234567</CEST><CFOP>6101</CFOP><vProd>1000.00</vProd></prod>
                <imposto><ICMS><ICMS00><orig>0</orig><CST>00</CST><vBC>1000.00</vBC><pICMS>12.00</pICMS><vICMS>120.00</vICMS></ICMS00></ICMS>
                <PIS><PISAliq><CST>01</CST><vBC>1000.00</vBC><pPIS>1.65</pPIS><vPIS>16.50</vPIS></PISAliq></PIS></imposto></det>
              <det nItem="2"><prod><cProd>TEC-002</cProd><xProd>BOTAO FICTICIO</xProd><NCM>52082100</NCM><CFOP>6102</CFOP><vProd>500.00</vProd></prod>
                <imposto><ICMS><ICMS40><orig>0</orig><CST>41</CST></ICMS40></ICMS><PIS><PISNT><CST>04</CST></PISNT></PIS></imposto></det>
            </infNFe></NFe></nfeProc>
            """;

    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    void serve() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Boolean.getBoolean("qa.live"));
        boolean on = !"false".equals(System.getProperty("qa.flag"));
        LocalDateTime now = LocalDateTime.now().withNano(0);
        ReformItSupport it = new ReformItSupport(null, json, jdbc, passwordEncoder, now, "qalv");
        it.assumeLocalDatabase();
        String firm = it.firm("Escritório Exemplo", "ACTIVE");
        String company = it.company(firm, "Comércio Exemplo Ltda", "11444777000161", null);
        String plan = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano QA', ?)",
                plan, Timestamp.valueOf(now), firm);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'FISCAL_XML_IMPORT')", plan);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'it', ?, ?, ?, ?)", UUID.randomUUID().toString(), Timestamp.valueOf(now),
                LocalDate.now().minusDays(30), LocalDate.now().plusDays(30), company, plan);
        it.user(firm, "admin", "ADMIN", null);
        it.portfolio(it.user(firm, "fiscal", "EMPLOYEE", "FISCAL"), company);
        it.portfolio(it.user(firm, "gestor", "EMPLOYEE", "MANAGEMENT"), company);
        java.util.List<Path> files = new java.util.ArrayList<>();
        try {
            String plain = note(company, "26261291111111000199550010000012341000000013", "1234", now, files);
            String corrected = note(company, "26261291111111000199550010000012351000000012", "1235", now, files);
            String conflict = note(company, "26261291111111000199550010000012361000000011", "1236", now, files);
            String rule = UUID.randomUUID().toString();
            jdbc.update("INSERT INTO product_fiscal_rules (id, company_id, codigo_produto, cfop_correto, documento_fornecedor, deleted, created_by,"
                    + " created_date) VALUES (?, ?, 'TEC-001', '1102', ?, 0, 'it', ?)", rule, company, SUPPLIER, Timestamp.valueOf(now.minusDays(5)));
            if (on) {
                String token = login(it.login("admin"));
                send("PUT", "/integrations/xmls/" + corrected + "/retificacao-manual", token, """
                        {"versao":0,"motivo":"Fornecedor emitiu o CFOP de venda; a operação é compra (fictício)","alteracoes":[
                        {"numeroItem":1,"campo":"CFOP","valor":"2101"},{"numeroItem":1,"campo":"NCM","valor":"52081100"},
                        {"numeroItem":2,"campo":"CST_PIS","valor":"06"}]}""");
                send("PUT", "/integrations/xmls/" + conflict + "/retificacao-manual", token, """
                        {"versao":0,"motivo":"Compra para industrialização, conforme pedido fictício","alteracoes":[
                        {"numeroItem":1,"campo":"CFOP","valor":"2101"}]}""");
                jdbc.update("UPDATE product_fiscal_rules SET cfop_correto = '1556', last_modified_date = ?, last_modified_by = 'it' WHERE id = ?",
                        Timestamp.valueOf(now.plusMinutes(5)), rule);
            }
            Files.writeString(Path.of(System.getProperty("qa.infoFile")), "admin=" + it.login("admin") + "\nfiscal=" + it.login("fiscal")
                    + "\ngestor=" + it.login("gestor") + "\npass=" + ReformItSupport.PASSWORD + "\ncompany=" + company + "\nplain=" + plain
                    + "\ncorrected=" + corrected + "\nconflict=" + conflict + "\n");
            Path stop = Path.of(System.getProperty("qa.stopFile"));
            for (int i = 0; i < 3600 && !Files.exists(stop); i++) {
                Thread.sleep(1000);
            }
        } finally {
            for (String t : new String[]{"fiscal_document_manual_rect_fields", "fiscal_document_manual_rect_events", "fiscal_document_manual_rects"}) {
                jdbc.update("DELETE FROM " + t + " WHERE company_id = ?", company);
            }
            jdbc.update("DELETE FROM invoice_audit_log WHERE company_id = ?", company);
            jdbc.update("DELETE FROM product_fiscal_rules WHERE company_id = ?", company);
            jdbc.update("DELETE FROM subscriptions WHERE company_id = ?", company);
            jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", plan);
            jdbc.update("DELETE FROM plans WHERE id = ?", plan);
            it.removeAll();
            for (Path p : files) {
                Files.deleteIfExists(p);
            }
        }
    }

    private String note(String company, String key, String number, LocalDateTime now, java.util.List<Path> files) throws Exception {
        Path f = Path.of("target", "qa-fiscal-xml", "qalv-" + UUID.randomUUID() + ".xml").toAbsolutePath();
        Files.createDirectories(f.getParent());
        Files.writeString(f, XML.formatted(key, number, SUPPLIER), StandardCharsets.UTF_8);
        files.add(f);
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " access_key, xml_file_path, direction, company_role, status, issue_date, metadata_version, number, issuer_name,"
                        + " issuer_document, issuer_document_type, issuer_uf, recipient_name, recipient_document, recipient_document_type,"
                        + " header_destination_type, total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                        + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, ?, ?, 'INBOUND', 'RECIPIENT', 'AUTHORIZED', ?, 0, ?,"
                        + " 'Fornecedor Exemplo Ltda', '" + SUPPLIER + "', 'CNPJ', 'MG', 'Comércio Exemplo Ltda', '11444777000161', 'CNPJ',"
                        + " '2', 1500, 120, 0, 0, 0, 0)",
                id, Timestamp.valueOf(now), company, key, f.toString(), Timestamp.valueOf(LocalDateTime.of(2026, 12, 28, 10, 0)), number);
        item(id, 1, "TEC-001", "52081200", "6101", 1000);
        item(id, 2, "TEC-002", "52082100", "6102", 500);
        return id;
    }

    private void item(String document, int number, String code, String ncm, String cfop, int total) {
        jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, ncm, cfop, effective_cfop, total_amount,"
                        + " icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, 0, 0, 0, 0)",
                UUID.randomUUID().toString(), document, number, code, ncm, cfop, cfop, total);
    }

    private String login(String login) throws Exception {
        String auth = Base64.getEncoder().encodeToString((login + ":" + ReformItSupport.PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpResponse<String> r = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(BASE + "/auth"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{\"auth\":\"" + auth + "\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        return json.readTree(r.body()).get("token").asText();
    }

    private void send(String method, String path, String token, String body) throws Exception {
        HttpResponse<String> r = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(BASE + path))
                .header("Content-Type", "application/json").header("Authorization", "Bearer " + token)
                .method(method, HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            throw new IllegalStateException(method + " " + path + " -> " + r.statusCode() + " " + r.body());
        }
    }
}
