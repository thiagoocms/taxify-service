package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.CollectionPlan;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.CollectionRun;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.CollectionRunPage;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.DaysRequest;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.DaysResponse;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.FinishRequest;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.MissingKeysRequest;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.MissingKeysResponse;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.QuotaRequest;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.QuotaResponse;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.SessionTelemetryCreated;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.SessionTelemetryRequest;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.SessionTelemetrySummary;
import br.com.cshub.taxify.enumerated.Permission;
import br.com.cshub.taxify.security.RequiresPermission;
import br.com.cshub.taxify.service.stateportal.StatePortalCollectorService;
import br.com.cshub.taxify.service.stateportal.StatePortalTelemetryService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * The routes of the collector extension "Taxify Coletor e-Fisco" (spec 2026-12-04, phase 1b, 6.5 to 6.11) and the
 * session telemetry. Authenticated like the front (the user's token); ADMIN and FISCAL, scoped by the firm and the
 * portfolio. A blocked firm only reads. The backend never receives the e-Fisco session: only counts, keys of the
 * firm's companies, days and closed codes.
 */
@RequiresPermission(Permission.INVOICES_SYNC)
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/integrations/state-portal")
public class StatePortalCollectorResource {

    private final StatePortalCollectorService collectorService;
    private final StatePortalTelemetryService telemetryService;

    public StatePortalCollectorResource(StatePortalCollectorService collectorService,
                                        StatePortalTelemetryService telemetryService) {
        this.collectorService = collectorService;
        this.telemetryService = telemetryService;
    }

    /** 6.5: starts the run (one active per firm). {@code runType}: MAIN, INTRADAY, CATCH_UP or MANUAL (default). */
    @GetMapping("/{uf}/collection-plan")
    public CollectionPlan plan(@PathVariable String uf, @RequestParam(required = false) String runType,
                               @RequestParam(required = false) String extensionVersion) {
        return collectorService.plan(uf, runType, extensionVersion);
    }

    /** The history of the runs (the ADMIN sees the firm's, the FISCAL his). */
    @GetMapping("/collection-runs")
    public CollectionRunPage runs(@RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return collectorService.runs(page, size);
    }

    /** 6.6: a block of the daily quota (atomic) and the heartbeat; the consumption for the progress panel. */
    @PostMapping("/collection-runs/{id}/quota")
    public QuotaResponse quota(@PathVariable UUID id, @RequestBody(required = false) QuotaRequest request) {
        return collectorService.quota(id, request);
    }

    /** 6.10: of up to 25 keys of a page, the ones the company does not have yet. */
    @PostMapping("/collection-runs/{id}/missing-keys")
    public MissingKeysResponse missingKeys(@PathVariable UUID id, @RequestBody MissingKeysRequest request) {
        return collectorService.missingKeys(id, request);
    }

    /** 6.11: the days a closed query covered (DONE or TOO_MANY_RESULTS). */
    @PostMapping("/collection-runs/{id}/days")
    public DaysResponse days(@PathVariable UUID id, @RequestBody DaysRequest request) {
        return collectorService.days(id, request);
    }

    /** 6.7: the end of the run with the reason and the counts; the unused quota goes back to the day. */
    @PostMapping("/collection-runs/{id}/finish")
    public CollectionRun finish(@PathVariable UUID id, @RequestBody FinishRequest request) {
        return collectorService.finish(id, request);
    }

    /** The measure of one e-Fisco session (instants, counts, closed end reason). */
    @PostMapping("/session-telemetry")
    @ResponseStatus(HttpStatus.CREATED)
    public SessionTelemetryCreated sessionTelemetry(@RequestBody SessionTelemetryRequest request) {
        return telemetryService.record(request);
    }

    /** The estimated session duration (interval, median and p90), the end reasons and the kind of expiry. */
    @GetMapping("/session-telemetry/summary")
    public SessionTelemetrySummary sessionTelemetrySummary(@RequestParam(required = false) Integer days) {
        return telemetryService.summary(days);
    }
}
