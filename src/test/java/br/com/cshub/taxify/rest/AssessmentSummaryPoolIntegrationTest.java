package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.service.assessment.TaxAssessmentCache;
import br.com.cshub.taxify.service.assessment.summary.MonthlySummaryRefresher;
import br.com.cshub.taxify.service.assessment.summary.MonthlySummaryWatch;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Twelve Apurações of the firm at once, each with months of the summary to rebuild first, on a pool of 10 connections
 * that gives up after 2 s: a request holds one connection at a time (the figures are loaded between the service's
 * reads, on the request's session), so none times out.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {"spring.datasource.hikari.maximum-pool-size=10",
        "spring.datasource.hikari.connection-timeout=2000"})
class AssessmentSummaryPoolIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 28, 9, 0);
    private static final int REQUESTS = 12;

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private TaxAssessmentCache cache;
    @Autowired
    private MonthlySummaryRefresher refresher;
    @Autowired
    private MonthlySummaryWatch watch;

    private ReformItSupport it;
    private String token;
    private final List<String> companies = new ArrayList<>();

    @BeforeEach
    void scenario() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "it.apool");
        it.assumeLocalDatabase();
        String firm = it.firm("Escritorio Pool", "ACTIVE");
        String admin = "it.apool" + UUID.randomUUID().toString().substring(0, 8);
        it.user(firm, admin, "ADMIN", null);
        token = it.token(admin);
        int root = 50_000_000 + (int) (Math.random() * 9_000_000);
        for (int c = 0; c < 30; c++) {
            String company = it.company(firm, String.format("Pool %02d Ficticia Ltda", c),
                    ReformItSupport.cnpj(String.format("%08d", root + c), "0001"), "SIMPLES_NACIONAL");
            companies.add(company);
            jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                            + " access_key, model, direction, status, issue_date, company_role, metadata_version, total_amount)"
                            + " VALUES (?, 0, ?, 'it', 'NFE', 'SIEG', ?, ?, '55', 'OUTBOUND', 'AUTHORIZED', ?, 'ISSUER', 6, 100.00)",
                    UUID.randomUUID().toString(), Timestamp.valueOf(NOW), company, "26" + UUID.randomUUID().toString().replace("-", ""),
                    Timestamp.valueOf(LocalDateTime.of(2026, 10, 5, 10, 0)));
        }
        watch.verifyNow();
        for (String company : companies) {
            refresher.refresh(UUID.fromString(company), true);
        }
    }

    @AfterEach
    void cleanup() {
        if (it != null) {
            it.removeAll();
        }
    }

    @Test
    void twelveAtOnceOnTenConnectionsWithMonthsToRebuild() throws Exception {
        for (String company : companies) {
            jdbc.update("INSERT INTO assessment_summary_changes (company_id, period, created_at) VALUES (?, '2026-10-01', ?)",
                    company, Timestamp.valueOf(NOW));
        }
        cache.evictAll();
        ExecutorService pool = Executors.newFixedThreadPool(REQUESTS);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < REQUESTS; i++) {
                Callable<Integer> call = () -> {
                    start.await();
                    return ReformItSupport.status(it.call(get(ReformItSupport.BASE + "/fiscal/apuracao?month=2026-10"), token));
                };
                results.add(pool.submit(call));
            }
            start.countDown();
            for (Future<Integer> result : results) {
                assertThat(result.get()).isEqualTo(200);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM assessment_summary_changes WHERE company_id IN ("
                + String.join(",", companies.stream().map(id -> "'" + id + "'").toList()) + ")", Integer.class)).isZero();
    }
}
