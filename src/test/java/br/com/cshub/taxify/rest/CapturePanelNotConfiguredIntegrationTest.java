package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.CapturePanelProperties;
import br.com.cshub.taxify.enumerated.ParallelExitKind;
import br.com.cshub.taxify.enumerated.ParallelExitReason;
import br.com.cshub.taxify.enumerated.PlanServiceEnum;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.service.capture.nsu.NsuModeService;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.JvmTime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import br.com.cshub.taxify.support.IntegrationTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Painel da captura: canal sem certificado é "Não configurado", não erro (spec 2026-11-28, CNC-RN-01 a 08), de ponta a
 * ponta pelos endpoints do escritório e da plataforma: CT-01 a CT-15. Hoje é 28/11/2026 10:00 em Recife. Escritório A
 * com 306 empresas (SIEG, SEFAZ e ADN no plano, nenhum certificado; o SIEG com 290 em dia, 10 pendentes e 6 com erro) e
 * as rodadas anteriores de SEFAZ e ADN gravadas com {@code CERT_MISSING}; a matriz fictícia 11.222.333/0001-81 com 39
 * filiais da mesma raiz; escritório B com 5 empresas sem certificado. CNPJs fictícios com dígito válido; e-mails
 * {@code @exemplo.test}. Nenhuma chamada a SIEG, SEFAZ ou ADN: as rotinas estão desligadas e as etapas vêm do banco.
 *
 * <p><b>Só roda contra um MySQL local</b> ({@code DB_HOST=localhost}); cada teste confere a URL real da conexão.
 */
@IntegrationTest
@SpringBootTest(properties = {
        "taxify.platform.admin-logins=it.cnc.csadmin",
        "taxify.platform.firm-id=" + CapturePanelNotConfiguredIntegrationTest.PLATFORM_FIRM,
        "taxify.capture-panel.platform-enabled=true",
        "taxify.capture-priority.purge-enabled=false",
        "taxify.saas.purge-enabled=false", "taxify.saas.trial-notice-enabled=false", "taxify.saas.access-enabled=false",
        "taxify.pendency-alerts.enabled=false", "taxify.password.reset-purge-enabled=false",
        "fiscal-xml.sync.enabled=true", "fiscal-xml.sync.cron=-", "fiscal-xml.sync.batch-size=2",
        "fiscal-xml.sync.reference-date=2026-11-28",
        "fiscal-xml.rectification.enabled=false", "fiscal-xml.purge.enabled=false",
        "sefaz.dist.enabled=false", "taxify.sefaz-cte.enabled=false", "sefaz.dist.ufs=PE", "nfse.adn.enabled=false", "audit.enabled=false",
        "pendencies.enabled=false", "acessorias.sync-enabled=false", "billing.sync-enabled=false",
        "efisco.sync.enabled=false", "efisco.certidao.enabled=false",
        // CT-16: the NSU on (its cron off), so a firm can be in the NSU mode
        "taxify.sieg-nsu.enabled=true", "taxify.sieg-nsu.cron=-", "taxify.cte.reparse-enabled=false"
})
@AutoConfigureMockMvc
class CapturePanelNotConfiguredIntegrationTest {

    static final String PLATFORM_FIRM = "00000000-0000-0000-0000-0000000c0de2";
    private static final String BASE = "/api/v1";
    private static final String PASSWORD = "SenhaDeTeste2026";
    private static final String CSADMIN = "it.cnc.csadmin";
    private static final Random RANDOM = new Random();
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 28, 10, 0);
    private static final LocalDate TODAY = NOW.toLocalDate();
    private static final String HEAD_OFFICE_ROOT = "11222333";
    private static final String MISSING = "Sem certificado A1 da empresa ou da matriz";
    private static final String RECEIVED = "Certificado recebido; aguardando a próxima consulta";
    private static final List<String> SITUATIONS = List.of("EM_DIA", "PENDENTE", "ATRASADA", "COM_ERRO", "NUNCA_TENTADA",
            "NOT_CONFIGURED", "NOT_APPLICABLE", "INCOMPLETE_REGISTRATION", "FORA_DO_PLANO", "BLOQUEADA");

    @TestConfiguration
    static class TestBeans {
        @Bean
        @Primary
        MutableClock notConfiguredTestClock() {
            return new MutableClock(NOW);
        }
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MutableClock clock;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private CapturePanelProperties panelProperties;
    @Autowired
    private NsuModeService nsuModeService;

    private final List<String> firms = new CopyOnWriteArrayList<>();
    private final String prefix = "itcnc" + Integer.toHexString(RANDOM.nextInt(0xfffff)) + ".";

    private String fullPlanA;

    @BeforeEach
    void setUp() {
        String connection = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(connection != null
                        && (connection.startsWith("jdbc:mysql://localhost:") || connection.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + connection);
        clock.set(NOW);
        panelProperties.setPlatformEnabled(true);
        removeFirm(PLATFORM_FIRM);
        rawFirm(PLATFORM_FIRM, "CS Hub (teste)", null);
        user(PLATFORM_FIRM, CSADMIN, "ADMIN", null);
    }

    @AfterEach
    void tearDown() {
        for (String firm : firms) {
            removeFirm(firm);
        }
        firms.clear();
        removeFirm(PLATFORM_FIRM);
    }

    // ================================================================== CT-01, CT-02, CT-07 to CT-14

    @Test
    void portfolioOf306CompaniesWithoutCertificates() throws Exception {
        String firmA = firm("Escritório Exemplo", "ACTIVE");
        String firmB = firm("Escritório Beta", "ACTIVE");
        fullPlanA = plan(firmA, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION,
                PlanServiceEnum.SEFAZ_INTEGRATION, PlanServiceEnum.NFSE_NATIONAL_INTEGRATION);
        String fullPlanB = plan(firmB, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION,
                PlanServiceEnum.SEFAZ_INTEGRATION, PlanServiceEnum.NFSE_NATIONAL_INTEGRATION);

        // the head office 11.222.333/0001-81 and 39 branches of the root: 40 companies, all with SIEG up to date
        List<String> cnpjs = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (int i = 1; i <= 40; i++) {
            cnpjs.add(cnpj(HEAD_OFFICE_ROOT, String.format("%04d", i)));
            names.add(i == 1 ? "Matriz Exemplo Têxtil" : "Filial Exemplo " + i);
        }
        assertThat(cnpjs.getFirst()).isEqualTo("11222333000181");
        List<String> root = companies(firmA, fullPlanA, cnpjs, names);
        List<String> upToDate = companies(firmA, fullPlanA, randomCnpjs(250), names("Empresa Em Dia", 250));
        List<String> pending = companies(firmA, fullPlanA, randomCnpjs(10), names("Empresa Pendente", 10));
        List<String> withError = companies(firmA, fullPlanA, randomCnpjs(6), names("Empresa Com Erro", 6));
        siegUpToDate(root);
        siegUpToDate(upToDate);
        siegPending(pending);
        siegUpToDate(withError);
        siegAuthFailure(withError);
        List<String> allA = new ArrayList<>(root);
        allA.addAll(upToDate);
        allA.addAll(pending);
        allA.addAll(withError);
        // the previous rounds of SEFAZ and ADN recorded CERT_MISSING for everybody (P-01: the routines keep running)
        certMissingRecorded(allA);
        List<String> companiesB = companies(firmB, fullPlanB, randomCnpjs(5), names("Empresa Beta", 5));
        siegUpToDate(companiesB);
        certMissingRecorded(companiesB);

        user(firmA, "carla.admin", "ADMIN", null);
        String ana = user(firmA, "ana.fiscal", "EMPLOYEE", "FISCAL");
        user(firmB, "admin.beta", "ADMIN", null);
        String carla = token("carla.admin");

        // CT-01: "Com erro" only with the 6 real failures; 306 without a certificate
        JsonNode view = ok(get(BASE + "/capture-panel?size=100"), carla);
        assertSummary(view, Map.of("EM_DIA", 290L, "PENDENTE", 10L, "COM_ERRO", 6L), 306);
        assertMissing(view, 306, 306, 306);
        assertThat(view.at("/page/totalElements").asLong()).isEqualTo(306);

        // CA-01 / CNC-RN-06 in the detail of a company up to date
        JsonNode detail = ok(get(BASE + "/capture-panel/companies/" + upToDate.getFirst()), carla);
        assertThat(detail.get("status").asText()).as("CA-02").isEqualTo("EM_DIA");
        for (String channel : List.of("SEFAZ", "ADN")) {
            JsonNode direct = detail.at("/channels/" + channel);
            assertThat(direct.get("status").asText()).isEqualTo("NOT_CONFIGURED");
            assertThat(direct.get("reason").asText()).isEqualTo(MISSING);
            assertThat(direct.get("failureCode").isNull()).isTrue();
            assertThat(direct.get("failureMessage").isNull()).isTrue();
            assertThat(direct.at("/certificate/present").asBoolean()).isFalse();
            assertThat(direct.at("/certificate/fromHeadOffice").asBoolean()).isFalse();
            assertThat(direct.at("/certificate/validUntil").isNull()).isTrue();
        }
        assertThat(detail.at("/channels/SIEG/status").asText()).isEqualTo("EM_DIA");
        assertThat(detail.get("lastFailure").isNull()).as("the open CERT_MISSING is not the last failure").isTrue();
        assertThat(stageCodes(detail)).as("the history keeps the record").contains("SEFAZ_DIST:CERT_MISSING", "NFSE_ADN:CERT_MISSING");

        // CA-03: SIEG with error and the channels not configured = the SIEG's error
        JsonNode errorDetail = ok(get(BASE + "/capture-panel/companies/" + withError.getFirst()), carla);
        assertThat(errorDetail.get("status").asText()).isEqualTo("COM_ERRO");
        assertThat(errorDetail.get("statusReason").asText())
                .isEqualTo("O SIEG recusou a chave da API do escritório (HTTP 401). Confira a chave em Integrações.");
        assertThat(errorDetail.at("/lastFailure/stage").asText()).isEqualTo("SIEG_RECEIVED");
        assertThat(errorDetail.at("/lastFailure/explainsStatus").asBoolean()).isTrue();

        // CT-09: no company is NOT_CONFIGURED as a whole (all have SIEG); per channel, all 306
        assertThat(total(ok(get(BASE + "/capture-panel?situacao=NOT_CONFIGURED"), carla))).isZero();
        assertThat(total(ok(get(BASE + "/capture-panel?situacao=NOT_CONFIGURED&canal=SEFAZ"), carla))).isEqualTo(306);
        assertThat(total(ok(get(BASE + "/capture-panel?situacao=COM_ERRO"), carla))).isEqualTo(6);

        // CNC-RN-08: the filter, combined with tipo and busca (AND), paginated as before
        JsonNode missing = ok(get(BASE + "/capture-panel?missingCertificate=true&size=50"), carla);
        assertThat(total(missing)).isEqualTo(306);
        assertThat(missing.at("/page/content").size()).isEqualTo(50);
        assertThat(missing.at("/page/totalPages").asInt()).isEqualTo(7);
        assertThat(total(ok(get(BASE + "/capture-panel?missingCertificate=true&canal=ADN"), carla))).isEqualTo(306);
        assertThat(total(ok(get(BASE + "/capture-panel?missingCertificate=true&tipo=NFE_RECEBIDAS"), carla))).isEqualTo(16);
        assertThat(total(ok(get(BASE + "/capture-panel?missingCertificate=true&busca=pendente"), carla))).isEqualTo(10);
        assertThat(total(ok(get(BASE + "/capture-panel?missingCertificate=false&situacao=PENDENTE"), carla))).isEqualTo(10);

        // CT-07 / CT-08: exclusive with situacao, never with SIEG - 400 in both views
        for (String query : List.of("missingCertificate=true&situacao=COM_ERRO", "missingCertificate=true&canal=SIEG",
                "missingCertificate=true&situacao=NOT_CONFIGURED&canal=SEFAZ")) {
            MvcResult firmCall = call(auth(get(BASE + "/capture-panel?" + query), carla));
            assertThat(status(firmCall)).as(query).isEqualTo(400);
            assertThat(code(firmCall)).isEqualTo("error.generic.bad.request");
            MvcResult platformCall = call(auth(get(BASE + "/platform/capture-panel?" + query), token(CSADMIN)));
            assertThat(status(platformCall)).as("platform " + query).isEqualTo(400);
            assertThat(code(platformCall)).isEqualTo("error.generic.bad.request");
        }

        // CT-14: 4 inactive companies leave the counts unless incluirInativas=true
        List<String> inactive = upToDate.subList(246, 250);
        setActive(inactive, false);
        JsonNode withoutInactive = ok(get(BASE + "/capture-panel"), carla);
        assertMissing(withoutInactive, 302, 302, 302);
        assertSummary(withoutInactive, Map.of("EM_DIA", 286L, "PENDENTE", 10L, "COM_ERRO", 6L), 302);
        assertMissing(ok(get(BASE + "/capture-panel?incluirInativas=true"), carla), 306, 306, 306);
        assertThat(total(ok(get(BASE + "/capture-panel?missingCertificate=true"), carla))).isEqualTo(302);
        setActive(inactive, true);

        // CT-10: isolation - B sees its 5; A's ADMIN gets 404 on a company of B
        JsonNode bView = ok(get(BASE + "/capture-panel"), token("admin.beta"));
        assertMissing(bView, 5, 5, 5);
        assertThat(ids(bView)).containsExactlyInAnyOrderElementsOf(companiesB);
        assertThat(status(call(auth(get(BASE + "/capture-panel/companies/" + companiesB.getFirst()), carla)))).isEqualTo(404);

        // CT-13: the platform - per firm and in total (the difference made by A and B in the shared test database)
        String csadmin = token(CSADMIN);
        assertMissing(ok(get(BASE + "/platform/capture-panel?firmId=" + firmB), csadmin), 5, 5, 5);
        assertMissing(ok(get(BASE + "/platform/capture-panel?firmId=" + firmA), csadmin), 306, 306, 306);
        assertThat(total(ok(get(BASE + "/platform/capture-panel?firmId=" + firmB + "&missingCertificate=true&canal=SEFAZ"), csadmin)))
                .isEqualTo(5);
        JsonNode everybody = ok(get(BASE + "/platform/capture-panel"), csadmin);
        List<String> aAndB = new ArrayList<>(allA);
        aAndB.addAll(companiesB);
        setActive(aAndB, false);
        JsonNode others = ok(get(BASE + "/platform/capture-panel"), csadmin);
        setActive(aAndB, true);
        assertThat(everybody.at("/summary/missingCertificate/companies").asLong()
                - others.at("/summary/missingCertificate/companies").asLong()).isEqualTo(311);
        assertThat(sum(everybody) - sum(others)).as("byStatus adds up to the scope").isEqualTo(311);

        // CT-02: the head office's certificate (until 2027) covers the 40 companies of the root
        certificate(root.getFirst(), LocalDateTime.of(2027, 3, 15, 12, 0));
        JsonNode afterCertificate = ok(get(BASE + "/capture-panel"), carla);
        assertMissing(afterCertificate, 266, 266, 266);
        assertSummary(afterCertificate, Map.of("EM_DIA", 250L, "NUNCA_TENTADA", 40L, "PENDENTE", 10L, "COM_ERRO", 6L), 306);
        assertThat(total(ok(get(BASE + "/capture-panel?missingCertificate=true&canal=SEFAZ"), carla))).isEqualTo(266);
        assertThat(total(ok(get(BASE + "/capture-panel?situacao=NUNCA_TENTADA"), carla))).isEqualTo(40);
        // CA-06: a branch - SEFAZ and ADN waiting for the next query, lastFailure without the CERT_MISSING
        JsonNode branch = ok(get(BASE + "/capture-panel/companies/" + root.get(7)), carla);
        assertThat(branch.get("status").asText()).isEqualTo("NUNCA_TENTADA");
        for (String channel : List.of("SEFAZ", "ADN")) {
            JsonNode direct = branch.at("/channels/" + channel);
            assertThat(direct.get("status").asText()).isEqualTo("NUNCA_TENTADA");
            assertThat(direct.get("reason").asText()).isEqualTo(RECEIVED);
            assertThat(direct.get("failureCode").isNull()).isTrue();
            assertThat(direct.at("/certificate/present").asBoolean()).isTrue();
            assertThat(direct.at("/certificate/fromHeadOffice").asBoolean()).isTrue();
            assertThat(direct.at("/certificate/validUntil").asText()).isEqualTo("2027-03-15");
        }
        assertThat(branch.get("lastFailure").isNull()).isTrue();
        assertThat(stageCodes(branch)).contains("SEFAZ_DIST:CERT_MISSING");
        // after the next round the usual rules apply (CP-RN-07)
        nextRoundOk(root.get(7));
        JsonNode afterRound = ok(get(BASE + "/capture-panel/companies/" + root.get(7)), carla);
        assertThat(afterRound.at("/channels/SEFAZ/status").asText()).isEqualTo("EM_DIA");
        assertThat(afterRound.at("/channels/ADN/status").asText()).isEqualTo("EM_DIA");
        assertThat(afterRound.get("status").asText()).isEqualTo("EM_DIA");
        assertThat(afterRound.at("/lastFailure/resolved").asBoolean()).as("a resolved failure is shown as before").isTrue();

        // CT-11: the FISCAL sees only the portfolio - 12 companies, 9 of them without a certificate
        for (String company : root.subList(10, 13)) {
            portfolio(ana, company);
        }
        for (String company : upToDate.subList(0, 9)) {
            portfolio(ana, company);
        }
        JsonNode anaView = ok(get(BASE + "/capture-panel"), token("ana.fiscal"));
        assertThat(total(anaView)).isEqualTo(12);
        assertMissing(anaView, 9, 9, 9);
        assertThat(total(ok(get(BASE + "/capture-panel?missingCertificate=true"), token("ana.fiscal")))).isEqualTo(9);

        // CT-12: firm A blocked - everything BLOQUEADA, nothing "without a certificate"
        jdbc.update("UPDATE firm_subscriptions SET status = 'BLOCKED' WHERE accounting_firm_id = ?", firmA);
        JsonNode blocked = ok(get(BASE + "/capture-panel"), carla);
        assertSummary(blocked, Map.of("BLOQUEADA", 306L), 306);
        assertMissing(blocked, 0, 0, 0);
        assertThat(total(ok(get(BASE + "/capture-panel?missingCertificate=true"), carla))).isZero();
        assertMissing(ok(get(BASE + "/platform/capture-panel?firmId=" + firmA), csadmin), 0, 0, 0);
    }

    // ================================================================== CT-03 to CT-06, CT-15, CA-04, CA-05, CA-09

    /**
     * CT-16: a company of a firm in the NSU mode (out of the parallel), SIEG up to date and no A1 certificate - the company
     * is EM_DIA (the SIEG decides), SEFAZ and ADN are NOT_CONFIGURED, and the SIEG channel keeps {@code mode} and
     * {@code nsu}.
     */
    @Test
    void aCompanyOfAFirmInTheNsuModeWithSiegUpToDateAndNoCertificate() throws Exception {
        String firm = firm("Escritório NSU", "ACTIVE");
        String full = plan(firm, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION,
                PlanServiceEnum.SEFAZ_INTEGRATION, PlanServiceEnum.NFSE_NATIONAL_INTEGRATION);
        String company = companies(firm, full, randomCnpjs(1), List.of("Varejo NSU Ltda")).getFirst();
        siegUpToDate(List.of(company));
        // the parallel's exit approved (N2-RN-01): the NSU replaces the period mode
        nsuModeService.configure(UUID.fromString(firm), RetrievalMode.NSU, TODAY.minusDays(1), "it");
        nsuModeService.approveExit(UUID.fromString(firm), ParallelExitKind.OVERRIDE, ParallelExitReason.OTHER, null, "it");
        assertThat(nsuModeService.mode(UUID.fromString(firm))).isEqualTo(NsuModeService.Mode.NSU);
        user(firm, "admin.nsu", "ADMIN", null);
        String admin = token("admin.nsu");

        JsonNode row = row(ok(get(BASE + "/capture-panel"), admin), company);
        assertThat(row.get("status").asText()).isEqualTo("EM_DIA");
        assertThat(row.at("/channels/SIEG/status").asText()).isEqualTo("EM_DIA");
        assertThat(row.at("/channels/SIEG/mode").asText()).isEqualTo("NSU");
        assertThat(row.at("/channels/SIEG").has("nsu")).isTrue();
        assertThat(row.at("/channels/SEFAZ/status").asText()).isEqualTo("NOT_CONFIGURED");
        assertThat(row.at("/channels/ADN/status").asText()).isEqualTo("NOT_CONFIGURED");

        JsonNode detail = ok(get(BASE + "/capture-panel/companies/" + company), admin);
        assertThat(detail.get("status").asText()).isEqualTo("EM_DIA");
        assertThat(detail.at("/channels/SIEG/mode").asText()).isEqualTo("NSU");
        assertThat(detail.at("/channels/SEFAZ/status").asText()).isEqualTo("NOT_CONFIGURED");
        assertThat(detail.at("/channels/ADN/status").asText()).isEqualTo("NOT_CONFIGURED");
    }

    @Test
    void channelRulesThroughTheApi() throws Exception {
        String firm = firm("Escritório Gama", "ACTIVE");
        String full = plan(firm, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION,
                PlanServiceEnum.SEFAZ_INTEGRATION, PlanServiceEnum.NFSE_NATIONAL_INTEGRATION);
        String noAdn = plan(firm, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION,
                PlanServiceEnum.SEFAZ_INTEGRATION);
        String sefazOnly = plan(firm, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SEFAZ_INTEGRATION);

        String onlySefazMissing = companies(firm, noAdn, randomCnpjs(1), List.of("Sem ADN Ltda")).getFirst();
        List<String> expired = companies(firm, full, randomCnpjs(2), names("Vencido Ontem", 2));
        String endsToday = companies(firm, full, randomCnpjs(1), List.of("Vence Hoje Ltda")).getFirst();
        String noCnpj = companies(firm, full, List.of(digits(11)), List.of("Sem CNPJ Ltda")).getFirst();
        String noChannel = companies(firm, sefazOnly, randomCnpjs(1), List.of("Só SEFAZ Ltda")).getFirst();
        String adnMissing = companies(firm, full, randomCnpjs(1), List.of("Só Falta Certificado Ltda")).getFirst();
        List<String> withSieg = new ArrayList<>(List.of(onlySefazMissing, endsToday, noCnpj, adnMissing));
        withSieg.addAll(expired);
        siegUpToDate(withSieg);
        siegUpToDate(List.of(noChannel));
        // CT-03: the company's own certificate ended on 27/11/2026
        for (String company : expired) {
            certificate(company, LocalDateTime.of(2026, 11, 27, 18, 0));
        }
        // CT-04: valid until today, the stage open with CERT_EXPIRED
        certificate(endsToday, LocalDateTime.of(2026, 11, 28, 18, 0));
        stage(endsToday, "SEFAZ_DIST", "CERT_EXPIRED");
        directControl("sefaz_dist_control", endsToday, "ERRO");
        user(firm, "admin.gama", "ADMIN", null);
        String admin = token("admin.gama");

        JsonNode view = ok(get(BASE + "/capture-panel"), admin);
        // only the SEFAZ of "Sem ADN", the SEFAZ of "Só SEFAZ" and both channels of "Só Falta Certificado"
        assertMissing(view, 3, 3, 1);
        assertThat(sum(view)).isEqualTo(7);

        // CT-05 / CT-06
        JsonNode onlySefaz = row(view, onlySefazMissing);
        assertThat(onlySefaz.at("/channels/SEFAZ/status").asText()).isEqualTo("NOT_CONFIGURED");
        assertThat(onlySefaz.at("/channels/ADN/status").asText()).isEqualTo("FORA_DO_PLANO");
        assertThat(onlySefaz.get("status").asText()).isEqualTo("EM_DIA");
        assertThat(ids(ok(get(BASE + "/capture-panel?missingCertificate=true&canal=ADN"), admin))).containsExactly(adnMissing);
        assertThat(total(ok(get(BASE + "/capture-panel?missingCertificate=true&canal=ADN&busca=sem adn"), admin))).isZero();
        assertThat(ids(ok(get(BASE + "/capture-panel?missingCertificate=true&canal=SEFAZ"), admin)))
                .containsExactlyInAnyOrder(onlySefazMissing, noChannel, adnMissing);

        // CT-03 / CA-04: expired is an error with the date, never "without a certificate"
        for (String company : expired) {
            JsonNode expiredRow = row(view, company);
            for (String channel : List.of("SEFAZ", "ADN")) {
                assertThat(expiredRow.at("/channels/" + channel + "/status").asText()).isEqualTo("COM_ERRO");
                assertThat(expiredRow.at("/channels/" + channel + "/failureCode").asText()).isEqualTo("CERT_EXPIRED");
                assertThat(expiredRow.at("/channels/" + channel + "/failureMessage").asText())
                        .isEqualTo("O certificado A1 venceu em 27/11/2026.");
            }
            assertThat(expiredRow.get("status").asText()).isEqualTo("COM_ERRO");
        }

        // CT-04: "after today" is strict - still the error
        JsonNode today = row(view, endsToday);
        assertThat(today.at("/channels/SEFAZ/status").asText()).isEqualTo("COM_ERRO");
        assertThat(today.at("/channels/SEFAZ/failureCode").asText()).isEqualTo("CERT_EXPIRED");
        assertThat(today.at("/lastFailure/code").asText()).isEqualTo("CERT_EXPIRED");

        // 2026-11-30: no CNPJ (individual) is "not applicable", not an error
        JsonNode withoutCnpj = row(view, noCnpj);
        assertThat(withoutCnpj.at("/channels/SEFAZ/status").asText()).isEqualTo("NOT_APPLICABLE");
        assertThat(withoutCnpj.at("/channels/ADN/status").asText()).isEqualTo("NOT_APPLICABLE");
        assertThat(withoutCnpj.at("/channels/SEFAZ/failureCode").isMissingNode() || withoutCnpj.at("/channels/SEFAZ/failureCode").isNull()).isTrue();
        assertThat(withoutCnpj.get("status").asText()).isNotEqualTo("COM_ERRO");

        // CA-05: SIEG and ADN out of the plan, SEFAZ not configured
        JsonNode none = row(view, noChannel);
        assertThat(none.get("status").asText()).isEqualTo("NOT_CONFIGURED");
        assertThat(none.get("statusReason").asText()).isEqualTo("Nenhum canal configurado: envie o certificado A1");
        assertThat(view.at("/summary/byStatus/NOT_CONFIGURED").asLong()).isEqualTo(1);
        assertThat(ids(ok(get(BASE + "/capture-panel?situacao=NOT_CONFIGURED"), admin))).containsExactly(noChannel);
        assertThat(ids(ok(get(BASE + "/capture-panel?situacao=NOT_CONFIGURED&canal=ADN"), admin))).containsExactly(adnMissing);

        // CA-09: tipo=NFSE does not bring a company whose only problem is the ADN not configured
        assertThat(ids(ok(get(BASE + "/capture-panel?tipo=NFSE"), admin))).doesNotContain(adnMissing, onlySefazMissing, noCnpj);

        // the SIEG channel never becomes NOT_CONFIGURED (CNC-RN-02)
        for (JsonNode companyRow : view.at("/page/content")) {
            assertThat(companyRow.at("/channels/SIEG/status").asText()).isNotEqualTo("NOT_CONFIGURED");
        }
    }

    /** PJ without a valid document is an incomplete registration (never "not applicable"); the API gives the exact texts. */
    @Test
    void companyWithoutAValidCnpjIsAnIncompleteRegistrationNotAnIndividual() throws Exception {
        String firm = firm("Escrit00f3rio Delta", "ACTIVE");
        String full = plan(firm, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION,
                PlanServiceEnum.SEFAZ_INTEGRATION, PlanServiceEnum.NFSE_NATIONAL_INTEGRATION);
        String malformed = companies(firm, full, List.of(digits(9)), List.of("Documento Torto Ltda")).getFirst();
        String individual = companies(firm, full, List.of(digits(11)), List.of("Pessoa Fisica")).getFirst();
        siegUpToDate(List.of(malformed, individual));
        user(firm, "admin.delta", "ADMIN", null);
        JsonNode view = ok(get(BASE + "/capture-panel"), token("admin.delta"));

        JsonNode bad = row(view, malformed);
        for (String channel : List.of("SEFAZ", "ADN")) {
            assertThat(bad.at("/channels/" + channel + "/status").asText()).isEqualTo("INCOMPLETE_REGISTRATION");
            assertThat(bad.at("/channels/" + channel + "/reason").asText()).isEqualTo("Falta o CNPJ no cadastro da empresa");
        }
        assertThat(bad.get("status").asText()).isEqualTo("INCOMPLETE_REGISTRATION");
        JsonNode cpf = row(view, individual);
        assertThat(cpf.at("/channels/SEFAZ/status").asText()).isEqualTo("NOT_APPLICABLE");
        assertThat(cpf.get("status").asText()).isEqualTo("EM_DIA");
    }

    /** The panel applies the real lap of the queue: a 429 whose last success is older than 24 h waits, it is no error. */
    @Test
    void transientSiegFailureWaitsForTheRealLapOfTheQueue() throws Exception {
        String firm = firm("Escrit00f3rio 00c9psilon", "ACTIVE");
        String full = plan(firm, PlanServiceEnum.FISCAL_XML_IMPORT, PlanServiceEnum.SIEG_INTEGRATION);
        List<String> two = companies(firm, full, randomCnpjs(2), names("Fila Lenta", 2));
        siegUpToDate(two);
        String limited = two.get(0);
        Timestamp failedAt = Timestamp.valueOf(NOW.minusMinutes(40));
        jdbc.update("INSERT INTO capture_stage_status (id, company_id, stage, last_outcome, last_outcome_at, last_failure_at,"
                + " last_success_at, failure_code, provider_status, consecutive_failures, deleted, created_by, created_date)"
                + " VALUES (?, ?, 'SIEG_RECEIVED', 'FAILURE', ?, ?, ?, 'SIEG_RATE_LIMITED', '429', 1, 0, 'it', ?)",
                UUID.randomUUID().toString(), limited, failedAt, failedAt, Timestamp.valueOf(NOW.minusHours(40)), Timestamp.valueOf(NOW));
        user(firm, "admin.epsilon", "ADMIN", null);
        String admin = token("admin.epsilon");

        // lap unknown (everybody tried 30 min ago): only the configured 24 h - the last success of 40 h ago is an error
        assertThat(row(ok(get(BASE + "/capture-panel"), admin), limited).at("/channels/SIEG/status").asText()).isEqualTo("COM_ERRO");

        // the oldest attempt of the queue is 35 h old: 3 laps of it cover the 40 h - the company waits
        jdbc.update("UPDATE fiscal_xml_sync_control SET last_attempt_at = ? WHERE company_id = ?",
                Timestamp.valueOf(NOW.minusHours(35)), two.get(1));
        JsonNode waiting = row(ok(get(BASE + "/capture-panel"), admin), limited);
        assertThat(waiting.at("/channels/SIEG/status").asText()).isEqualTo("ATRASADA");
        assertThat(waiting.at("/channels/SIEG/failureCode").isMissingNode() || waiting.at("/channels/SIEG/failureCode").isNull()).isTrue();
    }

    // ================================================================== assertions

    private static void assertSummary(JsonNode view, Map<String, Long> expected, long total) {
        JsonNode byStatus = view.at("/summary/byStatus");
        List<String> keys = new ArrayList<>();
        byStatus.propertyNames().forEach(keys::add);
        assertThat(keys).containsExactlyElementsOf(SITUATIONS);
        for (String situation : SITUATIONS) {
            assertThat(byStatus.get(situation).asLong()).as(situation).isEqualTo(expected.getOrDefault(situation, 0L));
        }
        assertThat(sum(view)).as("CNC-RN-07: byStatus adds up to the scope").isEqualTo(total);
    }

    private static void assertMissing(JsonNode view, long companies, long sefaz, long adn) {
        JsonNode missing = view.at("/summary/missingCertificate");
        assertThat(missing.get("companies").asLong()).as("companies").isEqualTo(companies);
        assertThat(missing.get("sefaz").asLong()).as("sefaz").isEqualTo(sefaz);
        assertThat(missing.get("adn").asLong()).as("adn").isEqualTo(adn);
    }

    private static long sum(JsonNode view) {
        long sum = 0;
        for (JsonNode count : view.at("/summary/byStatus")) {
            sum += count.asLong();
        }
        return sum;
    }

    private static long total(JsonNode view) {
        return view.at("/page/totalElements").asLong();
    }

    private static Set<String> stageCodes(JsonNode detail) {
        Set<String> codes = new HashSet<>();
        detail.get("stages").forEach(stage -> codes.add(stage.get("stage").asText() + ":" + stage.get("failureCode").asText()));
        return codes;
    }

    // ================================================================== data (fictitious)

    private String firm(String name, String status) {
        String id = UUID.randomUUID().toString();
        rawFirm(id, name + " " + prefix, status);
        firms.add(id);
        return id;
    }

    private void rawFirm(String id, String name, String status) {
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', ?)", id, now, name);
        if (status != null) {
            jdbc.update("INSERT INTO firm_subscriptions (id, accounting_firm_id, status, migrated, source, deleted, created_by, created_date)"
                    + " VALUES (?, ?, ?, 0, 'MANUAL', 0, 'it', ?)", UUID.randomUUID().toString(), id, status, now);
        }
    }

    private String plan(String firm, PlanServiceEnum... services) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano Teste', ?)",
                id, Timestamp.valueOf(NOW), firm);
        for (PlanServiceEnum service : services) {
            jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, ?)", id, service.name());
        }
        return id;
    }

    /** Companies in PE with the plan from 01/01/2026 to 31/12/2027 (batched). */
    private List<String> companies(String firm, String plan, List<String> cnpjs, List<String> names) {
        Timestamp now = Timestamp.valueOf(NOW);
        List<String> ids = new ArrayList<>();
        List<Object[]> documents = new ArrayList<>();
        List<Object[]> companies = new ArrayList<>();
        List<Object[]> subscriptions = new ArrayList<>();
        for (int i = 0; i < cnpjs.size(); i++) {
            String id = UUID.randomUUID().toString();
            String document = UUID.randomUUID().toString();
            ids.add(id);
            documents.add(new Object[]{document, now, cnpjs.get(i)});
            companies.add(new Object[]{id, now, firm, document, names.get(i)});
            subscriptions.add(new Object[]{UUID.randomUUID().toString(), now, Date.valueOf(LocalDate.of(2026, 1, 1)),
                    Date.valueOf(LocalDate.of(2027, 12, 31)), id, plan});
        }
        jdbc.batchUpdate("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CNPJ')",
                documents);
        jdbc.batchUpdate("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'it', ?, ?, ?, 1, 'PE')", companies);
        jdbc.batchUpdate("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'it', ?, ?, ?, ?)", subscriptions);
        return ids;
    }

    /** SIEG verified 1 h ago with every note imported, events and NFS-e swept today. */
    private void siegUpToDate(List<String> companies) {
        siegControl(companies, 40, 40);
    }

    /** SIEG verified 1 h ago with 20 received NF-e missing. */
    private void siegPending(List<String> companies) {
        siegControl(companies, 200, 180);
    }

    private void siegControl(List<String> companies, int receivedTotal, int receivedImported) {
        Timestamp now = Timestamp.valueOf(NOW);
        Timestamp attempt = Timestamp.valueOf(NOW.minusMinutes(30));
        Timestamp checked = Timestamp.valueOf(NOW.minusHours(1));
        Date today = Date.valueOf(TODAY);
        List<Object[]> controls = new ArrayList<>();
        List<Object[]> counts = new ArrayList<>();
        for (String company : companies) {
            controls.add(new Object[]{UUID.randomUUID().toString(), company, now, attempt, today, today, today});
            counts.add(new Object[]{UUID.randomUUID().toString(), company, "RECEIVED", receivedTotal, checked, receivedImported, checked, now});
            counts.add(new Object[]{UUID.randomUUID().toString(), company, "ISSUED", 12, checked, 12, checked, now});
        }
        jdbc.batchUpdate("INSERT INTO fiscal_xml_sync_control (id, company_id, deleted, created_by, created_date, last_attempt_at,"
                + " received_events_checked_on, issued_events_checked_on, service_invoices_checked_on)"
                + " VALUES (?, ?, 0, 'it', ?, ?, ?, ?, ?)", controls);
        jdbc.batchUpdate("INSERT INTO capture_period_counts (id, company_id, channel, document_type, side, period_month, window_start,"
                + " window_end, provider_total, provider_counted_at, imported_total, imported_counted_at, created_by, created_date,"
                + " deleted) VALUES (?, ?, 'SIEG', 'NFE', ?, '2026-11', '2026-11-01', '2026-11-28', ?, ?, ?, ?, 'it', ?, 0)", counts);
    }

    /** SIEG refused the firm's API key (401), recorded by the stage - no call to SIEG. */
    private void siegAuthFailure(List<String> companies) {
        for (String company : companies) {
            stage(company, "SIEG_RECEIVED", "SIEG_AUTH");
            jdbc.update("UPDATE capture_stage_status SET provider_status = '401' WHERE company_id = ? AND stage = 'SIEG_RECEIVED'", company);
        }
    }

    /** What SefazDistService / NfseAdnService record without a certificate: ERRO in the control and CERT_MISSING in the stage. */
    private void certMissingRecorded(List<String> companies) {
        Timestamp now = Timestamp.valueOf(NOW);
        Timestamp ran = Timestamp.valueOf(NOW.minusMinutes(40));
        Timestamp ranInJvmZone = JvmTime.timestamp(NOW.minusMinutes(40));
        List<Object[]> sefaz = new ArrayList<>();
        List<Object[]> adn = new ArrayList<>();
        List<Object[]> stages = new ArrayList<>();
        for (String company : companies) {
            sefaz.add(new Object[]{UUID.randomUUID().toString(), company, ranInJvmZone, now});
            adn.add(new Object[]{UUID.randomUUID().toString(), company, ranInJvmZone, now});
            for (String stage : List.of("SEFAZ_DIST", "NFSE_ADN")) {
                stages.add(new Object[]{UUID.randomUUID().toString(), company, stage, ran, ran, now});
            }
        }
        jdbc.batchUpdate("INSERT INTO sefaz_dist_control (id, company_id, ult_nsu, last_run_at, last_status, last_detail, deleted,"
                + " created_by, created_date) VALUES (?, ?, '000000000000000', ?, 'ERRO', 'Sem certificado A1.', 0, 'it', ?)", sefaz);
        jdbc.batchUpdate("INSERT INTO nfse_adn_control (id, company_id, ult_nsu, last_run_at, last_status, last_detail, deleted,"
                + " created_by, created_date) VALUES (?, ?, 0, ?, 'ERRO', 'Sem certificado A1.', 0, 'it', ?)", adn);
        jdbc.batchUpdate("INSERT INTO capture_stage_status (id, company_id, stage, last_outcome, last_outcome_at, last_failure_at,"
                + " failure_code, consecutive_failures, deleted, created_by, created_date) VALUES (?, ?, ?, 'FAILURE', ?, ?,"
                + " 'CERT_MISSING', 12, 0, 'it', ?)", stages);
    }

    /** The next round of SEFAZ and ADN with the certificate: OK in the control, the stage resolved. */
    private void nextRoundOk(String company) {
        Timestamp ran = Timestamp.valueOf(NOW.minusMinutes(5));
        Timestamp ranInJvmZone = JvmTime.timestamp(NOW.minusMinutes(5));
        jdbc.update("UPDATE sefaz_dist_control SET last_run_at = ?, last_status = 'OK' WHERE company_id = ?", ranInJvmZone, company);
        jdbc.update("UPDATE nfse_adn_control SET last_run_at = ?, last_status = 'OK' WHERE company_id = ?", ranInJvmZone, company);
        jdbc.update("UPDATE capture_stage_status SET last_outcome = 'SUCCESS', last_outcome_at = ?, last_success_at = ?,"
                + " consecutive_failures = 0 WHERE company_id = ? AND stage IN ('SEFAZ_DIST', 'NFSE_ADN')", ran, ran, company);
    }

    private void stage(String company, String stage, String code) {
        Timestamp at = Timestamp.valueOf(NOW.minusMinutes(40));
        jdbc.update("DELETE FROM capture_stage_status WHERE company_id = ? AND stage = ?", company, stage);
        jdbc.update("INSERT INTO capture_stage_status (id, company_id, stage, last_outcome, last_outcome_at, last_failure_at, failure_code,"
                + " consecutive_failures, deleted, created_by, created_date) VALUES (?, ?, ?, 'FAILURE', ?, ?, ?, 2, 0, 'it', ?)",
                UUID.randomUUID().toString(), company, stage, at, at, code, Timestamp.valueOf(NOW));
    }

    private void directControl(String table, String company, String status) {
        jdbc.update("DELETE FROM " + table + " WHERE company_id = ?", company);
        jdbc.update("INSERT INTO " + table + " (id, company_id, ult_nsu, last_run_at, last_status, deleted, created_by, created_date)"
                        + " VALUES (?, ?, '0', ?, ?, 0, 'it', ?)", UUID.randomUUID().toString(), company,
                JvmTime.timestamp(NOW.minusMinutes(40)), status, Timestamp.valueOf(NOW));
    }

    private void certificate(String company, LocalDateTime validUntil) {
        jdbc.update("DELETE FROM company_certificates WHERE company_id = ?", company);
        jdbc.update("INSERT INTO company_certificates (id, company_id, file_path, password_encrypted, valid_until, deleted, created_by,"
                        + " created_date) VALUES (?, ?, 'certificados/ficticio.pfx', 'senha-cifrada-ficticia', ?, 0, 'it', ?)",
                UUID.randomUUID().toString(), company, JvmTime.timestamp(validUntil), Timestamp.valueOf(NOW));
    }

    private void setActive(List<String> companies, boolean active) {
        List<Object[]> args = companies.stream().map(id -> new Object[]{active, id}).toList();
        jdbc.batchUpdate("UPDATE companies SET active = ? WHERE id = ?", args);
    }

    private String user(String firm, String login, String profile, String accessProfile) {
        String id = UUID.randomUUID().toString();
        String document = UUID.randomUUID().toString();
        Timestamp now = Timestamp.valueOf(NOW);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CPF')",
                document, now, digits(11));
        String fullLogin = CSADMIN.equals(login) ? login : prefix + login;
        jdbc.update("INSERT INTO users (id, deleted, created_date, created_by, profile, accounting_firm_id, document_id, login,"
                        + " name, email, password) VALUES (?, 0, ?, 'it', ?, ?, ?, ?, ?, ?, ?)",
                id, now, profile, firm, document, fullLogin, "Pessoa " + login + " Fictícia",
                login + "." + prefix + "@exemplo.test", passwordEncoder.encode(PASSWORD));
        if (accessProfile != null) {
            jdbc.update("INSERT INTO user_access_profiles (user_id, access_profile) VALUES (?, ?)", id, accessProfile);
        }
        return id;
    }

    private void portfolio(String user, String company) {
        jdbc.update("INSERT INTO users_companies (user_id, company_id, role, deleted, created_date, created_by)"
                + " VALUES (?, ?, 'MEMBER', 0, ?, 'it')", user, company, Timestamp.valueOf(NOW));
    }

    private void removeFirm(String firm) {
        jdbc.update("DELETE FROM firm_capture_providers WHERE accounting_firm_id = ?", firm);
        List<String> companies = jdbc.queryForList("SELECT id FROM companies WHERE accounting_firm_id = ?", String.class, firm);
        for (String table : List.of("capture_priority_requests", "capture_stage_status", "fiscal_xml_sync_control",
                "sefaz_dist_control", "nfse_adn_control", "company_certificates", "capture_period_counts", "subscriptions",
                "users_companies")) {
            jdbc.batchUpdate("DELETE FROM " + table + " WHERE company_id = ?", companies.stream().map(id -> new Object[]{id}).toList());
        }
        jdbc.update("DELETE FROM capture_priority_requests WHERE accounting_firm_id = ?", firm);
        List<String> plans = jdbc.queryForList("SELECT id FROM plans WHERE accounting_firm_id = ?", String.class, firm);
        for (String plan : plans) {
            jdbc.update("DELETE FROM subscriptions WHERE plan_id = ?", plan);
            jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", plan);
        }
        jdbc.update("DELETE FROM plans WHERE accounting_firm_id = ?", firm);
        List<Map<String, Object>> users = jdbc.queryForList("SELECT id, document_id FROM users WHERE accounting_firm_id = ?", firm);
        for (Map<String, Object> user : users) {
            for (String table : List.of("pendency_alert_items", "pendency_alert_digests", "user_notification_settings",
                    "password_reset_tokens", "user_access_profiles", "users_companies")) {
                jdbc.update("DELETE FROM " + table + " WHERE user_id = ?", user.get("id"));
            }
        }
        List<String> companyDocuments = jdbc.queryForList("SELECT document_id FROM companies WHERE accounting_firm_id = ?", String.class, firm);
        jdbc.update("DELETE FROM companies WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM users WHERE accounting_firm_id = ?", firm);
        jdbc.batchUpdate("DELETE FROM documents WHERE id = ?", companyDocuments.stream().map(id -> new Object[]{id}).toList());
        for (Map<String, Object> user : users) {
            jdbc.update("DELETE FROM documents WHERE id = ?", user.get("document_id"));
        }
        jdbc.update("DELETE FROM firm_subscription_events WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM firm_subscriptions WHERE accounting_firm_id = ?", firm);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
    }

    private static List<String> randomCnpjs(int count) {
        List<String> cnpjs = new ArrayList<>();
        while (cnpjs.size() < count) {
            String root = digits(8);
            if (!root.equals(HEAD_OFFICE_ROOT)) {
                cnpjs.add(cnpj(root, "0001"));
            }
        }
        return cnpjs;
    }

    private static List<String> names(String base, int count) {
        List<String> names = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            names.add(base + " " + i);
        }
        return names;
    }

    /** A fictitious CNPJ with valid check digits: 8-digit root + establishment. */
    static String cnpj(String root, String establishment) {
        String base = root + establishment;
        int[] w1 = {5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2};
        int[] w2 = {6, 5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2};
        int d1 = check(base, w1);
        int d2 = check(base + d1, w2);
        return base + d1 + d2;
    }

    private static int check(String digits, int[] weights) {
        int sum = 0;
        for (int i = 0; i < weights.length; i++) {
            sum += (digits.charAt(i) - '0') * weights[i];
        }
        int rest = sum % 11;
        return rest < 2 ? 0 : 11 - rest;
    }

    private static String digits(int length) {
        StringBuilder value = new StringBuilder();
        for (int i = 0; i < length; i++) {
            value.append(RANDOM.nextInt(10));
        }
        return value.toString();
    }

    // ================================================================== HTTP helpers

    private String token(String login) throws Exception {
        String full = CSADMIN.equals(login) ? login : prefix + login;
        String auth = Base64.getEncoder().encodeToString((full + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        MvcResult result = mvc.perform(post(BASE + "/auth").contentType(MediaType.APPLICATION_JSON).content("{\"auth\":\"" + auth + "\"}"))
                .andReturn();
        assertThat(result.getResponse().getStatus()).as("login " + login).isEqualTo(200);
        return json.readTree(result.getResponse().getContentAsString()).get("token").asText();
    }

    private static MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder request, String token) {
        return request.header("Authorization", "Bearer " + token);
    }

    private MvcResult call(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn();
    }

    private JsonNode ok(MockHttpServletRequestBuilder request, String token) throws Exception {
        MvcResult result = call(auth(request, token));
        assertThat(status(result)).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private String code(MvcResult result) throws Exception {
        JsonNode body = json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return body.has("code") ? body.get("code").asText() : null;
    }

    private static int status(MvcResult result) {
        return result.getResponse().getStatus();
    }

    private static List<String> ids(JsonNode panel) {
        List<String> ids = new ArrayList<>();
        panel.at("/page/content").forEach(row -> ids.add(row.get("companyId").asText()));
        return ids;
    }

    private static JsonNode row(JsonNode panel, String companyId) {
        for (JsonNode row : panel.at("/page/content")) {
            if (row.get("companyId").asText().equals(companyId)) {
                return row;
            }
        }
        throw new AssertionError("company " + companyId + " not in the page");
    }
}
