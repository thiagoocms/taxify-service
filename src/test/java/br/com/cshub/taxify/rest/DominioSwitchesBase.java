package br.com.cshub.taxify.rest;


import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.UUID;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Base of the switch tests of the Domínio export (spec 2026-12-07): the key off (CA-DOM-01), the layout not configured
 * (CA-DOM-19), the volume (CA-DOM-13, CT-DOM-15) and the slots (CA-DOM-14, CT-DOM-16). The base class runs with the
 * key OFF - the default - and the nested contexts below change one switch each. Fictitious data, removed at the end.
 */

abstract class DominioSwitchesBase {

    static final String EXPORTS = BASE + "/dominio-exports";
    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 7, 9, 0);

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PasswordEncoder passwordEncoder;

    ReformItSupport it;
    String company;
    String admin;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "itds");
        it.assumeLocalDatabase();
        String firm = it.firm("Escritório Exemplo", "ACTIVE");
        company = it.company(firm, "Comércio Exemplo Ltda", "11222333000181", null);
        it.user(firm, "admin", "ADMIN", null);
        admin = it.token("admin");
    }

    @AfterEach
    void tearDown() {
        if (it != null) {
            it.removeAll();
        }
    }

    String body() {
        return "{\"companyId\":\"" + company + "\",\"dataEmissaoInicio\":\"2026-11-01\",\"dataEmissaoFim\":\"2026-11-30\"}";
    }

    void note(String number) {
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                        + " xml_file_path, direction, company_role, status, issue_date, metadata_version, number, issuer_name, issuer_document,"
                        + " issuer_document_type, total_amount, header_destination_type)"
                        + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, 'xml/x.xml', 'INBOUND', 'RECIPIENT', 'AUTHORIZED', ?, 0, ?,"
                        + " 'Fornecedor', '11444777000161', 'CNPJ', 10, '1')",
                UUID.randomUUID().toString(), Timestamp.valueOf(NOW), company, Timestamp.valueOf(LocalDateTime.of(2026, 11, 10, 10, 0)), number);
    }

}
