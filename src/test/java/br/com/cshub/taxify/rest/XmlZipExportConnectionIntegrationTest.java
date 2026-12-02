package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.UUID;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * EXZ-RN-11: while the ZIP streams (the storage reads), the export holds no connection of the pool - the open-in-view
 * session of the request is not opened on the export routes. Checked on the Hikari pool itself, from inside the reads.
 */
@TaxifySpringBootTest
class XmlZipExportConnectionIntegrationTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private DataSource dataSource;
    @MockitoSpyBean
    private FiscalXmlFileStorage storage;

    private ReformItSupport it;

    @BeforeEach
    void setUp() {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, LocalDateTime.of(2026, 12, 2, 9, 0), "itxc");
        it.assumeLocalDatabase();
    }

    @AfterEach
    void tearDown() {
        if (it != null) {
            it.removeAll();
        }
    }

    @Test
    void thePoolIsIdleWhileTheFilesAreRead() throws Exception {
        String firm = it.firm("Escritorio Exemplo", "ACTIVE");
        String company = it.company(firm, "Comercial Exemplo Ltda", ReformItSupport.randomCnpj(), null);
        it.user(firm, "admin", "ADMIN", null);
        for (int i = 1; i <= 3; i++) {
            String key = String.format("2626109876543200019855001%09d1000000000", i);
            String path = storage.store(UUID.fromString(company), key, ("<n" + i + "/>").getBytes(StandardCharsets.UTF_8));
            jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, model, source_system, company_id,"
                            + " access_key, xml_file_path, direction, company_role, status, issue_date, metadata_version, number, series,"
                            + " issuer_name, issuer_document, issuer_document_type, total_amount) VALUES (?, 0, ?, 'it', 'NFE', '55', 'SIEG', ?,"
                            + " ?, ?, 'INBOUND', 'RECIPIENT', 'AUTHORIZED', ?, 0, ?, '1', 'Fornecedor Ficticio', '12345678000195', 'CNPJ', 10)",
                    UUID.randomUUID().toString(), Timestamp.valueOf(LocalDateTime.of(2026, 12, 2, 9, 0)), company, key, path,
                    Timestamp.valueOf(LocalDateTime.of(2026, 11, 10, 10, 0)), String.valueOf(i));
        }
        HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);
        List<Integer> activeDuringReads = new CopyOnWriteArrayList<>();
        doAnswer(call -> {
            activeDuringReads.add(pool.getHikariPoolMXBean().getActiveConnections());
            return call.callRealMethod();
        }).when(storage).read(anyString());
        String token = it.token("admin");

        MvcResult result = it.call(post(BASE + "/integrations/xmls/zip").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("companyId", company, "dataEmissaoInicio", "2026-11-01",
                        "dataEmissaoFim", "2026-11-30"))), token);

        assertThat(ReformItSupport.status(result)).isEqualTo(200);
        assertThat(activeDuringReads).hasSize(3).containsOnly(0);
    }
}
