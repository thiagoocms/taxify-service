package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.dto.capture.NsuDTOs;
import br.com.cshub.taxify.enumerated.ParallelExitKind;
import br.com.cshub.taxify.enumerated.ParallelExitReason;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository.Row;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The platform ends a firm's parallel (N2-RN-02). {@code CRITERIA_MET} only with the criterion {@code ready};
 * {@code OVERRIDE} without it, with a reason of the closed list. The first approval wins: the write is conditional
 * ({@code WHERE parallel_exit_approved_at IS NULL}), so a second request - or another instance at the same time - gets
 * 0 rows, reads again and answers the same state (idempotent). The snapshot keeps only counts of the criterion.
 */
@Service
public class NsuParallelExitService {

    private static final Logger log = LoggerFactory.getLogger(NsuParallelExitService.class);

    /** The validated body. */
    public record Command(ParallelExitKind kind, ParallelExitReason reason) {
    }

    private final NsuModeService modeService;
    private final NsuParallelReadinessService readinessService;
    private final MessageService messageService;
    private final ObjectMapper json;

    public NsuParallelExitService(NsuModeService modeService, NsuParallelReadinessService readinessService,
                                  MessageService messageService, ObjectMapper json) {
        this.modeService = modeService;
        this.readinessService = readinessService;
        this.messageService = messageService;
        this.json = json;
    }

    /** 400 {@code error.capture.filter.invalid} with {@code invalidField} {@code kind} or {@code reason}. */
    public Command parse(NsuDTOs.ParallelExitRequest request) {
        ParallelExitKind kind = request == null ? null : enumOf(ParallelExitKind.class, request.kind());
        if (kind == null || kind == ParallelExitKind.DIRECT) {
            throw invalid("kind"); // DIRECT is the PUT with parallel=false, not this route
        }
        String reasonValue = request.reason();
        ParallelExitReason reason = reasonValue == null || reasonValue.isBlank() ? null : enumOf(ParallelExitReason.class, reasonValue);
        if ((reasonValue != null && !reasonValue.isBlank() && reason == null) || (kind == ParallelExitKind.OVERRIDE && reason == null)) {
            throw invalid("reason");
        }
        return new Command(kind, reason);
    }

    /** The row after the exit. 409 {@code not.active} out of the parallel, 409 {@code not.ready} without the criterion. */
    public Row exit(UUID firmId, Command command, String actor) {
        Optional<Row> current = modeService.row(firmId);
        NsuModeService.Mode mode = current.map(modeService::modeOf).orElse(NsuModeService.Mode.PERIOD);
        if (mode == NsuModeService.Mode.NSU) {
            return current.get(); // already approved: the current state, unchanged
        }
        if (mode != NsuModeService.Mode.PARALLEL) {
            throw notActive(mode);
        }
        NsuParallelReadinessService.Readiness readiness = readinessService.readinessOf(firmId, current.get());
        if (command.kind() == ParallelExitKind.CRITERIA_MET && !readiness.ready()) {
            Map<String, Object> extras = new LinkedHashMap<>();
            extras.put("streakDays", readiness.streakDays());
            extras.put("requiredDays", readiness.requiredDays());
            extras.put("failingChecks", readiness.failingChecks());
            throw new ConflictException("error.capture.nsu.parallel.not.ready", messageService.getMessage(
                    "error.capture.nsu.parallel.not.ready", String.valueOf(readiness.streakDays()),
                    String.valueOf(readiness.requiredDays())), extras);
        }
        if (modeService.approveExit(firmId, command.kind(), command.reason(), snapshot(readiness), actor)) {
            log.info("capture.nsu.parallel.exit firmId={} kind={} reason={}", firmId, command.kind(), command.reason());
        }
        Row after = modeService.row(firmId).orElseThrow();
        NsuModeService.Mode afterMode = modeService.modeOf(after);
        if (afterMode != NsuModeService.Mode.NSU) {
            throw notActive(afterMode); // turned off by another request in between
        }
        return after;
    }

    private String snapshot(NsuParallelReadinessService.Readiness readiness) {
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("ready", readiness.ready());
        counts.put("streakDays", readiness.streakDays());
        counts.put("requiredDays", readiness.requiredDays());
        counts.put("crossesMonthTurn", readiness.crossesMonthTurn());
        counts.put("failingChecks", readiness.failingChecks());
        return json.writeValueAsString(counts);
    }

    private ConflictException notActive(NsuModeService.Mode mode) {
        return new ConflictException("error.capture.nsu.parallel.not.active",
                messageService.getMessage("error.capture.nsu.parallel.not.active"), Map.of("effectiveMode", mode.name()));
    }

    private BadRequestException invalid(String field) {
        return new BadRequestException("error.capture.filter.invalid", messageService.getMessage("error.capture.filter.invalid"),
                Map.of("invalidField", field));
    }

    private static <E extends Enum<E>> E enumOf(Class<E> type, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
