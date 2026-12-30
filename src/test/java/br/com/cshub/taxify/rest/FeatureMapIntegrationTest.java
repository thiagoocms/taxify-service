package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.FeatureFlagsProperties;
import br.com.cshub.taxify.config.IbsCbsSimulationProperties;
import br.com.cshub.taxify.config.StockSurveyProperties;
import br.com.cshub.taxify.domain.feature.FeatureKeys;
import br.com.cshub.taxify.service.feature.FeatureService;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.util.UUID;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static br.com.cshub.taxify.rest.ReformItSupport.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * {@code GET /features/me} (spec 2026-11-29-rollout-funcionalidades-mvp, ROM-RN-05, ROM-RN-06, ROM-RN-12; CA-01, CA-02,
 * CA-13, CT-01 to CT-04) end to end on the local MySQL: module off = the ceilings (as before), module on = the stage and
 * the list of the instance's photo, with the user's own firm. Fictitious firms and users, removed after each test; the
 * catalog is put back as the seed left it.
 */
@TaxifySpringBootTest
@Import(FeatureFlagsItConfig.class)
@TestPropertySource(properties = {FeatureFlagsItConfig.PROPERTY_ADMINS, FeatureFlagsItConfig.PROPERTY_OWNERS,
        FeatureFlagsItConfig.PROPERTY_FIRM})
class FeatureMapIntegrationTest {

    static final String ME = BASE + "/features/me";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private FeatureFlagsProperties flagsProperties;
    @Autowired
    private IbsCbsSimulationProperties simulationProperties;
    @Autowired
    private StockSurveyProperties stockProperties;
    @Autowired
    private FeatureService featureService;

    private ReformItSupport it;
    private String firmA;
    private String owner;
    private String csHubEmployee;
    private String userA;
    private String userB;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, FeatureFlagsItConfig.NOW, "itrom");
        it.assumeLocalDatabase();
        FeatureFlagsItConfig.resetCatalog(jdbc);
        it.removeFirm(FeatureFlagsItConfig.PLATFORM_FIRM);
        it.rawFirm(FeatureFlagsItConfig.PLATFORM_FIRM, "CS Hub (teste)", null);
        it.user(FeatureFlagsItConfig.PLATFORM_FIRM, FeatureFlagsItConfig.OWNER, "ADMIN", null);
        it.user(FeatureFlagsItConfig.PLATFORM_FIRM, "employee", "EMPLOYEE", null);
        firmA = it.firm("Contábil Exemplo A", "ACTIVE");
        String firmB = it.firm("Contábil Exemplo B", "ACTIVE");
        it.user(firmA, "usera", "ADMIN", null);
        it.user(firmB, "userb", "USER", null);
        owner = it.token(FeatureFlagsItConfig.OWNER);
        csHubEmployee = it.token("employee");
        userA = it.token("usera");
        userB = it.token("userb");
    }

    @AfterEach
    void tearDown() {
        flagsProperties.setEnabled(false);
        simulationProperties.setEnabled(false);
        stockProperties.setEnabled(false);
        FeatureFlagsItConfig.resetCatalog(jdbc);
        it.removeAll();
        it.removeFirm(FeatureFlagsItConfig.PLATFORM_FIRM);
    }

    private JsonNode features(String token) throws Exception {
        MvcResult result = it.call(get(ME), token);
        assertThat(status(result)).isEqualTo(200);
        assertThat(result.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        JsonNode body = it.body(result);
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("application", "revision", "evaluatedAt", "features");
        assertThat(body.get("features").propertyNames()).containsExactly(FeatureKeys.STATE_PORTAL_COLLECTOR, FeatureKeys.STATE_PORTAL_IMPORT,
                FeatureKeys.MONTH_CLOSING_BOARD, FeatureKeys.MANUAL_RECTIFICATION, FeatureKeys.MENU_CTE,
                FeatureKeys.MENU_NFCE, FeatureKeys.IBS_CBS_CALCULATOR, FeatureKeys.STOCK_CREDIT);
        return body;
    }

    private boolean on(String token, String key) throws Exception {
        return features(token).get("features").get(key).asBoolean();
    }

    /** CA-01, CT-01: module off - the calculator and the stock credit follow the ceiling, the menus come true. */
    @Test
    void withTheModuleOffTheMapIsTheBehaviourOfBefore() throws Exception {
        JsonNode body = features(userB);
        assertThat(body.get("application").asText()).isEqualTo("taxify");
        assertThat(body.get("revision").asLong()).isZero();
        assertThat(body.get("evaluatedAt").asText()).isEqualTo("2026-12-01T09:00:00-03:00");
        assertThat(body.get("features").get(FeatureKeys.MENU_CTE).asBoolean()).isTrue();
        assertThat(body.get("features").get(FeatureKeys.MENU_NFCE).asBoolean()).isTrue();
        assertThat(body.get("features").get(FeatureKeys.IBS_CBS_CALCULATOR).asBoolean()).isFalse();
        assertThat(body.get("features").get(FeatureKeys.STOCK_CREDIT).asBoolean()).isFalse();

        // the ceiling on with the seed's DEVELOPMENT: on for everyone, since only the ceiling counts
        simulationProperties.setEnabled(true);
        stockProperties.setEnabled(true);
        assertThat(on(userB, FeatureKeys.IBS_CBS_CALCULATOR)).isTrue();
        assertThat(on(userB, FeatureKeys.STOCK_CREDIT)).isTrue();
    }

    /** CT-02 to CT-04, CA-02, CA-13: module on - DEVELOPMENT, INTERNAL and PILOT [A] with the user's own firm. */
    @Test
    void withTheModuleOnTheStageAndTheListDecide() throws Exception {
        flagsProperties.setEnabled(true);
        simulationProperties.setEnabled(true);
        assertThat(featureService.refresh()).isTrue();
        assertThat(features(owner).get("revision").asLong()).isEqualTo(featureService.revision()).isPositive();

        // DEVELOPMENT (the seed): only the platform admin
        assertThat(on(owner, FeatureKeys.IBS_CBS_CALCULATOR)).isTrue();
        assertThat(on(csHubEmployee, FeatureKeys.IBS_CBS_CALCULATOR)).isFalse();
        assertThat(on(userA, FeatureKeys.IBS_CBS_CALCULATOR)).isFalse();

        stage(FeatureKeys.IBS_CBS_CALCULATOR, "INTERNAL");
        assertThat(on(csHubEmployee, FeatureKeys.IBS_CBS_CALCULATOR)).isTrue();
        assertThat(on(userA, FeatureKeys.IBS_CBS_CALCULATOR)).isFalse();

        stage(FeatureKeys.IBS_CBS_CALCULATOR, "PILOT");
        jdbc.update("INSERT INTO feature_flag_firms (id, feature_flag_id, accounting_firm_id, created_by, created_date)"
                        + " SELECT ?, id, ?, 'it', ? FROM feature_flags WHERE flag_key = ?", UUID.randomUUID().toString(), firmA,
                Timestamp.valueOf(FeatureFlagsItConfig.NOW), FeatureKeys.IBS_CBS_CALCULATOR);
        moveRevision();
        assertThat(on(userA, FeatureKeys.IBS_CBS_CALCULATOR)).isTrue();
        assertThat(on(csHubEmployee, FeatureKeys.IBS_CBS_CALCULATOR)).isTrue();
        JsonNode b = features(userB);
        assertThat(b.get("features").get(FeatureKeys.IBS_CBS_CALCULATOR).asBoolean()).isFalse();
        // the stock credit's ceiling is still false: off whatever the stage; the menus in GENERAL
        assertThat(b.get("features").get(FeatureKeys.STOCK_CREDIT).asBoolean()).isFalse();
        assertThat(b.get("features").get(FeatureKeys.MENU_CTE).asBoolean()).isTrue();
    }

    @Test
    void anUnknownApplicationIs400() throws Exception {
        MvcResult result = it.call(get(ME).param("application", "portal"), userB);
        assertThat(status(result)).isEqualTo(400);
        assertThat(it.code(result)).isEqualTo("error.feature.application.invalid");
        assertThat(it.body(result).get("message").asText()).isEqualTo("Aplicação desconhecida.");
        assertThat(features(userB).get("application").asText()).isEqualTo("taxify");
        assertThat(status(it.call(get(ME).param("application", "taxify"), userB))).isEqualTo(200);
    }

    @Test
    void anonymousIsRefused() throws Exception {
        assertThat(mvc.perform(get(ME)).andReturn().getResponse().getStatus()).isEqualTo(401);
    }

    private void stage(String key, String stage) {
        jdbc.update("UPDATE feature_flags SET stage = ? WHERE flag_key = ?", stage, key);
        moveRevision();
    }

    private void moveRevision() {
        jdbc.update("UPDATE feature_flag_revision SET revision = revision + 1 WHERE id = 1");
        assertThat(featureService.refresh()).isTrue();
    }
}
