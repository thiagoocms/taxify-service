package br.com.cshub.taxify.service;

import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlProvider;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncProperties;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncRequest;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSyncResult;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.FiscalXmlSyncControlRepository;
import br.com.cshub.taxify.repository.SubscriptionRepository;
import br.com.cshub.taxify.service.audit.AuditScheduler;
import br.com.cshub.taxify.service.capture.CaptureCountsService;
import br.com.cshub.taxify.service.capture.CapturePriorityService;
import br.com.cshub.taxify.service.capture.nsu.NsuModeService;
import br.com.cshub.taxify.service.firmaccess.BlockedPeriodRecoveryService;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import br.com.cshub.taxify.service.pendency.PendencyScheduler;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Connection;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The schedulers' round costs a fixed number of queries, whatever the number of companies and firms: the SIEG tick
 * (companies, control rows, the firms' situation, the plans - then only the batch), and the candidates of the SEFAZ, the
 * ADN and the rectification. 3, 300 and 600 companies (one firm per 3 companies, some blocked, some companies without a
 * subscription) - the same count of JDBC statements (Hibernate statistics) for each size.
 *
 * <p>Only against a local MySQL ({@code DB_HOST=localhost}). Fictitious data (CNPJs generated, names "Empresa Ficticia"),
 * removed in {@code @AfterEach}. The provider is a recorder: no SIEG call.
 */
@TaxifySpringBootTest
class SchedulerQueryCountIntegrationTest {

    private static final ZoneId RECIFE = ZoneId.of("America/Recife");
    private static final Random RANDOM = new Random(29);
    private static final int BATCH = 3;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private EntityManagerFactory entityManagerFactory;
    @Autowired
    private CompanyRepository companyRepository;
    @Autowired
    private FiscalXmlSyncControlRepository controlRepository;
    @Autowired
    private SubscriptionRepository subscriptionRepository;
    @Autowired
    private FirmAccessService firmAccessService;
    @Autowired
    private BlockedPeriodRecoveryService recoveryService;
    @Autowired
    private CapturePriorityService priorityService;
    @Autowired
    private CaptureCountsService countsService;
    @Autowired
    private NsuModeService nsuModeService;
    @Autowired
    private SefazDistScheduler sefazScheduler;
    @Autowired
    private NfseAdnScheduler adnScheduler;
    @Autowired
    private FiscalXmlRectificationScheduler rectificationScheduler;
    @Autowired
    private AuditScheduler auditScheduler;
    @Autowired
    private PendencyScheduler pendencyScheduler;

    private final Set<String> firms = new LinkedHashSet<>();
    private final Set<String> usedCnpjs = new HashSet<>();
    private Set<String> baselineControls = Set.of();
    private Statistics statistics;
    private boolean statisticsWereEnabled;

    @BeforeEach
    void setUp() {
        String connection = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(connection != null
                        && (connection.startsWith("jdbc:mysql://localhost:") || connection.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + connection);
        baselineControls = new HashSet<>(jdbc.queryForList("SELECT company_id FROM fiscal_xml_sync_control", String.class));
        statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statisticsWereEnabled = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
    }

    @AfterEach
    void tearDown() {
        statistics.setStatisticsEnabled(statisticsWereEnabled);
        cleanUp();
    }

    @Test
    void theRoundCostsTheSameNumberOfQueriesFor3And300And600Companies() {
        Map<Integer, Counts> bySize = new LinkedHashMap<>();
        int fixtureSize = 0;
        for (int size : List.of(3, 300, 600)) {
            // the companies of the earlier sizes stay: the next fixture only adds the difference
            addCompanies(size - fixtureSize);
            fixtureSize = size;
            bySize.put(size, measure());
        }
        bySize.forEach((size, counts) -> System.out.println("SCHEDULER-QUERIES companies=" + size + " " + counts));

        Counts reference = bySize.get(3);
        bySize.forEach((size, counts) -> assertThat(counts).as("%d companies", size).isEqualTo(reference));
        assertThat(reference.siegTick()).as("a SIEG tick with a batch of %d", BATCH).isLessThanOrEqualTo(30);
    }

    // ================================================================== measurement

    private record Counts(long siegTick, long sefazCandidates, long adnCandidates, long rectificationCandidates,
                    long auditCandidates, long pendencyCandidates) {
    }

    private Counts measure() {
        LocalDate today = LocalDate.now(Clock.system(RECIFE));
        markEveryControlCheckedToday(today);
        FiscalXmlSyncScheduler scheduler = siegScheduler(today);
        // warm-up: seeds the control rows of any company of the database still without one (not ours: ours have theirs)
        scheduler.syncAllCompanies();
        long sieg = statements(scheduler::syncAllCompanies);
        assertThat(statements(scheduler::syncAllCompanies)).as("the next tick costs the same").isEqualTo(sieg);
        assertThat(sefazScheduler.candidates()).isNotEmpty();
        long sefaz = statements(sefazScheduler::candidates);
        long adn = statements(adnScheduler::candidates);
        long rectification = statements(rectificationScheduler::candidates);
        long audit = statements(auditScheduler::candidates);
        long pendency = statements(pendencyScheduler::candidates);
        return new Counts(sieg, sefaz, adn, rectification, audit, pendency);
    }

    private long statements(Runnable round) {
        statistics.clear();
        round.run();
        return statistics.getPrepareStatementCount();
    }

    private FiscalXmlSyncScheduler siegScheduler(LocalDate today) {
        FiscalXmlSyncProperties properties = new FiscalXmlSyncProperties();
        properties.setEnabled(true);
        properties.setProvider("sieg");
        properties.setBatchSize(BATCH);
        properties.setReferenceDate(today);
        FiscalXmlProvider provider = (FiscalXmlSyncRequest request) -> new FiscalXmlSyncResult(0, 0, 0);
        FiscalXmlSyncScheduler scheduler = new FiscalXmlSyncScheduler(companyRepository, controlRepository, subscriptionRepository,
                Map.of("sieg", provider), properties, firmAccessService, recoveryService, Clock.system(RECIFE), null,
                priorityService, countsService);
        scheduler.setNsuModeService(nsuModeService);
        return scheduler;
    }

    /** Events and NFS-e already done today: each visit of the batch costs the same, first visit or not. */
    private void markEveryControlCheckedToday(LocalDate today) {
        jdbc.update("UPDATE fiscal_xml_sync_control SET received_events_checked_on = ?, issued_events_checked_on = ?,"
                + " service_invoices_checked_on = ?", Date.valueOf(today), Date.valueOf(today), Date.valueOf(today));
    }

    // ================================================================== fixture

    /**
     * {@code companies} more companies, 3 per firm; the second firm of each call blocked, the 8th company of each call without a
     * subscription. Each company with its own certificate and one rule; the plan has the import with every source.
     */
    private void addCompanies(int companies) {
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        List<Object[]> documentRows = new ArrayList<>();
        List<Object[]> companyRows = new ArrayList<>();
        List<Object[]> subscriptionRows = new ArrayList<>();
        List<Object[]> controlRows = new ArrayList<>();
        List<Object[]> certificateRows = new ArrayList<>();
        List<Object[]> ruleRows = new ArrayList<>();
        String firmId = null;
        String planId = null;
        for (int i = 0; i < companies; i++) {
            if (i % 3 == 0) {
                firmId = firm(now, i == 3 ? "BLOCKED" : "ACTIVE");
                planId = plan(now, firmId);
            }
            String documentId = UUID.randomUUID().toString();
            String companyId = UUID.randomUUID().toString();
            documentRows.add(new Object[]{documentId, now, uniqueCnpj()});
            companyRows.add(new Object[]{companyId, now, firmId, documentId});
            if (i != 7) {
                subscriptionRows.add(new Object[]{UUID.randomUUID().toString(), now, companyId, planId});
            }
            controlRows.add(new Object[]{UUID.randomUUID().toString(), now, companyId});
            certificateRows.add(new Object[]{UUID.randomUUID().toString(), now, companyId, Timestamp.valueOf(LocalDateTime.now().plusYears(1))});
            ruleRows.add(new Object[]{UUID.randomUUID().toString(), now, companyId});
        }
        jdbc.batchUpdate("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')", documentRows);
        jdbc.batchUpdate("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, 'Empresa Ficticia QA', 1, 'PE')", companyRows);
        jdbc.batchUpdate("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'qa', '2026-01-01', '2099-12-31', ?, ?)", subscriptionRows);
        jdbc.batchUpdate("INSERT INTO fiscal_xml_sync_control (id, deleted, created_date, created_by, company_id)"
                + " VALUES (?, 0, ?, 'qa', ?)", controlRows);
        jdbc.batchUpdate("INSERT INTO company_certificates (id, deleted, created_date, created_by, company_id, file_path,"
                + " password_encrypted, valid_until) VALUES (?, 0, ?, 'qa', ?, 'target/qa-none.pfx', 'x', ?)", certificateRows);
        jdbc.batchUpdate("INSERT INTO product_fiscal_rules (id, deleted, created_date, created_by, company_id, codigo_produto,"
                + " cfop_correto) VALUES (?, 0, ?, 'qa', ?, 'P-QA', '5102')", ruleRows);
    }

    private String firm(Timestamp now, String status) {
        String firmId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', 'Escritorio QA Consultas')",
                firmId, now);
        jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                + " VALUES (?, ?, ?, 0, 'MANUAL', 0, 'qa', ?)", UUID.randomUUID().toString(), firmId, status, now);
        firms.add(firmId);
        return firmId;
    }

    private String plan(Timestamp now, String firmId) {
        String planId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'qa', 'Plano QA', ?)",
                planId, now, firmId);
        for (String service : List.of("FISCAL_XML_IMPORT", "SIEG_INTEGRATION", "SEFAZ_INTEGRATION", "NFSE_NATIONAL_INTEGRATION")) {
            jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, ?)", planId, service);
        }
        return planId;
    }

    private void cleanUp() {
        for (String firm : firms) {
            for (String table : List.of("capture_period_counts", "fiscal_xml_sync_control", "company_certificates", "product_fiscal_rules")) {
                jdbc.update("DELETE t FROM " + table + " t JOIN companies p ON p.id = t.company_id WHERE p.accounting_firm_id = ?", firm);
            }
            for (String planId : jdbc.queryForList("SELECT id FROM plans WHERE accounting_firm_id = ?", String.class, firm)) {
                jdbc.update("DELETE FROM subscriptions WHERE plan_id = ?", planId);
                jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", planId);
                jdbc.update("DELETE FROM plans WHERE id = ?", planId);
            }
            List<String> documents = jdbc.queryForList("SELECT document_id FROM companies WHERE accounting_firm_id = ?", String.class, firm);
            jdbc.update("DELETE FROM companies WHERE accounting_firm_id = ?", firm);
            for (String document : documents) {
                jdbc.update("DELETE FROM documents WHERE id = ?", document);
            }
            jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
        }
        // control rows the warm-up seeded for companies that were not mine (kept: those that existed before the test)
        for (String company : jdbc.queryForList("SELECT company_id FROM fiscal_xml_sync_control", String.class)) {
            if (!baselineControls.contains(company)) {
                jdbc.update("DELETE FROM fiscal_xml_sync_control WHERE company_id = ?", company);
            }
        }
        firms.clear();
        usedCnpjs.clear();
    }

    private String uniqueCnpj() {
        String cnpj;
        do {
            cnpj = cnpj();
        } while (!usedCnpjs.add(cnpj));
        return cnpj;
    }

    private static String cnpj() {
        StringBuilder base = new StringBuilder("9");
        for (int i = 0; i < 7; i++) {
            base.append(RANDOM.nextInt(10));
        }
        base.append("0001");
        int d1 = cnpjDigit(base.toString(), new int[]{5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2});
        int d2 = cnpjDigit(base.toString() + d1, new int[]{6, 5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2});
        return base.toString() + d1 + d2;
    }

    private static int cnpjDigit(String digits, int[] weights) {
        int sum = 0;
        for (int i = 0; i < weights.length; i++) {
            sum += (digits.charAt(i) - '0') * weights[i];
        }
        int rest = sum % 11;
        return rest < 2 ? 0 : 11 - rest;
    }
}
