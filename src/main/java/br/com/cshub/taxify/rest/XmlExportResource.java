package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.export.XmlExportLimitsDTO;
import br.com.cshub.taxify.dto.fiscalxml.ServiceInvoiceDTOs;
import br.com.cshub.taxify.dto.fiscalxml.XmlSearchFilterDTO;
import br.com.cshub.taxify.enumerated.Permission;
import br.com.cshub.taxify.security.ReadOnlyOperation;
import br.com.cshub.taxify.security.RequiresPermission;
import br.com.cshub.taxify.service.fiscaldocument.TransportDocumentQueryService;
import br.com.cshub.taxify.service.xmlexport.PreparedXmlExport;
import br.com.cshub.taxify.service.xmlexport.XmlExportService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;

/**
 * The XML ZIP of the lists of NF-e/NFC-e, CT-e and NFS-e, with the filters of the screen (spec 2026-12-02). The ZIP is
 * written straight to the response, a file at a time - never whole in memory (EXZ-RN-11); the refusals (422/429) are
 * decided before the first byte, so they leave as the usual JSON error. A read-only firm exports too (it is a read).
 */
@RequiresPermission(Permission.INVOICES_VIEW)
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1)
public class XmlExportResource {

    static final String TOTAL_HEADER = "X-Export-Total";
    static final String WITHOUT_XML_HEADER = "X-Export-Without-Xml";

    private final XmlExportService service;

    public XmlExportResource(XmlExportService service) {
        this.service = service;
    }

    /** The same body as {@code POST /integrations/xmls}; page and sort of the body are ignored. */
    @ReadOnlyOperation
    @PostMapping("/integrations/xmls/zip")
    public void exportNotes(@Valid @RequestBody XmlSearchFilterDTO filter, HttpServletResponse response) {
        stream(service.notes(filter), response);
    }

    /** The same query string as {@code GET /transport-documents}; {@code page}, {@code size} and {@code sort} are ignored. */
    @GetMapping("/transport-documents/zip")
    public void exportTransport(@RequestParam(required = false) String companyId,
                                @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate issuedFrom,
                                @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate issuedTo,
                                @RequestParam(required = false) List<String> roles,
                                @RequestParam(required = false) String status,
                                @RequestParam(required = false) String nfeAccessKey,
                                @RequestParam(required = false) String search,
                                @RequestParam(required = false) String source,
                                HttpServletResponse response) {
        stream(service.transport(new TransportDocumentQueryService.Filter(companyId, issuedFrom, issuedTo, roles, status,
                nfeAccessKey, search, 0, 1, null, source)), response);
    }

    /** The same body as {@code POST /notas-servico/buscar}; {@code page} and {@code size} are ignored. */
    @ReadOnlyOperation
    @PostMapping("/notas-servico/zip")
    public void exportServiceInvoices(@Valid @RequestBody ServiceInvoiceDTOs.Filter filter, HttpServletResponse response) {
        stream(service.serviceInvoices(filter), response);
    }

    /** What the front needs to disable the export button without calling it (EXZ-RN-16). */
    @GetMapping("/exports/xml/limits")
    public ResponseEntity<XmlExportLimitsDTO> limits() {
        return ResponseEntity.ok(service.limits());
    }

    private static void stream(PreparedXmlExport export, HttpServletResponse response) {
        try {
            response.setContentType("application/zip");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + export.fileName() + "\"");
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            response.setHeader(TOTAL_HEADER, String.valueOf(export.total()));
            response.setHeader(WITHOUT_XML_HEADER, String.valueOf(export.withoutXml()));
            response.flushBuffer(); // the headers leave before the first file is read
            export.writeTo(response.getOutputStream());
        } catch (IOException clientGone) {
            // EXZ-RN-18: the browser left or the connection fell mid-stream; writeTo already logged it
        } catch (RuntimeException failure) {
            if (!response.isCommitted()) {
                throw failure; // still no 200 on the wire: the usual JSON error
            }
            // after the 200 there is no way to answer with JSON; writeTo logged xml.export.aborted
        } finally {
            export.release(); // the slot comes back whatever happened (idempotent)
        }
    }
}
