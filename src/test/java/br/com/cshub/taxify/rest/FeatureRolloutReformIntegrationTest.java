package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.config.FeatureFlagsProperties;
import br.com.cshub.taxify.config.IbsCbsSimulationProperties;
import br.com.cshub.taxify.config.StockSurveyProperties;
import br.com.cshub.taxify.domain.feature.FeatureKeys;
import br.com.cshub.taxify.service.feature.FeatureService;
import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.service.reform.StockSurveyScheduler;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

import static br.com.cshub.taxify.rest.ReformItSupport.BASE;
import static br.com.cshub.taxify.rest.ReformItSupport.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The calculator and the stock credit migrated to the features (spec 2026-11-29-rollout-funcionalidades-mvp, B-ROM-05;
 * ROM-RN-07, ROM-RN-09; CA-02, CA-08, CT-08, CT-09): the routes answer 404 with their own codes for a firm outside the
 * audience, {@code GET /reform/features} follows the user's evaluation, and the 06:15 routine calculates only the
 * firms of the audience the {@code RoutineGate} lets through. With the module off nothing changes (the ceilings).
 */
@TaxifySpringBootTest
@Import(FeatureFlagsItConfig.class)
@TestPropertySource(properties = {FeatureFlagsItConfig.PROPERTY_ADMINS, FeatureFlagsItConfig.PROPERTY_OWNERS,
        FeatureFlagsItConfig.PROPERTY_FIRM})
class FeatureRolloutReformIntegrationTest {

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
    @Autowired
    private StockSurveyScheduler scheduler;
    @Autowired
    private MutableClock clock;

    private ReformItSupport it;
    private String firmA;
    private String firmB;
    private String firmC;
    private String adminA;
    private String adminC;
    private String companyHub;
    private String companyA;
    private String companyB;
    private String companyC;

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, FeatureFlagsItConfig.NOW, "itromr");
        it.assumeLocalDatabase();
        clock.set(FeatureFlagsItConfig.NOW);
        FeatureFlagsItConfig.resetCatalog(jdbc);
        jdbc.update("DELETE FROM routine_runs WHERE routine = ?", StockSurveyScheduler.ROUTINE);
        it.removeFirm(FeatureFlagsItConfig.PLATFORM_FIRM);
        it.rawFirm(FeatureFlagsItConfig.PLATFORM_FIRM, "CS Hub (teste)", null);
        it.user(FeatureFlagsItConfig.PLATFORM_FIRM, FeatureFlagsItConfig.OWNER, "ADMIN", null);
        firmA = it.firm("Contábil Exemplo A", "ACTIVE");
        firmB = it.firm("Contábil Exemplo B", "BLOCKED");
        firmC = it.firm("Contábil Exemplo C", "ACTIVE");
        it.user(firmA, "admina", "ADMIN", null);
        it.user(firmC, "adminc", "ADMIN", null);
        companyHub = it.company(FeatureFlagsItConfig.PLATFORM_FIRM, "Empresa Exemplo Hub", ReformItSupport.randomCnpj(), "LUCRO_REAL");
        companyA = it.company(firmA, "Empresa Exemplo A", ReformItSupport.randomCnpj(), "LUCRO_REAL");
        companyB = it.company(firmB, "Empresa Exemplo B", ReformItSupport.randomCnpj(), "LUCRO_REAL");
        companyC = it.company(firmC, "Empresa Exemplo C", ReformItSupport.randomCnpj(), "LUCRO_REAL");
        adminA = it.token("admina");
        adminC = it.token("adminc");
    }

    @AfterEach
    void tearDown() {
        flagsProperties.setEnabled(false);
        simulationProperties.setEnabled(false);
        stockProperties.setEnabled(false);
        jdbc.update("DELETE FROM routine_runs WHERE routine = ?", StockSurveyScheduler.ROUTINE);
        FeatureFlagsItConfig.resetCatalog(jdbc);
        it.removeAll();
        it.removeFirm(FeatureFlagsItConfig.PLATFORM_FIRM);
    }

    /** CA-02: PILOT [A] with the ceiling on - A reaches the calculator, C gets 404 error.reform.simulation.disabled. */
    @Test
    void theCalculatorFollowsTheFeatureForTheUsersFirm() throws Exception {
        simulationProperties.setEnabled(true);
        // module off: the ceiling alone, as before
        assertThat(reformFeatures(adminC).get("ibsCbsSimulation").get("enabled").asBoolean()).isTrue();
        assertThat(simulate(adminC)).isNotEqualTo(404);

        flagsProperties.setEnabled(true);
        pilot(FeatureKeys.IBS_CBS_CALCULATOR, firmA);
        assertThat(reformFeatures(adminA).get("ibsCbsSimulation").get("enabled").asBoolean()).isTrue();
        assertThat(reformFeatures(adminC).get("ibsCbsSimulation").get("enabled").asBoolean()).isFalse();
        assertThat(simulate(adminA)).isNotEqualTo(404);
        MvcResult refused = it.call(simulationRequest(), adminC);
        assertThat(status(refused)).isEqualTo(404);
        assertThat(it.code(refused)).isEqualTo("error.reform.simulation.disabled");

        // the kill switch: A loses it too
        jdbc.update("UPDATE feature_flags SET kill_switch = 1 WHERE flag_key = ?", FeatureKeys.IBS_CBS_CALCULATOR);
        moveRevision();
        assertThat(simulate(adminA)).isEqualTo(404);
    }

    /** ROM-RN-07: the stock credit routes for a firm outside the audience - 404 error.reform.stock.disabled. */
    @Test
    void theStockCreditRoutesFollowTheFeature() throws Exception {
        stockProperties.setEnabled(true);
        flagsProperties.setEnabled(true);
        pilot(FeatureKeys.STOCK_CREDIT, firmA);
        assertThat(status(it.call(get(BASE + "/reform/stock-credit").param("year", "2026"), adminA))).isEqualTo(200);
        MvcResult refused = it.call(get(BASE + "/reform/stock-credit").param("year", "2026"), adminC);
        assertThat(status(refused)).isEqualTo(404);
        assertThat(it.code(refused)).isEqualTo("error.reform.stock.disabled");
        assertThat(reformFeatures(adminA).get("stockCredit").get("enabled").asBoolean()).isTrue();
        assertThat(reformFeatures(adminC).get("stockCredit").get("enabled").asBoolean()).isFalse();
    }

    /** CA-08, CT-09: PILOT [A, B] with B blocked - the routine calculates only A (the gate comes before the flag). */
    @Test
    void theRoutineCalculatesOnlyTheFirmsOfTheAudienceTheGateLetsThrough() {
        stockProperties.setEnabled(true);
        flagsProperties.setEnabled(true);
        pilot(FeatureKeys.STOCK_CREDIT, firmA, firmB);

        assertThat(scheduler.runOnce()).isPresent();
        assertThat(surveys(companyA)).isEqualTo(1);
        assertThat(surveys(companyHub)).as("the platform firm is in every pilot").isEqualTo(1);
        assertThat(surveys(companyB)).as("blocked: the gate cuts it").isZero();
        assertThat(surveys(companyC)).as("outside the list").isZero();
    }

    /** CT-08: INTERNAL in system context - only the platform firm's companies. Module off - everyone, as before. */
    @Test
    void internalInTheRoutineIsThePlatformFirmOnlyAndTheModuleOffIsEveryone() {
        stockProperties.setEnabled(true);
        flagsProperties.setEnabled(true);
        stage(FeatureKeys.STOCK_CREDIT, "INTERNAL");
        assertThat(scheduler.runOnce()).isPresent();
        assertThat(surveys(companyHub)).isEqualTo(1);
        assertThat(surveys(companyA) + surveys(companyC)).isZero();

        jdbc.update("DELETE FROM routine_runs WHERE routine = ?", StockSurveyScheduler.ROUTINE);
        flagsProperties.setEnabled(false);
        assertThat(scheduler.runOnce()).isPresent();
        assertThat(surveys(companyA)).isEqualTo(1);
        assertThat(surveys(companyC)).isEqualTo(1);
        assertThat(surveys(companyB)).as("blocked, as before").isZero();
    }

    // ------------------------------------------------------------------ helpers

    private JsonNode reformFeatures(String token) throws Exception {
        return it.ok(get(BASE + "/reform/features"), token);
    }

    private MockHttpServletRequestBuilder simulationRequest() {
        return post(BASE + "/reform/ibs-cbs-simulations").contentType(MediaType.APPLICATION_JSON).content("{}");
    }

    private int simulate(String token) throws Exception {
        return status(it.call(simulationRequest(), token));
    }

    private void pilot(String key, String... firms) {
        stage(key, "PILOT");
        for (String firm : firms) {
            jdbc.update("INSERT INTO feature_flag_firms (id, feature_flag_id, accounting_firm_id, created_by, created_date)"
                            + " SELECT ?, id, ?, 'it', ? FROM feature_flags WHERE flag_key = ?", UUID.randomUUID().toString(), firm,
                    Timestamp.valueOf(FeatureFlagsItConfig.NOW), key);
        }
        moveRevision();
    }

    private void stage(String key, String stage) {
        jdbc.update("UPDATE feature_flags SET stage = ? WHERE flag_key = ?", stage, key);
        moveRevision();
    }

    private void moveRevision() {
        jdbc.update("UPDATE feature_flag_revision SET revision = revision + 1 WHERE id = 1");
        assertThat(featureService.refresh()).isTrue();
    }

    private int surveys(String company) {
        List<Integer> count = jdbc.queryForList("SELECT COUNT(*) FROM stock_credit_surveys WHERE company_id = ?", Integer.class, company);
        return count.getFirst();
    }
}
