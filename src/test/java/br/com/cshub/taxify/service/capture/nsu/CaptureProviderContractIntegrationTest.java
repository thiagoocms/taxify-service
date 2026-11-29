package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.dto.capture.NsuDTOs;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The platform's capture-mode contract (spec captura SIEG por NSU, section 6) on the local MySQL: the environment
 * fields ({@code nsuEnabledInEnvironment}, {@code parallelDays}), NSU direct by {@code parallel=false} (stored with a
 * null {@code parallel_until} and kept on a re-save), the unchanged behaviour without the field and the 404 of a firm
 * that does not exist on the GET as on the PUT. Fictitious firm, deleted at the end.
 */
@TaxifySpringBootTest
// N2-RN-17: the NSU is only turned on for a new firm with CERT_ENCRYPTION_KEY (fictitious here)
@TestPropertySource(properties = {"taxify.secrets.key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=", "taxify.integration-key.backfill-on-startup=false"})
class CaptureProviderContractIntegrationTest {

    @Autowired
    private NsuPanelService service;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private Clock clock;

    private String firm;

    @BeforeEach
    void setUp() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        firm = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', ?)", firm,
                Timestamp.valueOf(LocalDateTime.now(clock)), "Escritorio Modo Captura " + firm.substring(0, 8));
        // N2-RN-18: the NSU only goes on with a SIEG key (fictitious, one per firm)
        jdbc.update("INSERT INTO firm_integrations (id, accounting_firm_id, type, api_key, deleted, created_date, created_by)"
                + " VALUES (?, ?, 'SIEG', ?, 0, NOW(), 'it')", UUID.randomUUID().toString(), firm, "chave-ficticia-" + firm);
    }

    @AfterEach
    void tearDown() {
        if (firm != null) {
            jdbc.update("DELETE FROM firm_capture_providers WHERE accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM firm_integrations WHERE accounting_firm_id = ?", firm);
            jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
        }
    }

    private UUID firmId() {
        return UUID.fromString(firm);
    }

    private NsuDTOs.CaptureProvider put(String mode, LocalDate parallelUntil, Boolean parallel) {
        return service.configure(firmId(), new NsuDTOs.CaptureProviderRequest(null, mode, parallelUntil, parallel), "it");
    }

    @Test
    void theGetOfAFirmWithNoRowBringsTheEnvironment() {
        NsuDTOs.CaptureProvider provider = service.providerOf(firmId());
        assertThat(provider.mode()).isEqualTo("PERIOD");
        assertThat(provider.effectiveMode()).isEqualTo("PERIOD");
        assertThat(provider.nsuEnabledInEnvironment()).isFalse(); // the shared test context keeps TAXIFY_SIEG_NSU_ENABLED off
        assertThat(provider.parallelDays()).isEqualTo(30);
        JsonNode body = json.valueToTree(provider);
        assertThat(body.has("nsuEnabledInEnvironment")).isTrue();
        assertThat(body.get("parallelDays").asInt()).isEqualTo(30);
    }

    @Test
    void theGetAndThePutOfAFirmThatDoesNotExistAnswer404() {
        UUID unknown = UUID.randomUUID();
        assertThatThrownBy(() -> service.providerOf(unknown)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.configure(unknown, new NsuDTOs.CaptureProviderRequest(null, "NSU", null, null), "it"))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.configure(unknown, new NsuDTOs.CaptureProviderRequest(null, "NSU", null, false), "it"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void withoutTheFieldTheNsuStartsWithTheDefaultParallel() {
        LocalDate today = LocalDate.now(clock);
        NsuDTOs.CaptureProvider provider = put("NSU", null, null);
        assertThat(provider.enabled()).isTrue();
        assertThat(provider.validFrom()).isEqualTo(today);
        assertThat(provider.parallelUntil()).isEqualTo(today.plusDays(30));
        assertThat(put("NSU", null, true).parallelUntil()).as("true = as without the field").isEqualTo(today.plusDays(30));
    }

    @Test
    void parallelFalseIsNsuDirectAndASaveAgainKeepsItDirect() {
        LocalDate today = LocalDate.now(clock);
        NsuDTOs.CaptureProvider direct = put("NSU", null, false);
        assertThat(direct.mode()).isEqualTo("NSU");
        assertThat(direct.enabled()).isTrue();
        assertThat(direct.validFrom()).isEqualTo(today);
        assertThat(direct.parallelUntil()).isNull();
        assertThat(jdbc.queryForObject("SELECT parallel_until FROM firm_capture_providers WHERE accounting_firm_id = ?",
                LocalDate.class, firm)).isNull();
        assertThat(service.providerOf(firmId()).parallelUntil()).isNull();

        // a re-save without the field does not start a parallel
        assertThat(put("NSU", null, null).parallelUntil()).isNull();
        // and back to PERIOD, then NSU without the field: a fresh start with the default parallel
        assertThat(put("PERIOD", null, false).enabled()).as("parallel is ignored with PERIOD").isFalse();
        assertThat(put("NSU", null, null).parallelUntil()).isEqualTo(today.plusDays(30));
    }

    @Test
    void parallelFalseTurnsAParallelInProgressIntoNsuDirect() {
        LocalDate today = LocalDate.now(clock);
        put("NSU", today.plusDays(10), null);
        NsuDTOs.CaptureProvider direct = put("NSU", null, false);
        assertThat(direct.parallelUntil()).isNull();
        assertThat(direct.validFrom()).as("still on since the first day").isEqualTo(today);
    }

    @Test
    void parallelFalseWithAParallelUntilIsRefused() {
        LocalDate today = LocalDate.now(clock);
        assertThatThrownBy(() -> put("NSU", today.plusDays(5), false)).isInstanceOfSatisfying(BadRequestException.class,
                error -> {
                    assertThat(error.getCode()).isEqualTo("error.capture.filter.invalid");
                    assertThat(error.getExtras()).containsEntry("invalidField", "parallel");
                });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM firm_capture_providers WHERE accounting_firm_id = ?", Integer.class,
                firm)).isZero();
    }

    @Test
    void yesterdayStillWorksAsBefore() {
        LocalDate yesterday = LocalDate.now(clock).minusDays(1);
        NsuDTOs.CaptureProvider provider = put("NSU", yesterday, null);
        assertThat(provider.parallelUntil()).isEqualTo(yesterday);
    }
}
