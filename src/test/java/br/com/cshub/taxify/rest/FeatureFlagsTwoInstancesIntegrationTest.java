package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.common.PlatformAdminService;
import br.com.cshub.taxify.config.FeatureFlagsProperties;
import br.com.cshub.taxify.config.IbsCbsSimulationProperties;
import br.com.cshub.taxify.domain.feature.FeatureContext;
import br.com.cshub.taxify.domain.feature.FeatureKeys;
import br.com.cshub.taxify.service.feature.FeatureCatalog;
import br.com.cshub.taxify.service.feature.FeatureContextResolver;
import br.com.cshub.taxify.service.feature.FeatureService;
import br.com.cshub.taxify.service.feature.FeatureSnapshotLoader;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Two instances over the same database (spec 2026-11-29-rollout-funcionalidades-mvp, ROM-RN-08, B-ROM-06; CA-06,
 * CT-14, CT-15): instance 1 is the application's {@link FeatureService} (it reloads right after its own change);
 * instance 2 is a second {@link FeatureService} on the same repositories, as the other container would be. Instance 2
 * keeps its photo until its next refresh - one query, the revision - and then applies the change without a restart:
 * with refreshes every 15 s, a change counts on both within 30 s.
 */
@TaxifySpringBootTest
@Import(FeatureFlagsItConfig.class)
@TestPropertySource(properties = {FeatureFlagsItConfig.PROPERTY_ADMINS, FeatureFlagsItConfig.PROPERTY_OWNERS,
        FeatureFlagsItConfig.PROPERTY_FIRM})
class FeatureFlagsTwoInstancesIntegrationTest {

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
    private FeatureService instance1;
    @Autowired
    private FeatureCatalog catalog;
    @Autowired
    private FeatureSnapshotLoader loader;
    @Autowired
    private FeatureContextResolver resolver;
    @Autowired
    private PlatformAdminService platformAdminService;

    private ReformItSupport it;
    private FeatureService instance2;
    private String firmA;
    private String owner;
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

    @BeforeEach
    void setUp() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, FeatureFlagsItConfig.NOW, "itrom2");
        it.assumeLocalDatabase();
        FeatureFlagsItConfig.resetCatalog(jdbc);
        it.removeFirm(FeatureFlagsItConfig.PLATFORM_FIRM);
        it.rawFirm(FeatureFlagsItConfig.PLATFORM_FIRM, "CS Hub (teste)", null);
        it.user(FeatureFlagsItConfig.PLATFORM_FIRM, FeatureFlagsItConfig.OWNER, "ADMIN", null);
        firmA = it.firm("Contábil Exemplo A", "ACTIVE");
        owner = it.token(FeatureFlagsItConfig.OWNER);
        flagsProperties.setEnabled(true);
        simulationProperties.setEnabled(true);
        instance2 = new FeatureService(flagsProperties, catalog, loader, resolver, platformAdminService);
        logs.list.clear();
        logs.start();
        rootLogger.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        rootLogger.detachAppender(logs);
        flagsProperties.setEnabled(false);
        simulationProperties.setEnabled(false);
        FeatureFlagsItConfig.resetCatalog(jdbc);
        it.removeAll();
        it.removeFirm(FeatureFlagsItConfig.PLATFORM_FIRM);
    }

    /** CA-06, CT-14: the owner's kill switch on instance 1 counts on instance 2 at its next refresh, without a restart. */
    @Test
    void aChangeOnOneInstanceReachesTheOtherAtItsNextRefresh() throws Exception {
        FeatureContext userA = FeatureContext.user(UUID.randomUUID(), UUID.fromString(firmA), false);
        change(FeatureKeys.IBS_CBS_CALCULATOR, "stage", Map.of("stage", "PILOT"), 0);
        change(FeatureKeys.IBS_CBS_CALCULATOR, "firms", Map.of("firmIds", List.of(firmA)), 1);
        assertThat(instance2.refresh()).isTrue();
        assertThat(instance1.isEnabled(FeatureKeys.IBS_CBS_CALCULATOR, userA)).isTrue();
        assertThat(instance2.isEnabled(FeatureKeys.IBS_CBS_CALCULATOR, userA)).isTrue();
        long before = instance2.revision();

        change(FeatureKeys.IBS_CBS_CALCULATOR, "kill-switch", Map.of("active", true), 2);

        // instance 1 reloaded after its own commit; instance 2 still on its photo until it reads the revision
        assertThat(instance1.isEnabled(FeatureKeys.IBS_CBS_CALCULATOR, userA)).isFalse();
        assertThat(instance1.revision()).isEqualTo(before + 1);
        assertThat(instance2.isEnabled(FeatureKeys.IBS_CBS_CALCULATOR, userA)).isTrue();
        assertThat(instance2.refresh()).isTrue();
        assertThat(instance2.revision()).isEqualTo(before + 1);
        assertThat(instance2.isEnabled(FeatureKeys.IBS_CBS_CALCULATOR, userA)).isFalse();
        // nothing moved since: the next refresh reads the counter and keeps the photo
        assertThat(instance2.refresh()).isFalse();
        assertThat(messages()).anyMatch(m -> m.startsWith("feature.flags.reloaded revision=" + (before + 1) + " flags=4 firms=1"));
    }

    /** ROM-RN-08 / section 8: the refresh interval is at least 5 s; the default 15 s gives 30 s for two instances. */
    @Test
    void theRefreshIntervalIsTheConfiguredOne() {
        assertThat(flagsProperties.getRefreshSeconds()).isEqualTo(15);
        assertThat(2 * flagsProperties.effectiveRefreshSeconds()).isEqualTo(30);
    }

    private void change(String key, String route, Map<String, Object> fields, long version) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>(fields);
        body.put("reason", "Teste de duas instâncias fictícias");
        body.put("version", version);
        it.ok(put(ReformItSupport.BASE + "/platform/features/" + key + "/" + route)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)), owner);
    }

    private List<String> messages() {
        return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }
}
