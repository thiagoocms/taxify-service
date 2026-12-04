package br.com.cshub.taxify.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.annotation.AliasFor;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The one {@code @SpringBootTest} of the suite: {@link IntegrationTest} (tag {@value IntegrationTest#TAG}, only with
 * {@code DB_HOST=localhost}), MockMvc available, and the same properties for every class: every scheduler that writes
 * to the database or talks to the outside world (SIEG, SEFAZ, ADN, e-Fisco, SES, Acessórias, billing) off, and the XML
 * files under {@code target/}.
 *
 * <p>Spring caches one context per distinct configuration. Classes that use only this annotation (no nested
 * {@code @TestConfiguration}, no {@code @MockitoBean}, no {@code @TestPropertySource}) share one context per
 * {@link #webEnvironment()}: it starts once for all of them instead of once per class. A class that needs its own
 * switches declares only the difference with {@code @TestPropertySource(properties = ...)} (it wins over the common
 * ones) and gets its own context - keep those differences as few as the test allows.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@IntegrationTest
@SpringBootTest(properties = {
        // no scheduler talks to the outside world (SIEG, SEFAZ, ADN, e-Fisco, SES) or changes data while the context
        // is up; a test that needs one turns it on with @TestPropertySource
        "fiscal-xml.sync.enabled=false", "fiscal-xml.rectification.enabled=false", "fiscal-xml.purge.enabled=false",
        "sefaz.dist.enabled=false", "taxify.sefaz-cte.enabled=false", "nfse.adn.enabled=false", "audit.enabled=false", "pendencies.enabled=false",
        "acessorias.sync-enabled=false", "billing.sync-enabled=false", "efisco.sync.enabled=false",
        "efisco.certidao.enabled=false",
        "taxify.saas.purge-enabled=false", "taxify.saas.trial-notice-enabled=false", "taxify.saas.access-enabled=false",
        "taxify.pendency-alerts.enabled=false", "taxify.password.reset-purge-enabled=false",
        "taxify.capture-priority.purge-enabled=false", "taxify.sieg-nsu.parallel-check.enabled=false",
        "taxify.assessment-summary.maintenance-enabled=false", "taxify.state-portal.maintenance-enabled=false",
        // the XML files written by the tests stay inside target/
        "fiscal-xml.sync.storage-path=target/qa-fiscal-xml"
})
@AutoConfigureMockMvc
public @interface TaxifySpringBootTest {

    /** {@link SpringBootTest#webEnvironment()}: {@code RANDOM_PORT} for the tests that go through real HTTP. */
    @AliasFor(annotation = SpringBootTest.class, attribute = "webEnvironment")
    WebEnvironment webEnvironment() default WebEnvironment.MOCK;
}
