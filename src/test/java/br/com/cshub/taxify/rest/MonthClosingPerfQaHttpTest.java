package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** QA de desempenho do painel do fechamento: carteira de 30 x 300 empresas (flag ligada), numero de SELECTs por requisicao e p50/p95. */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"taxify.month-closing.enabled=true", "taxify.platform.admin-logins=qa.fmperf.csadmin",
        "taxify.platform.owner-logins=qa.fmperf.csadmin", "taxify.platform.firm-id=" + MonthClosingPerfQaHttpTest.PLATFORM_FIRM,
        "taxify.reform.stock-survey.enabled=false"})
class MonthClosingPerfQaHttpTest {

    static final String PLATFORM_FIRM = "00000000-0000-0000-0000-0000000fa003";
    private static final String CS = "qa.fmperf.csadmin";
    private static final String KEY = "taxify.fiscal.month-closing-board";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 15, 10, 0);

    @TestConfiguration
    static class Beans {
        @Bean
        @Primary
        MutableClock qaPerfClock() {
            return new MutableClock(NOW);
        }
    }

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder encoder;

    private MonthClosingQaSupport s;
    private final List<String> firms = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        s = new MonthClosingQaSupport(jdbc, json, encoder, port, NOW);
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && url.startsWith("jdbc:mysql://localhost:"), "only local: " + url);
        clean();
        s.rawFirm(PLATFORM_FIRM, "CS Hub QA", null);
        s.user(PLATFORM_FIRM, CS, "ADMIN", null, true);
        String cs = s.token(CS, true);
        for (String[] d : new String[][]{{"QA_PGDAS", "FIXED_DAY", "20", "[\"SIMPLES_NACIONAL\"]"}, {"QA_PRES", "FIXED_DAY", "25", "[\"LUCRO_PRESUMIDO\"]"},
                {"QA_ALL", "LAST_BUSINESS_DAY", null, "[]"}, {"QA_FRONT", "FROM_SOURCE", null, "[]"}}) {
            MonthClosingQaSupport.Resp r = s.call("POST", "/platform/obligation-types", cs,
                    s.def(d[0], d[1], d[2] == null ? null : Integer.valueOf(d[2]), "NEXT", d[3], "AUTO", "2026-01-01"));
            assertThat(r.status()).as(r.raw()).isEqualTo(201);
            assertThat(s.call("POST", "/platform/obligation-types/" + r.body().get("id").asText() + "/confirm", cs, null).status()).isEqualTo(200);
        }
    }

    @AfterEach
    void tearDown() {
        clean();
        for (String f : firms) {
            jdbc.update("DELETE i FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id JOIN companies c ON c.id = d.company_id WHERE c.accounting_firm_id = ?", f);
            jdbc.update("DELETE d FROM fiscal_documents d JOIN companies c ON c.id = d.company_id WHERE c.accounting_firm_id = ?", f);
            s.removeFirm(f);
        }
        jdbc.update("UPDATE feature_flags SET stage = 'DEVELOPMENT' WHERE flag_key = ?", KEY);
        jdbc.update("UPDATE feature_flag_revision SET revision = revision + 1 WHERE id = 1");
    }

    private void clean() {
        jdbc.update("DELETE o FROM company_obligations o JOIN obligation_types t ON t.id = o.obligation_type_id WHERE t.code LIKE 'QA\\_%'");
        jdbc.update("DELETE FROM obligation_types WHERE code LIKE 'QA\\_%'");
        s.removeFirm(PLATFORM_FIRM);
    }

    private String seedFirm(String label, int companies) throws Exception {
        String firm = s.rawFirm(UUID.randomUUID().toString(), label + " " + s.prefix, "ACTIVE");
        firms.add(firm);
        s.user(firm, "admin" + companies, "ADMIN", null, false);
        String[] regimes = {"SIMPLES_NACIONAL", "SIMPLES_NACIONAL", "LUCRO_PRESUMIDO", "LUCRO_REAL", "SIMPLES_NACIONAL"};
        List<Object[]> docs = new ArrayList<>();
        List<Object[]> items = new ArrayList<>();
        for (int i = 0; i < companies; i++) {
            String c = s.company(firm, String.format("Carteira %04d Exemplo Ltda", i), MonthClosingQaSupport.cnpj(String.format("%08d", 50_000_000 + i + companies * 7), "0001"),
                    regimes[i % regimes.length]);
            for (int n = 0; n < 2; n++) {
                String id = UUID.randomUUID().toString();
                docs.add(new Object[]{id, Timestamp.valueOf(NOW), c, MonthClosingQaSupport.digits(44), String.valueOf(1000 + n),
                        Timestamp.valueOf(LocalDateTime.of(2026, 11, 5 + n, 10, 0)), new BigDecimal("12345.67").add(BigDecimal.valueOf(i))});
                items.add(new Object[]{UUID.randomUUID().toString(), id, new BigDecimal("12345.67").add(BigDecimal.valueOf(i))});
            }
        }
        jdbc.batchUpdate("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id, access_key, model,"
                + " number, xml_file_path, direction, status, issue_date, company_role, metadata_version, issuer_document, issuer_document_type, issuer_name,"
                + " recipient_document, recipient_document_type, recipient_name, total_amount) VALUES (?, 0, ?, 'qa', 'NFE', 'SIEG', ?, ?, '55', ?,"
                + " 'xml/qa.xml', 'OUTBOUND', 'AUTHORIZED', ?, 'ISSUER', 6, '11222333000181', 'CNPJ', 'Fornecedor Ficticio', '44555666000199', 'CNPJ',"
                + " 'Cliente Ficticio', ?)", docs);
        jdbc.batchUpdate("INSERT INTO fiscal_document_items (id, document_id, item_number, cfop, total_amount) VALUES (?, ?, 1, '5102', ?)", items);
        return firm;
    }

    private long selects() {
        return jdbc.query("SHOW GLOBAL STATUS LIKE 'Com_select'", rs -> rs.next() ? rs.getLong(2) : -1L);
    }

    @Test
    void theBoardRunsTheSameNumberOfSelectsWhateverTheSizeOfThePortfolio() throws Exception {
        String smallFirm = seedFirm("Carteira pequena", 30);
        String bigFirm = seedFirm("Carteira grande", 300);
        // the two firms share the login prefix: log in as each admin by firm
        String bigAdmin = jdbc.queryForObject("SELECT login FROM users WHERE accounting_firm_id = ?", String.class, bigFirm);
        String smallAdmin = jdbc.queryForObject("SELECT login FROM users WHERE accounting_firm_id = ?", String.class, smallFirm);
        String small = s.token(smallAdmin, true);
        String big = s.token(bigAdmin, true);

        StringBuilder out = new StringBuilder();
        String f120 = seedFirm("Carteira 120", 120);
        String t120 = s.token(jdbc.queryForObject("SELECT login FROM users WHERE accounting_firm_id = ?", String.class, f120), true);
        String f600 = seedFirm("Carteira 600", 600);
        String t600 = s.token(jdbc.queryForObject("SELECT login FROM users WHERE accounting_firm_id = ?", String.class, f600), true);
        for (String q : new String[]{"competence=2026-11&size=100", "competence=2026-11&size=20"}) {
            long[] n = new long[4];
            String[] tk = {small, t120, big, t600};
            for (int i = 0; i < 4; i++) {
                call(tk[i], q);
                long x0 = selects();
                call(tk[i], q);
                n[i] = selects() - x0;
            }
            out.append(String.format("QA-PERF selects %s: 30=%d 120=%d 300=%d 600=%d%n", q, n[0], n[1], n[2], n[3]));
        }
        for (String q : new String[]{"competence=2026-11&size=100", "competence=2026-11&size=20", "competence=2026-11&size=100&status=OVERDUE,DUE_SOON",
                "competence=2026-11&size=100&search=Carteira%200007"}) {
            call(small, q);
            call(big, q);
            long a0 = selects();
            JsonNode a = call(small, q);
            long a1 = selects();
            JsonNode b = call(big, q);
            long b1 = selects();
            out.append(String.format("QA-PERF %-60s small(30)=%d selects totalElements=%d | big(300)=%d selects totalElements=%d%n", q, a1 - a0,
                    a.get("totalElements").asLong(), b1 - a1, b.get("totalElements").asLong()));
        }
        // latency, 300 companies, flag on
        for (String q : new String[]{"competence=2026-11&size=100", "competence=2026-11&size=20"}) {
            List<Long> times = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                long t0 = System.nanoTime();
                call(big, q);
                times.add((System.nanoTime() - t0) / 1_000_000);
            }
            Collections.sort(times);
            out.append(String.format("QA-PERF latency %s: p50=%d ms p95=%d ms max=%d ms%n", q, times.get(9), times.get(18), times.get(19)));
        }
        String companyId = jdbc.queryForObject("SELECT id FROM companies WHERE accounting_firm_id = ? LIMIT 1", String.class, bigFirm);
        List<Long> times = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            long t0 = System.nanoTime();
            assertThat(s.call("GET", "/fiscal/month-closing/" + companyId + "?competence=2026-11", big, null).status()).isEqualTo(200);
            times.add((System.nanoTime() - t0) / 1_000_000);
        }
        Collections.sort(times);
        out.append(String.format("QA-PERF latency sheet: p50=%d ms p95=%d ms%n", times.get(7), times.get(13)));
        // the old assessment screen of the same portfolio, for reference
        times = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            long t0 = System.nanoTime();
            assertThat(s.call("GET", "/fiscal/apuracao?month=2026-11", big, null).status()).isEqualTo(200);
            times.add((System.nanoTime() - t0) / 1_000_000);
        }
        Collections.sort(times);
        out.append(String.format("QA-PERF reference /fiscal/apuracao (300): p50=%d ms p95=%d ms%n", times.get(5), times.get(9)));
        System.out.print(out);
    }

    private JsonNode call(String token, String query) throws Exception {
        MonthClosingQaSupport.Resp r = s.call("GET", "/fiscal/month-closing?" + query, token, null);
        assertThat(r.status()).as(r.raw()).isEqualTo(200);
        return r.body();
    }
}
