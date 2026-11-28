package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.IssuePeriod;
import br.com.cshub.taxify.config.SiegNsuProperties;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.CaptureCounts;
import br.com.cshub.taxify.domain.fiscaldocument.CapturePeriodCount;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.dto.capture.CapturePriorityResponseDTO;
import br.com.cshub.taxify.enumerated.CaptureSide;
import br.com.cshub.taxify.repository.GoodsInvoiceRepository;
import br.com.cshub.taxify.service.capture.CaptureCountsService;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * NSU-RN-27: "Sincronizar agora" with the NSU on. (a) One NSU cycle of the firm's stream right in the request (no
 * search, at most {@code TAXIFY_SIEG_NSU_SYNC_NOW_BUDGET_SECONDS}); the cron holding the stream = {@code BUSY}. (b)
 * The company's missing notes of the current month on both sides, from the counts the period mode already made
 * ({@code provider_total - known_gap - imported_any_mode}) - never a {@code contar-xmls} in the request; a count older
 * than {@code TAXIFY_SIEG_SYNC_NOW_COUNT_MAX_AGE_MINUTES} is stale. (c) Nothing missing on both sides with fresh
 * counts = resolved; otherwise the caller queues the request as before, with the reason.
 */
@Service
public class NsuSyncNowService {

    public static final String MISSING = "MISSING";
    public static final String COUNT_STALE = "COUNT_STALE";
    public static final String NSU_UNAVAILABLE = "NSU_UNAVAILABLE";
    public static final String NSU_NOT_ENABLED = "NSU_NOT_ENABLED";

    /** What the attempt found: {@code reason} null = resolved by the NSU. */
    public record Attempt(String reason, CapturePriorityResponseDTO.Nsu nsu, String month, List<CapturePriorityResponseDTO.Side> sides) {

        public boolean resolved() {
            return reason == null;
        }
    }

    private final NsuModeService modeService;
    private final NsuCaptureService captureService;
    private final CaptureCountsService countsService;
    private final GoodsInvoiceRepository goodsInvoiceRepository;
    private final SiegNsuProperties properties;
    private final Clock clock;

    public NsuSyncNowService(NsuModeService modeService, NsuCaptureService captureService, CaptureCountsService countsService,
                             GoodsInvoiceRepository goodsInvoiceRepository, SiegNsuProperties properties, Clock clock) {
        this.modeService = modeService;
        this.captureService = captureService;
        this.countsService = countsService;
        this.goodsInvoiceRepository = goodsInvoiceRepository;
        this.properties = properties;
        this.clock = clock;
    }

    /** Runs outside any transaction (C1): the cycle calls the provider. */
    public Attempt attempt(Company company) {
        if (!modeService.nsuOn(company.getAccountingFirm().getId())) {
            return new Attempt(NSU_NOT_ENABLED, null, null, null);
        }
        NsuCaptureService.CycleResult cycle = captureService.runCycle(company.getAccountingFirm().getId(),
                NsuCaptureService.Trigger.SYNC_NOW);
        CapturePriorityResponseDTO.Nsu nsu = new CapturePriorityResponseDTO.Nsu(cycle.status().name(), cycle.fetched(),
                cycle.storedNew(), cycle.eventsStored(), cycle.cursorFrom(), cycle.cursorTo(), cycle.upToDate(), cycle.durationMs());
        YearMonth month = YearMonth.now(clock);
        List<CapturePriorityResponseDTO.Side> sides = sides(company, month);
        String reason = cycle.status() == NsuCaptureService.Status.FAILED ? NSU_UNAVAILABLE
                : sides.stream().anyMatch(side -> side.missing() == null) ? COUNT_STALE
                : sides.stream().anyMatch(side -> side.missing() > 0) ? MISSING : null;
        return new Attempt(reason, nsu, month.toString(), sides);
    }

    private List<CapturePriorityResponseDTO.Side> sides(Company company, YearMonth month) {
        CaptureCounts counts = countsService.siegNfe(company);
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime freshAfter = now.minusMinutes(properties.getSyncNowCountMaxAgeMinutes());
        LocalDate first = month.atDay(1);
        LocalDate last = LocalDate.now(clock);
        List<CapturePriorityResponseDTO.Side> sides = new ArrayList<>();
        for (CaptureSide side : List.of(CaptureSide.RECEIVED, CaptureSide.ISSUED)) {
            Optional<CapturePeriodCount> row = counts.row(side, month);
            Integer total = row.map(CapturePeriodCount::getProviderTotal).orElse(null);
            LocalDateTime countedAt = row.map(CapturePeriodCount::getProviderCountedAt).orElse(null);
            boolean fresh = total != null && countedAt != null && !countedAt.isBefore(freshAfter);
            int knownGap = counts.knownGap(side, month);
            int delivered = (int) goodsInvoiceRepository.countSeenIn(company.getId(), side == CaptureSide.ISSUED,
                    IssuePeriod.siegStart(first), IssuePeriod.siegEndExclusive(last), DocumentSourceKey.SIEG);
            Integer missing = fresh ? Math.max(0, total - knownGap - delivered) : null;
            sides.add(new CapturePriorityResponseDTO.Side(side.name(), total, knownGap, delivered, missing,
                    countedAt));
        }
        return sides;
    }
}
