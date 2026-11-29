package br.com.cshub.taxify.service.feature;

import br.com.cshub.taxify.common.PlatformAdminService;
import br.com.cshub.taxify.config.FeatureFlagsProperties;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Section 9 of the spec (CT-13): the startup log with the mode, the number of owners (never the logins) and the
 * interval; {@code platform.owner.disabled} with an empty owner list; no refresh with the module off.
 */
class FeatureFlagRefreshSchedulerTest {

    private final FeatureFlagsProperties properties = new FeatureFlagsProperties();
    private final FeatureService featureService = mock(FeatureService.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final List<Logger> loggers = List.of((Logger) LoggerFactory.getLogger(FeatureFlagRefreshScheduler.class),
            (Logger) LoggerFactory.getLogger(PlatformAdminService.class));

    @BeforeEach
    void setUp() {
        logs.start();
        loggers.forEach(logger -> logger.addAppender(logs));
    }

    @AfterEach
    void tearDown() {
        loggers.forEach(logger -> logger.detachAppender(logs));
    }

    private List<String> messages() {
        return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void theModuleOffLogsTheModeAndReadsNothing() {
        PlatformAdminService noOwner = new PlatformAdminService(List.of("csadmin"), List.of(), "", null);
        FeatureFlagRefreshScheduler scheduler = new FeatureFlagRefreshScheduler(featureService, properties, noOwner);
        scheduler.onStartup();
        scheduler.tick();
        verify(featureService, never()).refresh();
        assertThat(messages()).contains("feature.flags.mode enabled=false owners=0 refreshSeconds=15");
        assertThat(messages()).anyMatch(m -> m.startsWith("platform.owner.disabled"));
    }

    @Test
    void theModuleOnRefreshesAtStartupAndAtEachTick() {
        properties.setEnabled(true);
        properties.setRefreshSeconds(2);
        PlatformAdminService withOwner = new PlatformAdminService(List.of("tony"), List.of("tony"), "", null);
        FeatureFlagRefreshScheduler scheduler = new FeatureFlagRefreshScheduler(featureService, properties, withOwner);
        scheduler.onStartup();
        scheduler.tick();
        verify(featureService, times(2)).refresh();
        assertThat(messages()).contains("feature.flags.mode enabled=true owners=1 refreshSeconds=5");
        assertThat(messages()).noneMatch(m -> m.contains("tony"));
    }
}
