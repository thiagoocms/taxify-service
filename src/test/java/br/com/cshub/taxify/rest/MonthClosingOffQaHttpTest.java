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
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** QA, chave TAXIFY_MONTH_CLOSING_ENABLED desligada (padrao), por HTTP real: 404 em tudo, /platform/** vivo, nada de pendencia, resto sem regressao. */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"taxify.platform.admin-logins=qa.fmoff.csadmin", "taxify.platform.owner-logins=qa.fmoff.csadmin",
        "taxify.platform.firm-id=" + MonthClosingOffQaHttpTest.PLATFORM_FIRM, "taxify.reform.stock-survey.enabled=false"})
class MonthClosingOffQaHttpTest {

    static final String PLATFORM_FIRM = "00000000-0000-0000-0000-0000000fa002";
    private static final String CS = "qa.fmoff.csadmin";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 22, 9, 0);

    @TestConfiguration
    static class Beans {
        @Bean
        @Primary
        MutableClock qaOffClock() {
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
    private String firm;
    private String company;

    @BeforeEach
    void setUp() {
        s = new MonthClosingQaSupport(jdbc, json, encoder, port, NOW);
        String url = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && url.startsWith("jdbc:mysql://localhost:"), "only local: " + url);
        clean();
        s.rawFirm(PLATFORM_FIRM, "CS Hub QA", null);
        s.user(PLATFORM_FIRM, CS, "ADMIN", null, true);
        firm = s.rawFirm(java.util.UUID.randomUUID().toString(), "Escritorio Off " + s.prefix, "ACTIVE");
        s.user(firm, "admin", "ADMIN", null, false);
        company = s.company(firm, "Empresa Off Exemplo Ltda", MonthClosingQaSupport.cnpj("11222333", "0001"), "SIMPLES_NACIONAL");
    }

    @AfterEach
    void tearDown() {
        clean();
        if (firm != null) {
            s.removeFirm(firm);
        }
    }

    private void clean() {
        jdbc.update("DELETE FROM obligation_types WHERE code LIKE 'QA\\_%'");
        jdbc.update("DELETE FROM calendar_holidays WHERE name LIKE 'QA %'");
        s.removeFirm(PLATFORM_FIRM);
    }

    @Test
    void everyRouteIs404WhilePlatformAndOldFeaturesKeepWorking() throws Exception {
        String admin = s.token("admin", false);
        String cs = s.token(CS, true);
        String[][] routes = {
                {"GET", "/fiscal/month-closing"}, {"GET", "/fiscal/month-closing/" + company + "?competence=2026-11"},
                {"PUT", "/fiscal/month-closing/" + company + "/obligations/QA_X?competence=2026-11"},
                {"GET", "/companies/" + company + "/obligation-settings"}, {"PUT", "/companies/" + company + "/obligation-settings"},
                {"GET", "/obligation-types"}};
        for (String token : new String[]{admin, cs}) {
            for (String[] r : routes) {
                MonthClosingQaSupport.Resp resp = s.call(r[0], r[1], token, r[0].equals("PUT") ? "{\"status\":\"DONE\",\"obligationCode\":\"QA_X\",\"mode\":\"ALWAYS\"}" : null);
                assertThat(resp.status()).as(r[0] + " " + r[1]).isEqualTo(404);
                assertThat(resp.code()).isEqualTo("error.feature.not.available");
            }
        }
        // the menu flag is off
        assertThat(s.call("GET", "/features/me", admin, null).raw()).contains("\"taxify.fiscal.month-closing-board\":false");
        // platform: catalog and holidays work before the go-live
        MonthClosingQaSupport.Resp created = s.call("POST", "/platform/obligation-types", cs, s.def("QA_PGDAS", "FIXED_DAY", 20, "NEXT", "[\"SIMPLES_NACIONAL\"]", "AUTO", "2026-01-01"));
        assertThat(created.status()).as(created.raw()).isEqualTo(201);
        assertThat(s.call("POST", "/platform/obligation-types/" + created.body().get("id").asText() + "/confirm", cs, null).status()).isEqualTo(200);
        assertThat(s.call("POST", "/platform/holidays", cs, "{\"date\":\"2026-12-25\",\"scope\":\"NATIONAL\",\"name\":\"QA feriado\"}").status()).isEqualTo(201);
        assertThat(s.call("GET", "/platform/obligation-types", cs, null).status()).isEqualTo(200);
        assertThat(s.call("GET", "/platform/holidays?year=2026", cs, null).status()).isEqualTo(200);
        // no pendency of obligation is generated, even with a confirmed overdue obligation
        assertThat(s.call("POST", "/pendencias/atualizar?companyId=" + company, admin, null).status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pendencies WHERE company_id = ? AND type LIKE 'OBLIGATION_%'", Integer.class, company)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM company_obligations WHERE company_id = ?", Integer.class, company)).isZero();
        // regression: the old screens
        for (String path : new String[]{"/fiscal/apuracao?month=2026-11", "/fiscal/apuracao/" + company + "?month=2026-11", "/retencoes?competencia=2026-11",
                "/pendencias", "/pendencias/resumo", "/companies", "/features/me"}) {
            assertThat(s.call("GET", path, admin, null).status()).as(path).isEqualTo(200);
        }
    }
}
