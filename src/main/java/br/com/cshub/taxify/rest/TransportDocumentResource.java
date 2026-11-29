package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.transport.TransportDocumentDTOs;
import br.com.cshub.taxify.enumerated.Permission;
import br.com.cshub.taxify.security.RequiresPermission;
import br.com.cshub.taxify.service.fiscaldocument.TransportDocumentQueryService;
import org.springframework.data.domain.Page;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The CT-e screens (NSU-RN-32, section 6.1): the list of a company and period, the detail and the CT-e of a note. The
 * XML is the notes' route ({@code GET /integrations/xmls/{id}/xml}, which already takes a CT-e). Read only; 404 outside
 * the user's portfolio.
 */
@RequiresPermission(Permission.INVOICES_VIEW)
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1)
public class TransportDocumentResource {

    private final TransportDocumentQueryService service;

    public TransportDocumentResource(TransportDocumentQueryService service) {
        this.service = service;
    }

    /** 400 {@code error.transport.filter.invalid} with {@code invalidField}; {@code source}: SIEG, SEFAZ_DFE or UPLOAD (CTD-RN-15). */
    @GetMapping("/transport-documents")
    public ResponseEntity<Page<TransportDocumentDTOs.Summary>> list(
            @RequestParam(required = false) String companyId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate issuedFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate issuedTo,
            @RequestParam(required = false) List<String> roles,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String nfeAccessKey,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String source,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            @RequestParam(required = false) String sort) {
        return ResponseEntity.ok(service.list(new TransportDocumentQueryService.Filter(companyId, issuedFrom, issuedTo, roles, status,
                nfeAccessKey, search, page, size, sort, source)));
    }

    /** 404 {@code error.transport.document.not.found}. */
    @GetMapping("/transport-documents/{id}")
    public ResponseEntity<TransportDocumentDTOs.Detail> detail(@PathVariable UUID id) {
        return ResponseEntity.ok(service.detail(id));
    }

    @GetMapping("/integrations/xmls/{id}/transport-documents")
    public ResponseEntity<List<TransportDocumentDTOs.Summary>> ofNote(@PathVariable UUID id) {
        return ResponseEntity.ok(service.ofNote(id));
    }
}
