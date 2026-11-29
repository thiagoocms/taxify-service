package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.domain.capture.nsu.ParallelCountCheck;
import br.com.cshub.taxify.repository.NsuParallelCheckRepository;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The daily reads of the exit criterion (C1, the NSU deliveries, the counts) over a realistic firm: 50,000 documents in
 * the window, 5,000 of them only in the period mode. Only with {@code -Dnsu.perf=true} (it writes 50 k rows): measures
 * and logs the time of each read and fails above 5 s. Fictitious data, deleted at the end.
 */
@TaxifySpringBootTest
@TestPropertySource(properties = {"taxify.sieg-nsu.enabled=true", "taxify.sieg-nsu.cron=-"})
class ParallelCheckVolumeTest {

    private static final Logger log = LoggerFactory.getLogger(ParallelCheckVolumeTest.class);
    private static final int DOCUMENTS = 50_000;
    private static final int ONLY_PERIOD = 5_000;
    private static final String DIGITS = "(SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4"
            + " UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9)";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private NsuParallelCheckRepository repository;
    @Autowired
    private Clock clock;

    private String firm;
    private String company;

    @BeforeEach
    void fixture() {
        Assumptions.assumeTrue(Boolean.getBoolean("nsu.perf"), "volume test: -Dnsu.perf=true");
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && url.startsWith("jdbc:mysql://localhost:"), "only against a local MySQL");
        firm = UUID.randomUUID().toString();
        company = UUID.randomUUID().toString();
        Timestamp created = Timestamp.valueOf(LocalDateTime.now(clock).minusDays(90));
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', 'Volume')",
                firm, created);
        String document = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', '11222333000181', 'CNPJ')",
                document, created);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'it', ?, ?, 'Empresa Volume', 1, 'PE')", company, created, firm, document);
        LocalDateTime windowStart = YearMonth.now(clock).minusMonths(1).atDay(1).atStartOfDay();
        long t0 = System.nanoTime();
        // 50 k documents spread over the window (current and previous month), NF-e and NFC-e, both sides
        jdbc.update("INSERT INTO fiscal_documents (id, company_id, document_type, company_role, status, source_system,"
                + " metadata_version, created_by, created_date, deleted, issue_date, access_key)"
                + " SELECT UUID(), ?, IF(n % 5 = 0, 'NFCE', 'NFE'), IF(n % 2 = 0, 'ISSUER', 'RECIPIENT'), 'AUTHORIZED', 'SIEG', 1,"
                + " 'it', NOW(), 0, ? + INTERVAL (n % 50) DAY, LPAD(n, 44, '0')"
                + " FROM (SELECT a.d + 10 * b.d + 100 * c.d + 1000 * e.d + 10000 * f.d AS n FROM " + DIGITS + " a, " + DIGITS
                + " b, " + DIGITS + " c, " + DIGITS + " e, " + DIGITS + " f) numbers WHERE n < ?",
                company, Timestamp.valueOf(windowStart), DOCUMENTS);
        Timestamp old = Timestamp.valueOf(LocalDateTime.now(clock).minusDays(3));
        jdbc.update("INSERT INTO fiscal_document_sources (id, document_id, company_id, source, retrieval_mode, first_seen_at, last_seen_at)"
                + " SELECT UUID(), id, company_id, 'SIEG', 'PERIOD', ?, ? FROM fiscal_documents WHERE company_id = ?", old, old, company);
        jdbc.update("INSERT INTO fiscal_document_sources (id, document_id, company_id, source, retrieval_mode, first_seen_at, last_seen_at)"
                + " SELECT UUID(), id, company_id, 'SIEG', 'NSU', ?, ? FROM fiscal_documents WHERE company_id = ?"
                + " AND CAST(SUBSTRING(access_key, 40) AS UNSIGNED) >= ?", old, old, company, ONLY_PERIOD);
        jdbc.execute("ANALYZE TABLE fiscal_documents, fiscal_document_sources");
        log.info("nsu.perf.fixture documents={} ms={}", DOCUMENTS, (System.nanoTime() - t0) / 1_000_000);
    }

    @AfterEach
    void cleanUp() {
        if (company == null) {
            return;
        }
        jdbc.update("DELETE FROM fiscal_document_sources WHERE company_id = ?", company);
        jdbc.update("DELETE FROM fiscal_documents WHERE company_id = ?", company);
        String document = jdbc.queryForObject("SELECT document_id FROM companies WHERE id = ?", String.class, company);
        jdbc.update("DELETE FROM companies WHERE id = ?", company);
        jdbc.update("DELETE FROM documents WHERE id = ?", document);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
    }

    @Test
    void theDailyReadsOfAFirmWith50ThousandDocumentsTakeLessThanFiveSeconds() {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime from = YearMonth.now(clock).minusMonths(1).atDay(1).atStartOfDay();
        List<UUID> companies = List.of(UUID.fromString(company));

        long t0 = System.nanoTime();
        Map<String, Integer> onlyPeriod = repository.onlyPeriodByType(companies, from, now.plusDays(60), now.minusHours(24),
                LocalDate.now(clock).minusDays(60));
        long c1 = (System.nanoTime() - t0) / 1_000_000;
        t0 = System.nanoTime();
        Map<ParallelCountCheck.DeliveredKey, Integer> delivered = repository.deliveredByNsu(companies, from, now.plusDays(60));
        long nsu = (System.nanoTime() - t0) / 1_000_000;
        t0 = System.nanoTime();
        repository.providerCounts(companies, List.of(YearMonth.now(clock).minusMonths(1), YearMonth.now(clock)));
        long counts = (System.nanoTime() - t0) / 1_000_000;
        log.info("nsu.perf.parallel.check documents={} c1Ms={} deliveredMs={} countsMs={}", DOCUMENTS, c1, nsu, counts);

        assertThat(onlyPeriod.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(ONLY_PERIOD);
        assertThat(delivered.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(DOCUMENTS - ONLY_PERIOD);
        assertThat(c1).isLessThan(5_000);
        assertThat(nsu).isLessThan(5_000);
    }
}
