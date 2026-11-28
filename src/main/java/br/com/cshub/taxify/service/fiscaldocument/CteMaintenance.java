package br.com.cshub.taxify.service.fiscaldocument;

import br.com.cshub.taxify.domain.fiscaldocument.Cte;
import br.com.cshub.taxify.enumerated.InvariantScope;
import br.com.cshub.taxify.exception.FiscalDocumentInvariantException;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.integration.sieg.FiscalXmlMetadata;
import br.com.cshub.taxify.integration.sieg.FiscalXmlMetadataParser;
import br.com.cshub.taxify.mapper.fiscaldocument.FiscalDocumentFactory;
import br.com.cshub.taxify.repository.CteRepository;
import br.com.cshub.taxify.repository.FiscalDocumentReferenceRepository;
import br.com.cshub.taxify.service.routine.RoutineRunReservation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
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
 *       note stored at the same time in two instances left open - one conditional UPDATE, safe with two instances, once
 *       a day per instance pair ({@code routine_runs});</li>
 *   <li>NSU-RN-34 ({@code TAXIFY_CTE_REPARSE_ENABLED}): re-reads each CT-e copied without the parser
 *       ({@code metadata_version = 0}) whose XML is still there, in batches of 200 by id, one transaction per CT-e; on
 *       startup and with the daily run. Without the file (purged) the row stays as it is ({@code parsed = false}).</li>
 * </ul>
 * Logs carry only counts.
 */
@Component
public class CteMaintenance {

    private static final Logger log = LoggerFactory.getLogger(CteMaintenance.class);
    static final int BATCH = 200;
    static final String LINK_ROUTINE = "cte-link";

    enum Outcome { REPARSED, WITHOUT_FILE, UNREADABLE, FAILED }

    private final boolean linkEnabled;
    private final boolean reparseEnabled;
    private final CteRepository cteRepository;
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
                          FiscalDocumentReferenceRepository referenceRepository, FiscalXmlFileStorage storage,
                          FiscalXmlMetadataParser parser, TransactionTemplate transaction, RoutineRunReservation reservation,
                          Clock clock) {
        this.linkEnabled = linkEnabled;
        this.reparseEnabled = reparseEnabled;
        this.cteRepository = cteRepository;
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
            Thread.ofVirtual().name("cte-reparse").start(this::reparseGuarded);
        }
    }

    @EventListener(ContextClosedEvent.class)
    public void stop() {
        stopping = true;
    }

    @Scheduled(cron = "${taxify.cte.link-cron:0 40 5 * * *}", zone = "America/Recife")
    public void daily() {
        if (!linkEnabled && !reparseEnabled) {
            return;
        }
        Optional<RoutineRunReservation.Reservation> run = reservation.reserve(LINK_ROUTINE, 60);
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
            if (linkEnabled) {
                processed += link();
            }
        } catch (RuntimeException e) {
            failed++;
            log.warn("cte.maintenance.failed error={}", e.getClass().getSimpleName());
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
            log.warn("cte.reparse.failed error={}", e.getClass().getSimpleName());
            return Map.of();
        } finally {
            running.set(false);
        }
    }

    /** NSU-RN-34: every CT-e still copied without the parser, by id. Idempotent: a re-read one is no longer selected. */
    public Map<Outcome, Integer> reparseAll() {
        long started = System.nanoTime();
        Map<Outcome, Integer> totals = new EnumMap<>(Outcome.class);
        String after = "";
        while (!stopping) {
            List<UUID> ids = cteRepository.findUnparsedAfter(after, PageRequest.of(0, BATCH));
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
        try {
            Outcome outcome = transaction.execute(status -> {
                Cte cte = cteRepository.findById(id).orElse(null);
                if (cte == null || !cte.isUnparsedCopy()) {
                    return Outcome.REPARSED; // another run got it first
                }
                byte[] xml;
                try {
                    xml = storage.read(cte.getXmlFilePath());
                } catch (NoSuchFileException e) {
                    return Outcome.WITHOUT_FILE;
                } catch (IOException e) {
                    return Outcome.FAILED;
                }
                FiscalXmlMetadata metadata = parser.parse(xml);
                if (!FiscalXmlMetadata.CTE.equals(metadata.documentType()) || metadata.cte() == null) {
                    return Outcome.UNREADABLE;
                }
                FiscalDocumentFactory.refreshCte(cte, metadata, cte.getCompany(), FiscalXmlMetadataParser.CURRENT_VERSION);
                try {
                    cte.verifyInvariants(InvariantScope.UPDATE);
                } catch (FiscalDocumentInvariantException e) {
                    status.setRollbackOnly();
                    return Outcome.UNREADABLE;
                }
                cteRepository.save(cte);
                LocalDateTime now = LocalDateTime.now(clock);
                if (metadata.cte().details() != null) {
                    for (String key : metadata.cte().details().carriedKeys()) {
                        referenceRepository.record(cte.getCompany().getId(), cte.getId(), key, "system", now);
                    }
                }
                return Outcome.REPARSED;
            });
            return outcome == null ? Outcome.FAILED : outcome;
        } catch (RuntimeException e) {
            log.warn("cte.reparse.document.failed id={} error={}", id, e.getClass().getSimpleName());
            return Outcome.FAILED;
        }
    }
}
