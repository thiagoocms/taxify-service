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
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * N2-RN-14 and 15: the API keys stored before the encryption (or before the fingerprint, or by an older image that
 * wrote a new key without one) are encrypted and fingerprinted - on startup and once a day
 * ({@code TAXIFY_INTEGRATION_KEY_BACKFILL_CRON}, Recife, one instance per day by {@code routine_runs}). The fingerprint
 * is worked out again for every key and written when it differs. In batches of 100 by id; each row is written by
 * {@code UPDATE ... WHERE id = :id AND api_key = :stored}, so a row changed meanwhile (a new key saved) is left alone
 * and two instances never encrypt the same row twice. Does nothing without CERT_ENCRYPTION_KEY. Logs only counts.
 *
 * <p>The way back (rollback to an image without the encryption): with {@code TAXIFY_INTEGRATION_KEY_DECRYPT_ON_STARTUP}
 * and the key present, the startup decrypts every {@code enc:v1:} key back to text instead (reserved in
 * {@code routine_runs}, {@code firm-integration-decrypt}), and nothing is encrypted while it is on.
 */
@Component
public class FirmIntegrationKeyBackfill {

    static final String ROUTINE = "firm-integration-encrypt";
    static final String DECRYPT_ROUTINE = "firm-integration-decrypt";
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
    private final IntegrationKeyProperties properties;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public FirmIntegrationKeyBackfill(JdbcTemplate jdbc, IntegrationKeyVault vault, RoutineRunReservation reservation,
                                      IntegrationKeyProperties properties) {
        this.properties = properties;
        this.jdbc = jdbc;
        this.vault = vault;
        this.reservation = reservation;
    }

    /** On startup (the switches only change with a restart): the conditional writes make it safe on both instances. */
    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        if (properties.isDecryptOnStartup()) {
            guarded(() -> reserved(DECRYPT_ROUTINE, () -> {
                int decrypted = decryptAll();
                return new int[]{decrypted, 0};
            }));
        } else if (properties.isBackfillOnStartup()) {
            guarded(this::run);
        }
    }

    @Scheduled(cron = "${taxify.integration-key.backfill-cron:0 20 4 * * *}", zone = "America/Recife")
    public void daily() {
        if (properties.isDecryptOnStartup()) {
            return; // on the way back: nothing is encrypted again
        }
        guarded(() -> reserved(ROUTINE, () -> {
            Result result = run();
            return new int[]{result.encrypted() + result.fingerprinted(), result.duplicates() + result.unreadable()};
        }));
    }

    /** One run of the day per routine across instances: {@code work} answers {processed, failed}. */
    private void reserved(String routine, Supplier<int[]> work) {
        Optional<Reservation> reserved = reservation.reserve(routine, STALE_MINUTES);
        if (reserved.isEmpty()) {
            return;
        }
        int[] counts = {0, 0};
        try {
            counts = work.get();
        } finally {
            reservation.finish(reserved.get(), counts[0], counts[1]);
        }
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

    /** One pass over every stored key: encrypted when the encryption is on, the fingerprint written when it differs. */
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
            List<Row> rows = page(after);
            if (rows.isEmpty()) {
                break;
            }
            for (Row row : rows) {
                boolean sealed = IntegrationKeyVault.isSealed(row.stored());
                if (sealed) {
                    alreadyEncrypted++;
                }
                String plain;
                try {
                    plain = vault.open(row.stored()).strip();
                } catch (IntegrationKeyVault.UnreadableKeyException e) {
                    unreadable++;
                    continue;
                }
                String fingerprint = vault.fingerprint(plain);
                boolean toSeal = encrypt && !sealed;
                boolean refingerprint = !Objects.equals(fingerprint, row.fingerprint());
                if (!toSeal && !refingerprint) {
                    continue;
                }
                try {
                    if (update(row, toSeal ? vault.seal(plain) : row.stored(), fingerprint) == 1) {
                        encrypted += toSeal ? 1 : 0;
                        fingerprinted += refingerprint ? 1 : 0;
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
        if (encrypted > 0 || fingerprinted > 0 || duplicates > 0 || unreadable > 0) {
            log.info("integration.key.encrypt encrypted={} alreadyEncrypted={} fingerprinted={} duplicates={} unreadable={} ms={}",
                    encrypted, alreadyEncrypted, fingerprinted, duplicates, unreadable, ms);
        }
        return new Result(encrypted, alreadyEncrypted, fingerprinted, duplicates, unreadable);
    }

    /**
     * The way back: every {@code enc:v1:} key written back in text (its fingerprint kept), so an image without the
     * encryption reads it again. @return how many were decrypted
     */
    public int decryptAll() {
        if (!vault.fingerprintAvailable()) {
            return 0;
        }
        long started = System.nanoTime();
        int decrypted = 0;
        int unreadable = 0;
        String after = "";
        while (true) {
            List<Row> rows = page(after);
            if (rows.isEmpty()) {
                break;
            }
            for (Row row : rows) {
                if (!IntegrationKeyVault.isSealed(row.stored())) {
                    continue;
                }
                try {
                    String plain = vault.open(row.stored()).strip();
                    decrypted += update(row, plain, vault.fingerprint(plain));
                } catch (IntegrationKeyVault.UnreadableKeyException e) {
                    unreadable++;
                }
            }
            after = rows.getLast().id();
        }
        log.info("integration.key.decrypt decrypted={} unreadable={} ms={}", decrypted, unreadable,
                (System.nanoTime() - started) / 1_000_000);
        return decrypted;
    }

    private List<Row> page(String after) {
        return jdbc.query("SELECT id, api_key, api_key_fingerprint FROM firm_integrations"
                        + " WHERE id > ? AND api_key IS NOT NULL AND api_key <> '' ORDER BY id LIMIT " + BATCH,
                (rs, i) -> new Row(rs.getString("id"), rs.getString("api_key"), rs.getString("api_key_fingerprint")), after);
    }

    private int update(Row row, String value, String fingerprint) {
        return jdbc.update("UPDATE firm_integrations SET api_key = ?, api_key_fingerprint = ? WHERE id = ? AND api_key = ?",
                value, fingerprint, row.id(), row.stored());
    }

    private record Row(String id, String stored, String fingerprint) {
    }
}
