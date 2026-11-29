package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.SqlErrors;
import br.com.cshub.taxify.domain.capture.nsu.NsuCounters;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.repository.CaptureStreamStatsRepository;
import br.com.cshub.taxify.service.capture.PeriodEventsListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * N2-RN-07 (C3): adds the old events the period sweep found to {@code period_events_found} of the firm's NSU stream on
 * the day. Only firms with an NSU stream count (the others have no parallel). Its own short transaction, so the sweep's
 * one never holds the stats row; a failure is logged with the class only and never stops the sweep.
 */
@Service
public class NsuPeriodEventsRecorder implements PeriodEventsListener {

    private static final Logger log = LoggerFactory.getLogger(NsuPeriodEventsRecorder.class);

    private final CaptureStreamRepository streamRepository;
    private final CaptureStreamStatsRepository statsRepository;
    private final NsuModeService modeService;
    private final CursorCaptureProvider provider;
    private final Clock clock;

    public NsuPeriodEventsRecorder(CaptureStreamRepository streamRepository, CaptureStreamStatsRepository statsRepository,
                                   NsuModeService modeService, CursorCaptureProvider provider, Clock clock) {
        this.streamRepository = streamRepository;
        this.statsRepository = statsRepository;
        this.modeService = modeService;
        this.provider = provider;
        this.clock = clock;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void oldEventsFound(UUID firmId, int count) {
        if (firmId == null || count <= 0 || !modeService.globallyEnabled()) {
            return;
        }
        try {
            streamRepository.findFirmStream(firmId, provider.providerKey(), RetrievalMode.NSU.name()).ifPresent(stream -> {
                NsuCounters counters = new NsuCounters();
                counters.periodEventsFound = count;
                statsRepository.add(stream.id(), LocalDate.now(clock), counters, LocalDateTime.now(clock));
            });
        } catch (RuntimeException e) {
            log.warn("capture.nsu.period.events.failed firmId={} error={}", firmId, SqlErrors.describe(e));
        }
    }
}
