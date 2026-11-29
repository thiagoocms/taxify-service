package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.billing.FirmIntegration;
import br.com.cshub.taxify.enumerated.CaptureStreamCode;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.service.FirmIntegrationService;
import br.com.cshub.taxify.service.capture.ProviderRateLimiter;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.NsuXmls;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import br.com.cshub.taxify.support.IntegrationTest;

import static br.com.cshub.taxify.support.NsuXmls.E1;
import static br.com.cshub.taxify.support.NsuXmls.E2;
import static br.com.cshub.taxify.support.NsuXmls.OTHER;
import static br.com.cshub.taxify.support.NsuXmls.OUTSIDER;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA of NSU-RN-36 and the logs section of the spec: a third party's XML is dropped without a file, a row or a log line
 * with its content, and no stage of the cycle (unreadable XML, poisoned XML, 429, provider down, CF-e, old event) logs a
 * CNPJ, an access key, a name, a value, the API key or a piece of the XML. The {@code @AfterEach} reads every logback
 * event of the run and fails when one carries sensitive data. Fictitious data only; local MySQL only.
 */
@IntegrationTest
@SpringBootTest(properties = {
        "taxify.saas.purge-enabled=false", "taxify.saas.trial-notice-enabled=false",
        "fiscal-xml.sync.storage-path=target/nsu-qa-leak-xml",
        "fiscal-xml.sync.enabled=false", "fiscal-xml.rectification.enabled=false", "fiscal-xml.purge.enabled=false",
        "sefaz.dist.enabled=false", "nfse.adn.enabled=false", "audit.enabled=false", "pendencies.enabled=false",
        "acessorias.sync-enabled=false", "billing.sync-enabled=false", "efisco.sync.enabled=false",
        "efisco.certidao.enabled=false", "taxify.cte.link-enabled=false", "taxify.cte.reparse-enabled=false",
        "taxify.sieg-nsu.enabled=true", "taxify.sieg-nsu.cron=-", "taxify.sieg-nsu.max-retries=2",
        "taxify.sieg-nsu.start-margin-min=5", "taxify.sieg-nsu.rate-limited-retries=3",
        "spring.datasource.hikari.maximum-pool-size=6"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class NsuQaLeakTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 27, 10, 0);
    private static final String API_KEY = "chave-sieg-ficticia-vazamento";
    private static final String ISSUED = "2026-11-10T10:00:00-03:00";
    private static final Path STORAGE = Path.of("target/nsu-qa-leak-xml");
    /** What must never be in a log line: the fictitious CNPJs, the names in the XMLs, the key, a 44-digit key, a 14-digit number. */
    private static final List<String> FORBIDDEN = List.of(E1, E2, OUTSIDER, OTHER, NsuXmls.E3, "EMITENTE FICTICIO",
            "DESTINATARIO FICTICIO", "PRODUTO FICTICIO", "TRANSPORTADORA FICTICIA", API_KEY, "Cancelamento ficticio",
            "TEXTO CRU DO PROVEDOR");
    private static final Pattern KEY44 = Pattern.compile("(?<!\\d)\\d{44}(?!\\d)");
    private static final Pattern DIGITS14 = Pattern.compile("(?<!\\d)\\d{14}(?!\\d)");

    @TestConfiguration
    static class TestBeans {
        @Bean
        @Primary
        MutableClock leakClock() {
            return new MutableClock(NOW);
        }

        @Bean
        @Primary
        FakeCursorProvider leakProvider() {
            return new FakeCursorProvider();
        }
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FakeCursorProvider sieg;
    @Autowired
    private NsuCaptureService captureService;
    @Autowired
    private CaptureStreamRepository streamRepository;
    @Autowired
    private ProviderRateLimiter rateLimiter;
    @Autowired
    private FirmIntegrationService firmIntegrationService;
    @Autowired
    private AccountingFirmRepository firmRepository;
    @Autowired
    private MutableClock clock;

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Logger root;
    private UUID firmId;
    private UUID company1;
    private final List<UUID> companies = new ArrayList<>();

    @BeforeEach
    void fixture() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        clock.set(NOW);
        sieg.reset();
        firmId = UUID.randomUUID();
        Timestamp now = Timestamp.valueOf(NOW.minusDays(60));
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', 'Escritorio Vazamento Ficticio')",
                firmId.toString(), now);
        String plan = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'qa', 'Plano', ?)",
                plan, now, firmId.toString());
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'FISCAL_XML_IMPORT')", plan);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'SIEG_INTEGRATION')", plan);
        company1 = company(E1, "Empresa Vazamento Um", plan);
        AccountingFirm firm = firmRepository.findById(firmId).orElseThrow();
        FirmIntegration integration = new FirmIntegration(firm, IntegrationType.SIEG);
        integration.setApiKey(API_KEY);
        firmIntegrationService.save(integration);
        // only what the NSU cycles log from here on (the fixture's own persistence logs are not the subject)
        appender.start();
        root.addAppender(appender);
    }

    private UUID company(String cnpj, String name, String plan) {
        UUID id = UUID.randomUUID();
        String document = UUID.randomUUID().toString();
        Timestamp created = Timestamp.valueOf(NOW.minusDays(60));
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')",
                document, created, cnpj);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, ?, 1, 'PE')", id.toString(), created, firmId.toString(), document, name);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'qa', '2026-01-01', '2027-12-31', ?, ?)", UUID.randomUUID().toString(), created, id.toString(), plan);
        companies.add(id);
        return id;
    }

    @AfterEach
    void noSensitiveDataWasLoggedThenCleanUp() {
        List<ILoggingEvent> events = new ArrayList<>(appender.list);
        root.detachAppender(appender);
        appender.stop();
        appender.list.clear();
        try {
            for (ILoggingEvent event : events) {
                StringBuilder text = new StringBuilder(event.getFormattedMessage());
                IThrowableProxy throwable = event.getThrowableProxy();
                if (throwable != null) {
                    text.append(ThrowableProxyUtil.asString(throwable));
                }
                if (event.getArgumentArray() != null) {
                    for (Object argument : event.getArgumentArray()) {
                        text.append(' ').append(argument);
                    }
                }
                String line = text.toString();
                for (String forbidden : FORBIDDEN) {
                    assertThat(line).as("log of " + event.getLoggerName() + " carries " + forbidden).doesNotContain(forbidden);
                }
                assertThat(KEY44.matcher(line).find()).as("a 44-digit key in: " + event.getLoggerName() + " " + line).isFalse();
                assertThat(DIGITS14.matcher(line).find()).as("a 14-digit number in: " + event.getLoggerName() + " " + line).isFalse();
            }
        } finally {
            cleanUp();
        }
    }

    private void cleanUp() {
        String firm = firmId.toString();
        for (String stream : jdbc.queryForList("SELECT id FROM capture_stream WHERE scope_id = ?", String.class, firm)) {
            jdbc.update("DELETE FROM capture_stream_daily_stats WHERE stream_id = ?", stream);
            jdbc.update("DELETE FROM capture_read_failures WHERE stream_id = ?", stream);
            jdbc.update("DELETE FROM capture_stream_alerts WHERE stream_id = ?", stream);
        }
        jdbc.update("DELETE FROM capture_stream WHERE scope_id = ?", firm);
        jdbc.update("DELETE FROM provider_rate_slots WHERE scope_key = ?", firm);
        jdbc.update("DELETE FROM recovery_tasks WHERE accounting_firm_id = ?", firm);
        for (UUID company : companies) {
            String id = company.toString();
            jdbc.update("DELETE r FROM fiscal_document_references r JOIN fiscal_documents d ON d.id = r.document_id WHERE d.company_id = ?", id);
            jdbc.update("DELETE i FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id WHERE d.company_id = ?", id);
            for (int pass = 0; pass < 3; pass++) {
                for (String table : jdbc.queryForList("SELECT DISTINCT table_name FROM information_schema.columns WHERE table_schema = DATABASE()"
                        + " AND column_name = 'company_id' AND table_name NOT IN ('companies')", String.class)) {
                    try {
                        jdbc.update("DELETE FROM `" + table + "` WHERE company_id = ?", id);
                    } catch (DataAccessException ignored) {
                        // a child table first - the next pass
                    }
                }
            }
            String document = jdbc.queryForObject("SELECT document_id FROM companies WHERE id = ?", String.class, id);
            jdbc.update("DELETE FROM companies WHERE id = ?", id);
            jdbc.update("DELETE FROM documents WHERE id = ?", document);
        }
        companies.clear();
        for (String plan : jdbc.queryForList("SELECT id FROM plans WHERE accounting_firm_id = ?", String.class, firm)) {
            jdbc.update("DELETE FROM subscriptions WHERE plan_id = ?", plan);
            jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", plan);
            jdbc.update("DELETE FROM plans WHERE id = ?", plan);
        }
        jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
    }

    private void cursorAt(long cursor) {
        streamRepository.ensureFirmStream(firmId, "SIEG", RetrievalMode.NSU.name(), Instant.now());
        jdbc.update("UPDATE capture_stream SET cursor_value = ? WHERE scope_id = ?", cursor, firmId.toString());
    }

    /** The names of the files in the storage (an XML is stored as {@code <company folder>/<access key>.xml}). */
    private List<String> filesInStorage() throws IOException {
        if (!Files.exists(STORAGE)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(STORAGE)) {
            return files.filter(Files::isRegularFile).map(file -> file.getFileName().toString()).toList();
        }
    }

    @Test
    void aThirdPartyNoteLeavesNoFileNoRowNoLogAndTheBrokenStagesLogOnlyCodesAndClasses() throws Exception {
        cursorAt(0);
        sieg.documents.put(1L, NsuXmls.nfe(E1, OUTSIDER, ISSUED, 1));
        sieg.documents.put(2L, NsuXmls.nfe(OUTSIDER, OTHER, ISSUED, 2)); // a third party: nobody of the firm
        sieg.documents.put(3L, "<nfeProc><NFe><infNFe Id=\"NFe123\"><emit><CNPJ>11444777000161</CNPJ>".getBytes(StandardCharsets.UTF_8)); // cut off
        sieg.documents.put(4L, NsuXmls.cfe());
        sieg.documents.put(5L, NsuXmls.cancellation(NsuXmls.key(OUTSIDER, "2609", "55", 77), OUTSIDER, "2026-09-10T10:00:00-03:00")); // old, not ours
        String poisoned = new String(NsuXmls.nfe(E1, OUTSIDER, ISSUED, 6), StandardCharsets.UTF_8)
                .replace("<nNF>6</nNF>", "<nNF>" + "9".repeat(60) + "</nNF>");
        sieg.documents.put(6L, poisoned.getBytes(StandardCharsets.UTF_8));
        sieg.documents.put(7L, NsuXmls.nfe(OTHER, OUTSIDER, "2026-09-15T10:00:00-03:00", 7)); // too old
        sieg.first = 1;
        sieg.last = 7;
        rateLimiter.setSleeper(millis -> { });
        try {
            sieg.rateLimitedCalls.set(2);
            NsuCaptureService.CycleResult first = captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED); // 429 x2, then the batch fails to store (poison)
            clock.set(NOW.plusMinutes(5));
            NsuCaptureService.CycleResult second = captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED); // second failure: one by one, skips the poison
            assertThat(first.failure()).as("first cycle " + first).isNull();
            assertThat(second.cursorTo()).as("second cycle " + second).isEqualTo(7);
            sieg.failing = CaptureStreamCode.PROVIDER_UNAVAILABLE;
            clock.set(NOW.plusMinutes(20));
            captureService.runCycle(firmId, NsuCaptureService.Trigger.SCHEDULED); // the provider down
        } finally {
            rateLimiter.setSleeper(Thread::sleep);
        }

        // only the firm's note was stored: one row; the third party's, the cut-off XML, the CF-e and the old ones left nothing
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE company_id = ?", Integer.class, company1.toString())).isEqualTo(1);
        // NSU-RN-36: not one file of the third party (their issuer is in the key)
        assertThat(filesInStorage()).noneMatch(name -> name.contains(OUTSIDER)).noneMatch(name -> name.contains(OTHER))
                .anyMatch(name -> name.startsWith(NsuXmls.key(E1, "2611", "55", 1)) && name.endsWith(".xml"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_documents WHERE access_key IN (?, ?)", Integer.class,
                NsuXmls.key(OUTSIDER, "2611", "55", 2), NsuXmls.key(OTHER, "2611", "55", 7))).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_document_events e JOIN fiscal_documents d ON d.id = e.document_id"
                + " WHERE d.company_id = ?", Integer.class, company1.toString())).isZero();
        // nothing identifying in the stream's own columns either
        String columns = jdbc.queryForObject("SELECT CONCAT_WS('|', failure_code, warning_code) FROM capture_stream WHERE scope_id = ?",
                String.class, firmId.toString());
        for (String forbidden : FORBIDDEN) {
            assertThat(columns == null ? "" : columns).doesNotContain(forbidden);
        }
        assertThat(jdbc.queryForObject("SELECT unmatched FROM capture_stream_daily_stats s JOIN capture_stream c ON c.id = s.stream_id"
                + " WHERE c.scope_id = ?", Integer.class, firmId.toString())).isGreaterThanOrEqualTo(1);
    }
}
