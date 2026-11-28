package br.com.cshub.taxify.service.fiscaldocument;

import br.com.cshub.taxify.common.SqlErrors;
import br.com.cshub.taxify.domain.fiscaldocument.Cte;
import br.com.cshub.taxify.enumerated.CompanyDocumentRole;
import br.com.cshub.taxify.enumerated.FiscalDirection;
import br.com.cshub.taxify.enumerated.InvariantScope;
import br.com.cshub.taxify.exception.FiscalDocumentInvariantException;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.integration.sieg.FiscalXmlMetadata;
import br.com.cshub.taxify.integration.sieg.FiscalXmlMetadataParser;
import br.com.cshub.taxify.mapper.fiscaldocument.FiscalDocumentFactory;
import br.com.cshub.taxify.repository.CteReparseStatusRepository;
import br.com.cshub.taxify.repository.CteRepository;
import br.com.cshub.taxify.repository.FiscalDocumentReferenceRepository;
import br.com.cshub.taxify.service.routine.RoutineRunReservation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The two routines of the CT-e that only touch documents already in the Taxify:
 * <ul>
 *   <li>NSU-RN-31 ({@code TAXIFY_CTE_LINK_ENABLED}, {@code TAXIFY_CTE_LINK_CRON}): links the references a CT-e and its
 *       note stored at the same time in two instances left open - one conditional UPDATE, safe with two instances;</li>
 *   <li>NSU-RN-34 ({@code TAXIFY_CTE_REPARSE_ENABLED}): re-reads each CT-e copied without the parser
 *       ({@code metadata_version = 0}) whose XML is still there, in batches of 200 by id. The file is read before the
 *       transaction; each CT-e ends with an outcome in {@code cte_reparse_status} (re-read, without file, unreadable,
 *       failed) and leaves the sweep. A copied CT-e whose role is still RECIPIENT keeps the direction it had in the old
 *       model (D-03) - and so its {@code metadata_version = 0}, which is what the invariant I-04-T tolerates.</li>
 * </ul>
 * Both on startup and at {@code TAXIFY_CTE_LINK_CRON}, each reserved once a day across instances ({@code routine_runs}).
 * Logs carry only counts and ids.
 */
@Component
public class CteMaintenance {

    private static final Logger log = LoggerFactory.getLogger(CteMaintenance.class);
    static final int BATCH = 200;
    static final String DAILY_ROUTINE = "cte-link";
    static final String BOOT_ROUTINE = "cte-reparse-boot";
    static final int STALE_MINUTES = 60;

    enum Outcome { REPARSED, WITHOUT_FILE, UNREADABLE, FAILED, SKIPPED }

    private final boolean linkEnabled;
    private final boolean reparseEnabled;
    private final CteRepository cteRepository;
    private final CteReparseStatusRepository statusRepository;
    private final FiscalDocumentReferenceRepository referenceRepository;
    private final FiscalXmlFileStorage storage;
    private final FiscalXmlMetadataParser parser;
    private final TransactionTemplate transaction;
    private final RoutineRunReservation reservation;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile boolean stopping;

    public CteMaintenance(@Value("${taxify.cte.link-enabled:true}") boolean linkEnabled,
                          @Value("${taxify.cte.reparse-enabled:true}") boolean reparseEnabled, CteRepository cteRepository,
                          CteReparseStatusRepository statusRepository, FiscalDocumentReferenceRepository referenceRepository,
                          FiscalXmlFileStorage storage, FiscalXmlMetadataParser parser, TransactionTemplate transaction,
                          RoutineRunReservation reservation, Clock clock) {
        this.linkEnabled = linkEnabled;
        this.reparseEnabled = reparseEnabled;
        this.cteRepository = cteRepository;
        this.statusRepository = statusRepository;
        this.referenceRepository = referenceRepository;
        this.storage = storage;
        this.parser = parser;
        this.transaction = transaction;
        this.reservation = reservation;
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void startInBackground() {
        if (reparseEnabled) {
            Thread.ofVirtual().name("cte-reparse").start(() -> reserved(BOOT_ROUTINE, false));
        }
    }

    @EventListener(ContextClosedEvent.class)
    public void stop() {
        stopping = true;
    }

    @Scheduled(cron = "${taxify.cte.link-cron:0 40 5 * * *}", zone = "America/Recife")
    public void daily() {
        if (linkEnabled || reparseEnabled) {
            reserved(DAILY_ROUTINE, linkEnabled);
        }
    }

    /** The run of the day of the routine, in one instance only. */
    private void reserved(String routine, boolean withLink) {
        Optional<RoutineRunReservation.Reservation> run = reservation.reserve(routine, STALE_MINUTES);
        if (run.isEmpty()) {
            return;
        }
        int processed = 0;
        int failed = 0;
        try {
            if (reparseEnabled) {
                Map<Outcome, Integer> totals = reparseGuarded();
                processed += totals.getOrDefault(Outcome.REPARSED, 0);
                failed += totals.getOrDefault(Outcome.FAILED, 0);
            }
            if (withLink) {
                processed += link();
            }
        } catch (RuntimeException e) {
            failed++;
            log.warn("cte.maintenance.failed routine={} error={}", routine, SqlErrors.describe(e));
        } finally {
            reservation.finish(run.get(), processed, failed);
        }
    }

    /** NSU-RN-31: one statement; another instance doing it at the same time links nothing twice. */
    public int link() {
        long started = System.nanoTime();
        int linked = referenceRepository.linkPending(LocalDateTime.now(clock));
        log.info("cte.link.run linked={} pending={} durationMs={}", linked, referenceRepository.countPending(),
                (System.nanoTime() - started) / 1_000_000);
        return linked;
    }

    private Map<Outcome, Integer> reparseGuarded() {
        if (!running.compareAndSet(false, true)) {
            return Map.of();
        }
        try {
            return reparseAll();
        } catch (RuntimeException e) {
            log.warn("cte.reparse.failed error={}", SqlErrors.describe(e));
            return Map.of();
        } finally {
            running.set(false);
        }
    }

    /** NSU-RN-34: every CT-e still copied without the parser and without an outcome, by id. */
    public Map<Outcome, Integer> reparseAll() {
        long started = System.nanoTime();
        Map<Outcome, Integer> totals = new EnumMap<>(Outcome.class);
        String after = "";
        while (!stopping) {
            List<UUID> ids = statusRepository.nextBatch(after, BATCH);
            if (ids.isEmpty()) {
                break;
            }
            for (UUID id : ids) {
                if (stopping) {
                    break;
                }
                totals.merge(reparse(id), 1, Integer::sum);
            }
            after = ids.getLast().toString();
        }
        if (!totals.isEmpty()) {
            log.info("cte.reparse.run reparsed={} withoutFile={} unreadable={} failed={} durationMs={}",
                    totals.getOrDefault(Outcome.REPARSED, 0), totals.getOrDefault(Outcome.WITHOUT_FILE, 0),
                    totals.getOrDefault(Outcome.UNREADABLE, 0), totals.getOrDefault(Outcome.FAILED, 0),
                    (System.nanoTime() - started) / 1_000_000);
        }
        return totals;
    }

    Outcome reparse(UUID id) {
        LocalDateTime now = LocalDateTime.now(clock);
        try {
            String path = cteRepository.findXmlPath(id).orElse(null);
            if (path == null) {
                return Outcome.SKIPPED;
            }
            byte[] xml;
            try {
                xml = storage.read(path);
            } catch (NoSuchFileException e) {
                statusRepository.mark(id, CteReparseStatusRepository.WITHOUT_FILE, false, now);
                return Outcome.WITHOUT_FILE;
            } catch (IOException e) {
                statusRepository.mark(id, CteReparseStatusRepository.FAILED, false, now);
                return Outcome.FAILED;
            }
            FiscalXmlMetadata metadata = parser.parse(xml);
            if (!FiscalXmlMetadata.CTE.equals(metadata.documentType()) || metadata.cte() == null) {
                statusRepository.mark(id, CteReparseStatusRepository.UNREADABLE, false, now);
                return Outcome.UNREADABLE;
            }
            Outcome outcome = transaction.execute(status -> {
                Outcome applied = apply(id, metadata, now);
                if (applied == Outcome.UNREADABLE) {
                    status.setRollbackOnly(); // the refreshed CT-e breaks an invariant: nothing of it is kept
                }
                return applied;
            });
            if (outcome == Outcome.UNREADABLE) {
                statusRepository.mark(id, CteReparseStatusRepository.UNREADABLE, false, now);
            }
            return outcome == null ? Outcome.FAILED : outcome;
        } catch (RuntimeException e) {
            log.warn("cte.reparse.document.failed id={} error={}", id, SqlErrors.describe(e));
            try {
                statusRepository.mark(id, CteReparseStatusRepository.FAILED, false, now);
            } catch (RuntimeException ignored) {
                // the outcome is only bookkeeping: the next run tries again
            }
            return Outcome.FAILED;
        }
    }

    /** In the transaction: the CT-e refreshed from what was already read, its references and its outcome. */
    private Outcome apply(UUID id, FiscalXmlMetadata metadata, LocalDateTime now) {
        Cte cte = cteRepository.findById(id).orElse(null);
        if (cte == null || !cte.isUnparsedCopy() || statusRepository.exists(id)) {
            return Outcome.SKIPPED; // another run got it first
        }
        FiscalDirection copiedDirection = cte.getDirection();
        FiscalDocumentFactory.refreshCte(cte, metadata, cte.getCompany(), FiscalXmlMetadataParser.CURRENT_VERSION);
        CompanyDocumentRole role = cte.getCompanyRole();
        // only what I-04-T tolerates on a copy (D-03): RECIPIENT or THIRD_PARTY shown INBOUND; anything else derived
        boolean keepDirection = (role == CompanyDocumentRole.RECIPIENT || role == CompanyDocumentRole.THIRD_PARTY)
                && copiedDirection == FiscalDirection.INBOUND;
        if (keepDirection) {
            // D-03: the visible direction of a copied RECIPIENT/THIRD_PARTY CT-e does not change; I-04-T tolerates it on a copy
            cte.assignRole(role, copiedDirection);
            cte.setMetadataVersion(Cte.NOT_PARSED_VERSION);
        }
        try {
            cte.verifyInvariants(InvariantScope.UPDATE);
        } catch (FiscalDocumentInvariantException e) {
            return Outcome.UNREADABLE;
        }
        cteRepository.save(cte);
        if (metadata.cte().details() != null) {
            cteRepository.flush();
            for (String key : metadata.cte().details().carriedKeys()) {
                referenceRepository.record(cte.getCompany().getId(), cte.getId(), key, "system", now);
            }
        }
        statusRepository.mark(id, CteReparseStatusRepository.REPARSED, keepDirection, now);
        return Outcome.REPARSED;
    }
}
