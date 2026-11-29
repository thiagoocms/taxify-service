package br.com.cshub.taxify.service.integration;

import br.com.cshub.taxify.common.DuplicateKeys;
import br.com.cshub.taxify.common.SqlErrors;
import br.com.cshub.taxify.config.IntegrationKeyProperties;
import br.com.cshub.taxify.service.routine.RoutineRunReservation;
import br.com.cshub.taxify.service.routine.RoutineRunReservation.Reservation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * N2-RN-14 and 15: the API keys stored before the encryption (or before the fingerprint) are encrypted and
 * fingerprinted - on startup and once a day ({@code TAXIFY_INTEGRATION_KEY_BACKFILL_CRON}, Recife, one instance per day
 * by {@code routine_runs}). In batches of 100 by id; each row is written by {@code UPDATE ... WHERE id = :id AND
 * api_key = :stored}, so a row changed meanwhile (a new key saved) is left alone and two instances never encrypt the
 * same row twice. Does nothing without CERT_ENCRYPTION_KEY. Logs only counts.
 */
@Component
public class FirmIntegrationKeyBackfill {

    static final String ROUTINE = "firm-integration-encrypt";
    static final int BATCH = 100;
    private static final int STALE_MINUTES = 60;
    private static final Logger log = LoggerFactory.getLogger(FirmIntegrationKeyBackfill.class);

    /** What a run did (counts only). */
    public record Result(int encrypted, int alreadyEncrypted, int fingerprinted, int duplicates, int unreadable) {
        static final Result NONE = new Result(0, 0, 0, 0, 0);
    }

    private final JdbcTemplate jdbc;
    private final IntegrationKeyVault vault;
    private final RoutineRunReservation reservation;
    private final AtomicBoolean running = new AtomicBoolean(false);

    private final IntegrationKeyProperties properties;

    public FirmIntegrationKeyBackfill(JdbcTemplate jdbc, IntegrationKeyVault vault, RoutineRunReservation reservation,
                                      IntegrationKeyProperties properties) {
        this.properties = properties;
        this.jdbc = jdbc;
        this.vault = vault;
        this.reservation = reservation;
    }

    /** On startup (the switch only changes with a restart): the conditional writes make it safe on both instances. */
    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        if (properties.isBackfillOnStartup()) {
            guarded(this::run);
        }
    }

    @Scheduled(cron = "${taxify.integration-key.backfill-cron:0 20 4 * * *}", zone = "America/Recife")
    public void daily() {
        guarded(() -> {
            Optional<Reservation> reserved = reservation.reserve(ROUTINE, STALE_MINUTES);
            if (reserved.isEmpty()) {
                return;
            }
            int processed = 0;
            int failed = 0;
            try {
                Result result = run();
                processed = result.encrypted() + result.fingerprinted();
                failed = result.duplicates() + result.unreadable();
            } finally {
                reservation.finish(reserved.get(), processed, failed);
            }
        });
    }

    private void guarded(Runnable work) {
        if (!vault.fingerprintAvailable() || !running.compareAndSet(false, true)) {
            return;
        }
        try {
            work.run();
        } catch (RuntimeException e) {
            log.warn("integration.key.encrypt.failed error={}", SqlErrors.describe(e));
        } finally {
            running.set(false);
        }
    }

    /** One pass over every stored key. */
    public Result run() {
        if (!vault.fingerprintAvailable()) {
            return Result.NONE;
        }
        long started = System.nanoTime();
        boolean encrypt = vault.encryptionActive();
        int encrypted = 0;
        int alreadyEncrypted = 0;
        int fingerprinted = 0;
        int duplicates = 0;
        int unreadable = 0;
        String after = "";
        while (true) {
            List<Row> rows = jdbc.query("SELECT id, api_key, api_key_fingerprint FROM firm_integrations"
                            + " WHERE id > ? AND api_key IS NOT NULL AND api_key <> '' ORDER BY id LIMIT " + BATCH,
                    (rs, i) -> new Row(rs.getString("id"), rs.getString("api_key"), rs.getString("api_key_fingerprint")), after);
            if (rows.isEmpty()) {
                break;
            }
            for (Row row : rows) {
                boolean sealed = IntegrationKeyVault.isSealed(row.stored());
                if (sealed) {
                    alreadyEncrypted++;
                }
                boolean toSeal = encrypt && !sealed;
                if (!toSeal && row.fingerprint() != null) {
                    continue;
                }
                String plain;
                try {
                    plain = vault.open(row.stored()).strip();
                } catch (IntegrationKeyVault.UnreadableKeyException e) {
                    unreadable++;
                    continue;
                }
                String value = toSeal ? vault.seal(plain) : row.stored();
                try {
                    int updated = jdbc.update("UPDATE firm_integrations SET api_key = ?, api_key_fingerprint = ? WHERE id = ? AND api_key = ?",
                            value, vault.fingerprint(plain), row.id(), row.stored());
                    if (updated == 1) {
                        if (toSeal) {
                            encrypted++;
                        }
                        if (row.fingerprint() == null) {
                            fingerprinted++;
                        }
                    }
                } catch (DataIntegrityViolationException e) {
                    if (!DuplicateKeys.isDuplicateKey(e)) {
                        throw e;
                    }
                    duplicates++; // the same key in another firm (N2-RN-16): left for a decision, never logged
                }
            }
            after = rows.getLast().id();
        }
        long ms = (System.nanoTime() - started) / 1_000_000;
        Result result = new Result(encrypted, alreadyEncrypted, fingerprinted, duplicates, unreadable);
        if (encrypted > 0 || fingerprinted > 0 || duplicates > 0 || unreadable > 0) {
            log.info("integration.key.encrypt encrypted={} alreadyEncrypted={} fingerprinted={} duplicates={} unreadable={} ms={}",
                    encrypted, alreadyEncrypted, fingerprinted, duplicates, unreadable, ms);
        }
        return result;
    }

    private record Row(String id, String stored, String fingerprint) {
    }
}
