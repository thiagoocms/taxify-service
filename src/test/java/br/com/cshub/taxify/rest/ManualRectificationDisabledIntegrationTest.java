package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** CT-24: the feature born off (the default): the state reads with "DESLIGADA", every write answers 404 and nothing is stored. */
@TaxifySpringBootTest
class ManualRectificationDisabledIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.now().withNano(0);

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private ReformItSupport it;
    private String note;
    private String admin;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "itmd");
        it.assumeLocalDatabase();
        String firm = it.firm("Escritório Exemplo", "ACTIVE");
        String company = it.company(firm, "Comércio Exemplo Ltda", "11444777000161", null);
        it.user(firm, "admin", "ADMIN", null);
        admin = it.token("admin");
        note = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                + " access_key, xml_file_path, direction, company_role, status, issue_date, metadata_version, number, issuer_name,"
                + " issuer_document, issuer_document_type, issuer_uf, recipient_name, recipient_document, recipient_document_type,"
                + " total_amount, icms_amount, icms_st_amount, ipi_amount, pis_amount, cofins_amount)"
                + " VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?, '35240112345678000199550010000000033000000030', 'xml/ficticio.xml',"
                + " 'INBOUND', 'RECIPIENT', 'AUTHORIZED', ?, 0, '1', 'Fornecedor Exemplo Ltda', '12345678000199', 'CNPJ', 'MG',"
                + " 'Comércio Exemplo Ltda', '12345678000195', 'CNPJ', 100, 0, 0, 0, 0, 0)",
                note, Timestamp.valueOf(NOW), company, Timestamp.valueOf(NOW.minusDays(2)));
    }

    @AfterEach
    void tearDown() {
        if (it != null) {
            it.removeAll();
        }
    }

    @Test
    void theStateReadsAndEveryWriteIsNotFoundWhileTheFeatureIsOff() throws Exception {
        String route = BASE + "/integrations/xmls/" + note + "/retificacao-manual";

        JsonNode state = it.ok(get(route), admin);
        assertThat(state.get("podeEditar").asBoolean()).isFalse();
        assertThat(state.get("motivoNaoEditavel").asText()).isEqualTo("DESLIGADA");

        MvcResult write = it.call(put(route).contentType(MediaType.APPLICATION_JSON)
                .content("{\"versao\":0,\"motivo\":\"Motivo qualquer da correção (fictício)\",\"alteracoes\":[]}"), admin);
        assertThat(ReformItSupport.status(write)).isEqualTo(404);
        assertThat(it.code(write)).isEqualTo("error.fiscalXml.manualRectification.disabled");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_manual_rects WHERE document_id = ?", Integer.class, note)).isZero();
    }
}
