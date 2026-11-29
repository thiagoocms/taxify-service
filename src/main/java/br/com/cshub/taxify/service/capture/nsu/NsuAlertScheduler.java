package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.SqlErrors;
import br.com.cshub.taxify.service.routine.RoutineRunReservation;
import br.com.cshub.taxify.service.routine.RoutineRunReservation.Reservation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * N2-RN-41: the daily digest of the NSU health ({@code TAXIFY_SIEG_NSU_ALERTS_DIGEST_CRON}, 07:30 of Recife) for the
 * platform's addresses - only when some stream is CRITICAL or ATTENTION, and nothing while no address is configured.
 * Reserved in {@code routine_runs} ({@code nsu-alerts-digest}, per day): the other instance does not send it. A run
 * still going on this instance is not doubled. Reads the Taxify only.
 */
@Component
public class NsuAlertScheduler {

    private static final Logger log = LoggerFactory.getLogger(NsuAlertScheduler.class);
    static final String ROUTINE = "nsu-alerts-digest";
    private static final int STALE_MINUTES = 60;

    private final NsuAlertService alertService;
    private final NsuModeService modeService;
    private final RoutineRunReservation reservation;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public NsuAlertScheduler(NsuAlertService alertService, NsuModeService modeService, RoutineRunReservation reservation) {
        this.alertService = alertService;
        this.modeService = modeService;
        this.reservation = reservation;
    }

    @Scheduled(cron = "${taxify.sieg-nsu.alerts-digest-cron:0 30 7 * * *}", zone = "America/Recife")
    public void digest() {
        if (!modeService.globallyEnabled() || !alertService.configured() || !running.compareAndSet(false, true)) {
            return;
        }
        try {
            runDigest();
        } catch (RuntimeException e) {
            log.warn("capture.nsu.alert.digest.failed error={}", SqlErrors.describe(e));
        } finally {
            running.set(false);
        }
    }

    /** @return the e-mails sent (-1 = the other instance has the day's run) */
    public int runDigest() {
        Optional<Reservation> reserved = reservation.reserve(ROUTINE, STALE_MINUTES);
        if (reserved.isEmpty()) {
            return -1;
        }
        int sent = 0;
        int failed = 0;
        try {
            sent = alertService.sendDigest();
            alertService.purge();
        } catch (RuntimeException e) {
            failed = 1;
            log.warn("capture.nsu.alert.digest.failed error={}", SqlErrors.describe(e));
        } finally {
            reservation.finish(reserved.get(), sent, failed);
        }
        return sent;
    }
}
