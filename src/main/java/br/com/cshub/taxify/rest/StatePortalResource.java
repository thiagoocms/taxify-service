package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.CoveragePage;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.ImportHistoryPage;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.ImportResult;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.LinkedList;
import br.com.cshub.taxify.dto.stateportal.StatePortalDTOs.RefreshResponse;
import br.com.cshub.taxify.enumerated.Permission;
import br.com.cshub.taxify.security.AdminOnly;
import br.com.cshub.taxify.security.RequiresPermission;
import br.com.cshub.taxify.service.stateportal.StatePortalImportService;
import br.com.cshub.taxify.service.stateportal.StatePortalLinkedService;
import br.com.cshub.taxify.service.stateportal.StatePortalQueryService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

/**
 * Captura das saídas nos portais estaduais (spec 2026-12-04-captura-saidas-por-uf, section 6): the import of the portal's
 * ZIPs (6.1, also used by the collector extension with {@code X-Taxify-Collection-Run}), the coverage per company (6.2),
 * the import history (6.3) and the linked list (6.8). ADMIN and FISCAL (the portfolio); the refresh of the linked list
 * is the ADMIN's. A blocked firm only reads (the POSTs answer 403).
 */
@RequiresPermission(Permission.INVOICES_SYNC)
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/integrations/state-portal")
public class StatePortalResource {

    public static final String RUN_HEADER = "X-Taxify-Collection-Run";

    private final StatePortalImportService importService;
    private final StatePortalQueryService queryService;
    private final StatePortalLinkedService linkedService;

    public StatePortalResource(StatePortalImportService importService, StatePortalQueryService queryService,
                               StatePortalLinkedService linkedService) {
        this.importService = importService;
        this.queryService = queryService;
        this.linkedService = linkedService;
    }

    /** 6.1 / 6.9: multipart {@code files} (one or more ZIP/XML). */
    @PostMapping(value = "/{uf}/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ImportResult importFiles(@PathVariable String uf,
                                    @RequestParam(value = "files", required = false) List<MultipartFile> files,
                                    @RequestHeader(value = RUN_HEADER, required = false) UUID collectionRunId) {
        return importService.importFiles(uf, files, collectionRunId);
    }

    /** 6.2 */
    @GetMapping("/coverage")
    public CoveragePage coverage(@RequestParam(defaultValue = "PE") String uf, @RequestParam(required = false) String status,
                                 @RequestParam(required = false) String model, @RequestParam(required = false) UUID companyId,
                                 @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return queryService.coverage(uf, status, model, companyId, page, size);
    }

    /** 6.3: the ADMIN sees every import of the firm; the FISCAL only his. */
    @GetMapping("/imports")
    public ImportHistoryPage imports(@RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return queryService.imports(page, size);
    }

    /** 6.8 */
    @GetMapping("/{uf}/linked")
    public LinkedList linked(@PathVariable String uf) {
        return linkedService.linked(uf);
    }

    /** 6.8: 202 STARTED or ALREADY_RUNNING. */
    @AdminOnly
    @PostMapping("/{uf}/linked/refresh")
    public ResponseEntity<RefreshResponse> refreshLinked(@PathVariable String uf) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(linkedService.refresh(uf));
    }
}
