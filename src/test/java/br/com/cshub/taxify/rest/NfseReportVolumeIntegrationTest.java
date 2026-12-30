package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.QueryStatistics;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** CA-NR-09 / CT-NR-11: 5,000 fictitious notes of one company - one count and one projection read, within 10 s. */
@TaxifySpringBootTest
class NfseReportVolumeIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 30, 9, 0);

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private ReformItSupport it;
    private String company;
    private String admin;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "itnv");
        it.assumeLocalDatabase();
        String firm = it.firm("Escritorio Volume", "ACTIVE");
        company = it.company(firm, "Empresa Volume Ltda", ReformItSupport.randomCnpj(), null);
        it.user(firm, "admin", "ADMIN", null);
        admin = it.token("admin");
        List<Object[]> batch = new ArrayList<>();
        for (int i = 0; i < 5_000; i++) {
            String id = UUID.randomUUID().toString();
            batch.add(new Object[]{id, Timestamp.valueOf(NOW), company, "ITVOL-" + id, String.valueOf(i + 1),
                    i % 2 == 0 ? "ISSUER" : "TAKER", i % 2 == 0 ? "OUTBOUND" : "INBOUND",
                    Timestamp.valueOf(LocalDateTime.of(2026, 12, 1, 8, 0).plusMinutes(i * 8L))});
        }
        jdbc.batchUpdate("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                + " access_key, number, xml_file_path, status, metadata_version, issuer_document, issuer_document_type, issuer_name,"
                + " recipient_document, recipient_document_type, recipient_name, total_amount, iss_amount, iss_withheld,"
                + " nfse_pis_cofins_withheld, nfse_layout, nfse_incidence_city_code, company_role, direction, issue_date)"
                + " VALUES (?, 0, ?, 'it', 'NFSE', 'SIEG', ?, ?, ?, 'xml/x.xml', 'AUTHORIZED', 6, '11222333000181', 'CNPJ',"
                + " 'Prestador Ficticio', '44555666000199', 'CNPJ', 'Tomador Ficticio', 100.00, 5.00, 0, 0, 'NATIONAL', '2611606', ?, ?, ?)",
                batch);
    }

    @AfterEach
    void tearDown() {
        if (it != null) {
            it.removeAll();
        }
    }

    @Test
    void fiveThousandNotesAreOneCountAndOneProjectionReadInUnderTenSeconds() throws Exception {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
        long started = System.nanoTime();

        MvcResult result = it.call(get(BASE + "/notas-servico/relatorio.pdf").param("companyId", company)
                .param("dataEmissaoInicio", "2026-12-01").param("dataEmissaoFim", "2026-12-31"), admin);

        long millis = (System.nanoTime() - started) / 1_000_000;
        assertThat(ReformItSupport.status(result)).isEqualTo(200);
        assertThat(result.getResponse().getContentAsByteArray().length).isGreaterThan(10_000);
        assertThat(millis).as("generation time in ms").isLessThan(10_000);
        List<QueryStatistics> reads = new ArrayList<>();
        for (String hql : statistics.getQueries()) {
            if (hql.contains("Nfse") && hql.contains("issueDate")) {
                reads.add(statistics.getQueryStatistics(hql));
            }
        }
        assertThat(reads).as("one count + one projection read of the notes").hasSize(2);
        assertThat(reads).allSatisfy(read -> assertThat(read.getExecutionCount()).isEqualTo(1));
        assertThat(reads.stream().mapToLong(QueryStatistics::getExecutionRowCount).sum()).isEqualTo(5_001L); // 1 count row + 5,000 notes
    }
}
