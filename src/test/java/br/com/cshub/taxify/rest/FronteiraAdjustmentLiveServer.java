package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Auxiliar de QA (nao e teste de regressao): semeia dados ficticios do mes da spec do "Ajustar ICMS" num MySQL LOCAL e deixa
 * o servidor HTTP real no ar na porta 5000 (agendadores desligados pelo perfil de teste) para exercitar o front no navegador.
 * Para quando o arquivo -Dqa.stopFile aparecer. So roda com -Dqa.live=true; o login vai para -Dqa.infoFile.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.DEFINED_PORT)
@TestPropertySource(properties = {"server.port=5000"})
class FronteiraAdjustmentLiveServer {

    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    void serve() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Boolean.getBoolean("qa.live"));
        LocalDateTime now = LocalDateTime.of(2026, 12, 30, 9, 0);
        ReformItSupport it = new ReformItSupport(null, json, jdbc, passwordEncoder, now, "qaajl");
        it.assumeLocalDatabase();
        String firm = it.firm("Escritório Exemplo", "ACTIVE");
        String company = it.company(firm, "Comércio Exemplo Ltda", "11444777000161", null);
        it.user(firm, "admin", "ADMIN", null);
        String supplier = "11222333000181";
        try {
            Timestamp at = Timestamp.valueOf(now);
            String extract = UUID.randomUUID().toString();
            jdbc.update("INSERT INTO efisco_extracts (id, company_id, periodo, numero_extrato, icms_a_recolher, imported_at, imported_by, deleted,"
                    + " created_by, created_date) VALUES (?, ?, '2026-12', '0001', 970.00, ?, 'qa', 0, 'qa', ?)", extract, company, at, at);
            java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();
            String auth = java.util.Base64.getEncoder().encodeToString((it.login("admin") + ":" + ReformItSupport.PASSWORD).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            java.net.http.HttpResponse<String> login = client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:5000/taxify-service/api/v1/auth"))
                    .header("Content-Type", "application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"auth\":\"" + auth + "\"}")).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            String token = json.readTree(login.body()).get("token").asText();
            Map<String, Object> rule = new LinkedHashMap<>();
            rule.put("companyId", company);
            rule.put("kind", "FORMULA");
            rule.put("descricao", "Fórmula do exemplo");
            rule.put("cnpjFornecedor", supplier);
            rule.put("formula", "valor_produto * 0.1");
            rule.put("fundamento", "Exemplo fictício");
            java.net.http.HttpResponse<String> created = client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:5000/taxify-service/api/v1/fronteira/regras"))
                    .header("Content-Type", "application/json").header("Authorization", "Bearer " + token)
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(json.writeValueAsString(rule))).build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            if (created.statusCode() != 200) {
                throw new IllegalStateException("regra " + created.statusCode() + " " + created.body());
            }
            note(company, extract, 1, "901", "550.00", supplier, now, 5500);
            note(company, extract, 2, "902", "300.00", supplier, now, 2000, 1000);
            note(company, extract, 3, "903", "120.00", supplier, now, 1000);
            note(company, extract, 4, "904", "80.00", supplier, now, 800);
            Files.writeString(Path.of(System.getProperty("qa.infoFile")), "admin=" + it.login("admin") + "\npass=" + ReformItSupport.PASSWORD
                    + "\ncompany=" + company + "\n");
            Path stop = Path.of(System.getProperty("qa.stopFile"));
            for (int i = 0; i < 3600 && !Files.exists(stop); i++) {
                Thread.sleep(1000);
            }
        } finally {
            jdbc.update("DELETE FROM fronteira_icms_adjustment_events WHERE company_id = ?", company);
            jdbc.update("DELETE FROM fronteira_icms_adjustments WHERE company_id = ?", company);
            jdbc.update("DELETE FROM fronteira_rules WHERE company_id = ?", company);
            it.removeAll();
        }
    }

    private void note(String company, String extract, int line, String number, String charged, String supplier, LocalDateTime now, int... products) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " xml_file_path, direction, company_role, status, issue_date, metadata_version, number, issuer_name,"
                        + " issuer_document, issuer_document_type, issuer_uf, recipient_name, recipient_document, recipient_document_type,"
                        + " total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                        + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, 'xml/ficticio.xml', 'INBOUND', 'RECIPIENT', 'AUTHORIZED', ?, 0, ?,"
                        + " 'Fornecedor Exemplo Ltda', ?, 'CNPJ', 'MG', 'Comércio Exemplo Ltda', '12345678000195', 'CNPJ',"
                        + " 1000, 70, 0, 0, 0, 0)",
                id, Timestamp.valueOf(now), company, Timestamp.valueOf(LocalDateTime.of(2026, 12, 3, 10, 0).plusDays(line)), number, supplier);
        int n = 0;
        for (int product : products) {
            jdbc.update("INSERT INTO fiscal_document_items (id, document_id, item_number, product_code, ncm, cfop, effective_cfop, total_amount,"
                            + " icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount) VALUES (?, ?, ?, ?, '61091000', '6102', '6102', ?, 0, 0, 0, 0, 0)",
                    UUID.randomUUID().toString(), id, ++n, "P-" + n, new BigDecimal(product));
        }
        jdbc.update("INSERT INTO efisco_extract_notes (id, extract_id, linha, registro, data_passagem, numero_nota, uf, valor_nota, icms_devido,"
                        + " cnpj_emitente, deleted, created_by, created_date) VALUES (?, ?, ?, ?, '12/12/2026', ?, 'MG', ?, ?, ?, 0, 'qa', ?)",
                UUID.randomUUID().toString(), extract, line, "R" + line, number, new BigDecimal("1000.00"), new BigDecimal(charged), supplier,
                Timestamp.valueOf(now));
    }
}
