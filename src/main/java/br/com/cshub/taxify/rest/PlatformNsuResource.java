package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.capture.NsuDTOs;
import br.com.cshub.taxify.security.AllowedWhenBlocked;
import br.com.cshub.taxify.security.PlatformAdminOnly;
import br.com.cshub.taxify.service.capture.nsu.NsuPanelService;
import br.com.cshub.taxify.service.capture.nsu.NsuFirmHealthQueryService;
import br.com.cshub.taxify.service.capture.nsu.NsuParallelReportService;
import br.com.cshub.taxify.service.capture.nsu.NsuReadFailureService;
import org.springframework.data.domain.Page;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The NSU in the platform console (spec section 6): the day's aggregate (counts only - no firm, no company) and the
 * choice of the capture mode of each firm (FD-RN-43). Only the platform admin.
 */
@PlatformAdminOnly
@AllowedWhenBlocked
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/platform")
public class PlatformNsuResource {

    private final NsuPanelService service;
    private final CurrentUserService currentUserService;
    private final NsuParallelReportService reportService;
    private final NsuReadFailureService readFailureService;
    private final NsuFirmHealthQueryService firmHealthService;

    public PlatformNsuResource(NsuPanelService service, CurrentUserService currentUserService,
                               NsuParallelReportService reportService, NsuReadFailureService readFailureService,
                               NsuFirmHealthQueryService firmHealthService) {
        this.firmHealthService = firmHealthService;
        this.service = service;
        this.currentUserService = currentUserService;
        this.reportService = reportService;
        this.readFailureService = readFailureService;
    }

    @GetMapping("/capture-panel/nsu")
    public ResponseEntity<NsuDTOs.PlatformSummary> summary(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return ResponseEntity.ok(service.platformSummary(date));
    }

    @GetMapping("/firms/{firmId}/capture-providers")
    public ResponseEntity<NsuDTOs.CaptureProvider> provider(@PathVariable UUID firmId) {
        return ResponseEntity.ok(service.providerOf(firmId));
    }

    /** {@code mode} PERIOD or NSU and {@code parallelUntil} (optional). No NFC-e lock (P-CX-02 closed). */
    @PutMapping("/firms/{firmId}/capture-providers")
    public ResponseEntity<NsuDTOs.CaptureProvider> configure(@PathVariable UUID firmId,
                                                             @RequestBody(required = false) NsuDTOs.CaptureProviderRequest request) {
        return ResponseEntity.ok(service.configure(firmId, request, actor()));
    }

    /**
     * N2-RN-02: ends the parallel. {@code kind} CRITERIA_MET or OVERRIDE, {@code reason} of the closed list (required
     * with OVERRIDE). 409 {@code error.capture.nsu.parallel.not.ready} / {@code not.active}; 400
     * {@code error.capture.filter.invalid}.
     */
    @PostMapping("/firms/{firmId}/capture-providers/parallel-exit")
    public ResponseEntity<NsuDTOs.CaptureProvider> exitParallel(@PathVariable UUID firmId,
                                                                @RequestBody(required = false) NsuDTOs.ParallelExitRequest request) {
        return ResponseEntity.ok(service.exitParallel(firmId, request, actor()));
    }

    /** N2-RN-04 to 08: the exit criterion of the firm and its days ({@code days}: 60, at most 120). Counts only. */
    @GetMapping("/firms/{firmId}/capture-providers/parallel-report")
    public ResponseEntity<NsuDTOs.ParallelReport> parallelReport(@PathVariable UUID firmId,
                                                                 @RequestParam(required = false) Integer days) {
        return ResponseEntity.ok(reportService.platformReport(firmId, days));
    }

    /** N2-RN-09: the firm's run of today goes to the queue; the minute routine does it. 202 {@code {queued: true}}. */
    @PostMapping("/firms/{firmId}/capture-providers/parallel-check/run")
    public ResponseEntity<NsuDTOs.ParallelCheckQueued> runParallelCheck(@PathVariable UUID firmId) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(reportService.queueRun(firmId, actor()));
    }

    /**
     * N2-RN-39 (P-N2-02): the NSU stream of each firm with its health - the firm's name, never a company, a client's CNPJ,
     * an access key or the SIEG key. {@code health} (list of levels), {@code mode} (PARALLEL or NSU), {@code sort}
     * ({@code health,desc} by default, {@code lagNsu}, {@code firmName}). 400 {@code error.capture.filter.invalid}.
     */
    @GetMapping("/capture-panel/nsu/firms")
    public ResponseEntity<Page<NsuDTOs.FirmHealthView>> firms(@RequestParam(required = false) List<String> health,
                                                              @RequestParam(required = false) String mode,
                                                              @RequestParam(defaultValue = "0") int page,
                                                              @RequestParam(defaultValue = "50") int size,
                                                              @RequestParam(required = false) String sort) {
        return ResponseEntity.ok(firmHealthService.page(health, mode, page, size, sort));
    }

    /** N2-RN-30, 33: the documents the NSU could not read - no content, only reason and root element. */
    @GetMapping("/capture-panel/nsu/read-failures")
    public ResponseEntity<Page<NsuDTOs.ReadFailureView>> readFailures(@RequestParam(required = false) UUID firmId,
                                                                      @RequestParam(required = false) List<String> status,
                                                                      @RequestParam(required = false) String reason,
                                                                      @RequestParam(defaultValue = "0") int page,
                                                                      @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(readFailureService.page(firmId, status, reason, page, size));
    }

    @GetMapping("/capture-panel/nsu/read-failures/summary")
    public ResponseEntity<List<NsuDTOs.ReadFailureSummaryRow>> readFailuresSummary(@RequestParam(required = false) UUID firmId) {
        return ResponseEntity.ok(readFailureService.summary(firmId));
    }

    /** N2-RN-32: marks the firm's open failures (or {@code ids}) for the next cycle. 202 {@code {queued}}. */
    @PostMapping("/capture-panel/nsu/read-failures/reprocess")
    public ResponseEntity<NsuDTOs.ReadFailureReprocessQueued> reprocessReadFailures(
            @RequestBody(required = false) NsuDTOs.ReadFailureReprocessRequest request) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(readFailureService.reprocess(request));
    }

    private String actor() {
        String actor = currentUserService.getCurrentUser().map(User::getLogin).orElse("system");
        return actor.length() > 50 ? actor.substring(0, 50) : actor;
    }
}
