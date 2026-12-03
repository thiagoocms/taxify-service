package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.config.CapturePriorityProperties;
import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.config.SefazCteProperties;
import br.com.cshub.taxify.domain.capture.cte.SefazCteDistControl;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.xml.NfseAdnControl;
import br.com.cshub.taxify.domain.xml.SefazDistControl;
import br.com.cshub.taxify.dto.capture.SyncNowSourceDTO;
import br.com.cshub.taxify.enumerated.SyncNowNotApplicableReason;
import br.com.cshub.taxify.enumerated.SyncNowSource;
import br.com.cshub.taxify.repository.NfseAdnControlRepository;
import br.com.cshub.taxify.repository.SefazCteDistControlRepository;
import br.com.cshub.taxify.repository.SefazDistControlRepository;
import br.com.cshub.taxify.service.NfseAdnService;
import br.com.cshub.taxify.service.SefazCteDistService;
import br.com.cshub.taxify.service.SefazDistService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

/**
 * The SEFAZ NF-e, SEFAZ CT-e and ADN part of "Sincronizar agora" (spec 2026-12-03, SNA-RN-02 to 04, 09): in the request,
 * each source is checked (applies? provider's wait on?) and reserved for the company; the reserved ones then run on one
 * virtual thread, in sequence (NF-e before CT-e, CTD-RN-18), each giving its reservation back in a {@code finally}. The
 * mandatory waits are never shortened ({@code next_query_at} is only read). A per-instance cap of background runs
 * ({@code TAXIFY_SYNC_NOW_MAX_CONCURRENT}) is taken before the reservations; without a slot nothing is reserved. Logs
 * carry only ids, statuses, counts and durations.
 */
@Component
public class SyncNowDispatcher {

    private static final Logger log = LoggerFactory.getLogger(SyncNowDispatcher.class);
    public static final String BUSY_CODE = "error.capture.syncnow.busy";
    static final List<SyncNowSource> BACKGROUND = List.of(SyncNowSource.SEFAZ_NFE, SyncNowSource.SEFAZ_CTE, SyncNowSource.ADN);

    private final CaptureSourceEligibility eligibility;
    private final SefazDistControlRepository sefazControls;
    private final SefazCteDistControlRepository cteControls;
    private final NfseAdnControlRepository adnControls;
    private final SefazDistService sefazDistService;
    private final SefazCteDistService sefazCteDistService;
    private final NfseAdnService nfseAdnService;
    private final SefazCteProperties cteProperties;
    private final Clock clock;
    private final Semaphore slots;
    private Executor executor = task -> Thread.ofVirtual().name("sync-now").start(task);

    public SyncNowDispatcher(CaptureSourceEligibility eligibility, SefazDistControlRepository sefazControls,
                             SefazCteDistControlRepository cteControls, NfseAdnControlRepository adnControls,
                             SefazDistService sefazDistService, SefazCteDistService sefazCteDistService,
                             NfseAdnService nfseAdnService, SefazCteProperties cteProperties,
                             CapturePriorityProperties priorityProperties, Clock clock) {
        this.eligibility = eligibility;
        this.sefazControls = sefazControls;
        this.cteControls = cteControls;
        this.adnControls = adnControls;
        this.sefazDistService = sefazDistService;
        this.sefazCteDistService = sefazCteDistService;
        this.nfseAdnService = nfseAdnService;
        this.cteProperties = cteProperties;
        this.clock = clock;
        this.slots = new Semaphore(Math.max(1, priorityProperties.getMaxConcurrent()));
    }

    /** Tests: run the background part on the caller's thread (or hold it). */
    void setExecutor(Executor executor) {
        this.executor = executor;
    }

    /** @return the lines of SEFAZ_NFE, SEFAZ_CTE and ADN, in this order; the reserved ones are already running */
    public List<SyncNowSourceDTO> dispatch(Company company) {
        Map<SyncNowSource, SyncNowSourceDTO> lines = new EnumMap<>(SyncNowSource.class);
        List<SyncNowSource> toReserve = new ArrayList<>();
        Instant now = clock.instant();
        for (SyncNowSource source : BACKGROUND) {
            Optional<SyncNowNotApplicableReason> reason = reasonOf(source, company);
            if (reason.isPresent()) {
                lines.put(source, SyncNowSourceDTO.notApplicable(source, reason.get(), null));
                continue;
            }
            Optional<Instant> retryAt = retryAt(nextQueryAt(source, company.getId()), now);
            if (retryAt.isPresent()) {
                lines.put(source, SyncNowSourceDTO.waiting(source, recife(retryAt.get()), null));
                continue;
            }
            toReserve.add(source);
        }
        if (!toReserve.isEmpty()) {
            reserveAndStart(company, toReserve, lines);
        }
        return BACKGROUND.stream().map(lines::get).toList();
    }

    /** SNA-RN-03: the source waits only while {@code next_query_at} is after now (equal = may ask). */
    static Optional<Instant> retryAt(Instant nextQueryAt, Instant now) {
        return nextQueryAt != null && nextQueryAt.isAfter(now) ? Optional.of(nextQueryAt) : Optional.empty();
    }

    private void reserveAndStart(Company company, List<SyncNowSource> toReserve, Map<SyncNowSource, SyncNowSourceDTO> lines) {
        if (!slots.tryAcquire()) {
            // SNA-RN-09: no background slot on this instance - nothing reserved
            toReserve.forEach(source -> lines.put(source, SyncNowSourceDTO.refused(source, BUSY_CODE)));
            return;
        }
        Map<SyncNowSource, String> owners = new EnumMap<>(SyncNowSource.class);
        for (SyncNowSource source : toReserve) {
            String owner;
            try {
                owner = reserve(source, company.getId());
            } catch (RuntimeException e) {
                log.warn("capture.syncnow.reserve.failed company={} source={} error={}", company.getId(), source,
                        e.getClass().getSimpleName());
                lines.put(source, SyncNowSourceDTO.refused(source, BUSY_CODE));
                continue;
            }
            if (owner == null) {
                lines.put(source, SyncNowSourceDTO.alreadyRunning(source));
            } else {
                owners.put(source, owner);
                lines.put(source, SyncNowSourceDTO.started(source));
            }
        }
        if (owners.isEmpty()) {
            slots.release();
            return;
        }
        try {
            executor.execute(() -> runAll(company, owners));
        } catch (RuntimeException e) {
            // the thread did not start: nothing will run, so nothing stays reserved
            log.warn("capture.syncnow.start.failed company={} error={}", company.getId(), e.getClass().getSimpleName());
            owners.forEach((source, owner) -> release(source, company.getId(), owner));
            slots.release();
            throw e;
        }
    }

    /** SNA-RN-09: in sequence; one source's failure never stops the next; each reservation given back at the end. */
    private void runAll(Company company, Map<SyncNowSource, String> owners) {
        try {
            for (SyncNowSource source : BACKGROUND) {
                String owner = owners.get(source);
                if (owner != null) {
                    runOne(source, company, owner);
                }
            }
        } finally {
            slots.release();
        }
    }

    private void runOne(SyncNowSource source, Company company, String owner) {
        long started = System.nanoTime();
        String result = "ERRO";
        int newDocs = 0;
        try {
            switch (source) {
                case SEFAZ_NFE -> {
                    SefazDistControl control = sefazDistService.capture(company, owner);
                    result = statusOf(control == null ? null : control.getLastStatus());
                    newDocs = valueOf(control == null ? null : control.getLastNewNotes());
                }
                case SEFAZ_CTE -> {
                    SefazCteDistService.Outcome outcome = sefazCteDistService.capture(company,
                            cteProperties.getManualMaxBatches(), owner);
                    result = statusOf(outcome.status());
                    newDocs = outcome.counters().newDocuments();
                }
                case ADN -> {
                    NfseAdnControl control = nfseAdnService.capture(company, owner);
                    result = statusOf(control == null ? null : control.getLastStatus());
                    newDocs = valueOf(control == null ? null : control.getLastNewNotes());
                }
                default -> {
                }
            }
        } catch (RuntimeException e) {
            log.warn("capture.syncnow.failed company={} source={} error={}", company.getId(), source, e.getClass().getSimpleName());
        } finally {
            release(source, company.getId(), owner);
        }
        log.info("capture.syncnow.finished company={} source={} result={} newDocs={} ms={}", company.getId(), source, result,
                newDocs, (System.nanoTime() - started) / 1_000_000);
    }

    private Optional<SyncNowNotApplicableReason> reasonOf(SyncNowSource source, Company company) {
        return switch (source) {
            case SEFAZ_NFE -> eligibility.sefazNfe(company);
            case SEFAZ_CTE -> eligibility.sefazCte(company);
            case ADN -> eligibility.adn(company);
            default -> throw new IllegalArgumentException(source.name());
        };
    }

    /** The control's wait as an instant: the NF-e and the ADN store it in the JVM's zone, the CT-e in UTC. */
    private Instant nextQueryAt(SyncNowSource source, UUID companyId) {
        return switch (source) {
            case SEFAZ_NFE -> jvmInstant(sefazControls.findByCompany_Id(companyId).map(SefazDistControl::getNextQueryAt));
            case SEFAZ_CTE -> cteControls.find(companyId).map(SefazCteDistControl::nextQueryAt).orElse(null);
            case ADN -> jvmInstant(adnControls.findByCompany_Id(companyId).map(NfseAdnControl::getNextQueryAt));
            default -> null;
        };
    }

    private String reserve(SyncNowSource source, UUID companyId) {
        Supplier<String> reservation = switch (source) {
            case SEFAZ_NFE -> () -> sefazDistService.tryReserve(companyId);
            case SEFAZ_CTE -> () -> sefazCteDistService.tryReserve(companyId);
            case ADN -> () -> nfseAdnService.tryReserve(companyId);
            default -> () -> null;
        };
        return reservation.get();
    }

    private void release(SyncNowSource source, UUID companyId, String owner) {
        switch (source) {
            case SEFAZ_NFE -> sefazDistService.release(companyId, owner);
            case SEFAZ_CTE -> sefazCteDistService.release(companyId, owner);
            case ADN -> nfseAdnService.release(companyId, owner);
            default -> {
            }
        }
    }

    private static Instant jvmInstant(Optional<LocalDateTime> value) {
        return value.map(at -> at.atZone(ZoneId.systemDefault()).toInstant()).orElse(null);
    }

    /** SNA-RN-12: Recife with the offset. */
    static OffsetDateTime recife(Instant instant) {
        return instant.atZone(ClockConfig.RECIFE).toOffsetDateTime();
    }

    private static String statusOf(Enum<?> status) {
        return status == null ? "ERRO" : status.name();
    }

    private static int valueOf(Integer value) {
        return value == null ? 0 : value;
    }
}
