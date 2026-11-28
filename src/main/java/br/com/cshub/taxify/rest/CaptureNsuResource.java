package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.capture.NsuDTOs;
import br.com.cshub.taxify.dto.capture.PeriodRequestDTO;
import br.com.cshub.taxify.enumerated.Permission;
import br.com.cshub.taxify.security.RequiresPermission;
import br.com.cshub.taxify.service.capture.nsu.NsuPanelService;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * The NSU on the firm's capture panel (spec captura SIEG por NSU, section 6): the parallel comparison, its keys and the
 * period queue. ADMIN sees the firm, FISCAL the portfolio; a company outside it is 404. Read only.
 */
@RequiresPermission(Permission.INVOICES_SYNC)
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/capture-panel")
public class CaptureNsuResource {

    private final NsuPanelService service;

    public CaptureNsuResource(NsuPanelService service) {
        this.service = service;
    }

    /** 400 {@code error.capture.filter.invalid} ({@code invalidField}) for a bad period, type, side, page, size or sort. */
    @GetMapping("/nsu-comparison")
    public ResponseEntity<Page<NsuDTOs.ComparisonRow>> comparison(@RequestParam(required = false) String period,
                                                                  @RequestParam(required = false) UUID companyId,
                                                                  @RequestParam(required = false) String documentType,
                                                                  @RequestParam(required = false) String side,
                                                                  @RequestParam(defaultValue = "0") int page,
                                                                  @RequestParam(defaultValue = "50") int size,
                                                                  @RequestParam(required = false) String sort) {
        return ResponseEntity.ok(service.comparison(period, companyId, documentType, side, page, size, sort));
    }

    @GetMapping("/nsu-comparison/keys")
    public ResponseEntity<Page<NsuDTOs.ComparisonKey>> comparisonKeys(@RequestParam(required = false) UUID companyId,
                                                                      @RequestParam(required = false) String period,
                                                                      @RequestParam(required = false) String documentType,
                                                                      @RequestParam(required = false) String side,
                                                                      @RequestParam(required = false) String kind,
                                                                      @RequestParam(defaultValue = "0") int page,
                                                                      @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(service.comparisonKeys(companyId, period, documentType, side, kind, page, size));
    }

    /** The period queue, newest first. {@code status}: PENDING, RUNNING, DONE, FAILED; {@code origin}: the origins. */
    @GetMapping("/period-requests")
    public ResponseEntity<Page<PeriodRequestDTO>> periodRequests(@RequestParam(required = false) UUID companyId,
                                                                 @RequestParam(required = false) String status,
                                                                 @RequestParam(required = false) String origin,
                                                                 @RequestParam(defaultValue = "0") int page,
                                                                 @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(service.periodRequests(companyId, status, origin, page, size));
    }
}
