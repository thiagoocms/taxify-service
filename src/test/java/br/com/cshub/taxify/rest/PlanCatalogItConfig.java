package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.service.firmaccess.MutableClock;
import br.com.cshub.taxify.support.LocalDatabaseOnly;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import br.com.cshub.taxify.integration.mail.MailMessage;
import br.com.cshub.taxify.integration.mail.MailSender;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The one Spring context of the Taxify plans and contracting integration tests (spec 2026-11-29): the Recife clock at
 * a fixed instant. Imported by every class of the area with the same properties, so they share the context.
 */
@TestConfiguration
public class PlanCatalogItConfig {

    static final String PLATFORM_FIRM = "00000000-0000-0000-0000-0000000cc001";
    static final String CSADMIN = "it.cc.csadmin";
    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 10, 0);

    static final String SALES_EMAIL = "vendas@exemplo.test";
    /** The same properties on every class of the area: one shared context. */
    static final String PROPERTY_ADMINS = "taxify.platform.admin-logins=" + CSADMIN;
    static final String PROPERTY_FIRM = "taxify.platform.firm-id=" + PLATFORM_FIRM;
    static final String PROPERTY_SALES = "taxify.billing.platform-sales-email=" + SALES_EMAIL;

    @Bean
    @Primary
    MutableClock planCatalogTestClock() {
        return new MutableClock(NOW);
    }

    /** The e-mails kept in memory: nothing leaves. */
    @Bean
    @Primary
    RecordingMailSender planCatalogMailSender() {
        return new RecordingMailSender();
    }

    static class RecordingMailSender implements MailSender {
        final List<MailMessage> sent = new CopyOnWriteArrayList<>();

        @Override
        public void send(MailMessage message) {
            sent.add(message);
        }

        @Override
        public String from() {
            return "nao-responda@exemplo.test";
        }
    }

    /** Every row of the area's tables: only these tests write them (the catalog is global, not per firm). */
    static void cleanCatalog(JdbcTemplate jdbc) {
        // DELETE without WHERE: never anywhere but a local MySQL (it runs in @AfterEach, even after an aborted assume)
        LocalDatabaseOnly.requireLocal(jdbc);
        jdbc.update("DELETE FROM firm_plan_assignments");
        jdbc.update("DELETE FROM billing_contact_requests");
        jdbc.update("DELETE FROM platform_plan_events");
        jdbc.update("DELETE FROM platform_plan_version_modules");
        jdbc.update("DELETE FROM platform_plan_version_tiers");
        jdbc.update("DELETE FROM platform_plan_versions");
        jdbc.update("DELETE FROM platform_plan_firms");
        jdbc.update("DELETE FROM platform_plans");
    }
}
