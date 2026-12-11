package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.Accumulator;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.AccumulatorCreate;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.AccumulatorUpdate;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.Filter;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.History;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.Preview;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.Settings;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.XmlPreview;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.XmlRequest;
import br.com.cshub.taxify.enumerated.Permission;
import br.com.cshub.taxify.security.ReadOnlyOperation;
import br.com.cshub.taxify.security.RequiresPermission;
import br.com.cshub.taxify.service.dominioexport.DominioAccumulatorService;
import br.com.cshub.taxify.service.dominioexport.DominioExportGate;
import br.com.cshub.taxify.service.dominioexport.DominioExportHistoryService;
import br.com.cshub.taxify.service.dominioexport.DominioExportService;
import br.com.cshub.taxify.service.dominioexport.DominioPreviewService;
import br.com.cshub.taxify.service.dominioexport.DominioXmlExportService;
import br.com.cshub.taxify.service.dominioexport.DominioXmlPreviewService;
import br.com.cshub.taxify.service.dominioexport.PreparedDominioExport;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.List;

/**
 * The export of the NF-e entries to the Domínio (spec 2026-12-07, section 6). With the key off every route but
 * {@code /settings} is a 404 {@code error.dominioExport.disabled}. Reading (settings, preview, export, history) is
 * {@code INVOICES_VIEW} and stays open to a read-only firm; the accumulators are {@code FISCAL_RULES_VIEW} /
 * {@code FISCAL_RULES_MANAGE}, and the firm's own mappings are the ADMIN's (DOM-RN-30, checked in the service).
 */
@RequiresPermission(Permission.INVOICES_VIEW)
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/dominio-exports")
public class DominioExportResource {

    static final String EXPORT_ID_HEADER = "X-Export-Id";
    static final String NOTES_HEADER = "X-Export-Notes";
    static final String ITEMS_HEADER = "X-Export-Items";
    static final String EXCLUDED_HEADER = "X-Export-Excluded";
    static final String MIRRORED_NOTES_HEADER = "X-Export-Mirrored-Notes";
    static final String MIRRORED_ITEMS_HEADER = "X-Export-Mirrored-Items";

    private final DominioExportGate gate;
    private final DominioPreviewService previewService;
    private final DominioExportService exportService;
    private final DominioExportHistoryService historyService;
    private final DominioAccumulatorService accumulatorService;
    private final DominioXmlPreviewService xmlPreviewService;
    private final DominioXmlExportService xmlExportService;

    public DominioExportResource(DominioExportGate gate, DominioPreviewService previewService, DominioExportService exportService,
                                 DominioExportHistoryService historyService, DominioAccumulatorService accumulatorService,
                                 DominioXmlPreviewService xmlPreviewService, DominioXmlExportService xmlExportService) {
        this.xmlPreviewService = xmlPreviewService;
        this.xmlExportService = xmlExportService;
        this.gate = gate;
        this.previewService = previewService;
        this.exportService = exportService;
        this.historyService = historyService;
        this.accumulatorService = accumulatorService;
    }

    /** The only route that answers with the key off: {@code {"enabled": false}}. */
    @GetMapping("/settings")
    public ResponseEntity<Settings> settings() {
        return ResponseEntity.ok(previewService.settings());
    }

    @ReadOnlyOperation
    @PostMapping("/preview")
    public ResponseEntity<Preview> preview(@Valid @RequestBody Filter filter) {
        return ResponseEntity.ok(previewService.preview(filter));
    }

    /** The ZIP (TXT + memories + notes left out + read-me); the refusals leave as the usual JSON error before any byte. */
    @ReadOnlyOperation
    @PostMapping
    public void export(@Valid @RequestBody Filter filter, HttpServletResponse response) throws IOException {
        try (PreparedDominioExport export = exportService.export(filter)) {
            response.setContentType("application/zip");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + export.fileName() + "\"");
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            if (export.exportId() != null) {
                response.setHeader(EXPORT_ID_HEADER, export.exportId().toString());
            }
            response.setHeader(NOTES_HEADER, String.valueOf(export.notes()));
            response.setHeader(ITEMS_HEADER, String.valueOf(export.items()));
            response.setHeader(EXCLUDED_HEADER, String.valueOf(export.excluded()));
            response.setContentLengthLong(export.size());
            export.writeTo(response.getOutputStream());
        }
    }

    /** Spec 2026-12-10: the XML with the mirror CFOP for the Importação Padrão. Reads only the database. */
    @ReadOnlyOperation
    @PostMapping("/xml/preview")
    public ResponseEntity<XmlPreview> xmlPreview(@Valid @RequestBody XmlRequest request) {
        return ResponseEntity.ok(xmlPreviewService.preview(request));
    }

    /** The ZIP of the XMLs (rectified ones with the mirror CFOP) + CSVs + read-me; refusals leave as JSON before any byte. */
    @ReadOnlyOperation
    @PostMapping("/xml")
    public void exportXml(@Valid @RequestBody XmlRequest request, HttpServletResponse response) throws IOException {
        try (PreparedDominioExport export = xmlExportService.export(request)) {
            response.setContentType("application/zip");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + export.fileName() + "\"");
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            if (export.exportId() != null) {
                response.setHeader(EXPORT_ID_HEADER, export.exportId().toString());
            }
            response.setHeader(NOTES_HEADER, String.valueOf(export.notes()));
            response.setHeader(MIRRORED_NOTES_HEADER, String.valueOf(export.mirroredNotes()));
            response.setHeader(MIRRORED_ITEMS_HEADER, String.valueOf(export.items()));
            response.setHeader(EXCLUDED_HEADER, String.valueOf(export.excluded()));
            response.setContentLengthLong(export.size());
            export.writeTo(response.getOutputStream());
        }
    }

    @GetMapping
    public ResponseEntity<Page<History>> history(@RequestParam String companyId, @RequestParam(required = false) Integer page,
                                                 @RequestParam(required = false) Integer size) {
        gate.requireEnabled();
        return ResponseEntity.ok(historyService.list(companyId, page, size));
    }

    // ------------------------------------------------------------------ accumulators (6.5)

    @RequiresPermission(Permission.FISCAL_RULES_VIEW)
    @GetMapping("/accumulators")
    public ResponseEntity<List<Accumulator>> accumulators(@RequestParam(required = false) String companyId) {
        gate.requireEnabled();
        return ResponseEntity.ok(accumulatorService.list(companyId));
    }

    @RequiresPermission(Permission.FISCAL_RULES_MANAGE)
    @PostMapping("/accumulators")
    public ResponseEntity<Accumulator> createAccumulator(@RequestBody AccumulatorCreate request) {
        gate.requireEnabled();
        return ResponseEntity.status(HttpStatus.CREATED).body(accumulatorService.create(request));
    }

    @RequiresPermission(Permission.FISCAL_RULES_MANAGE)
    @PutMapping("/accumulators/{id}")
    public ResponseEntity<Accumulator> updateAccumulator(@PathVariable String id, @RequestBody AccumulatorUpdate request) {
        gate.requireEnabled();
        return ResponseEntity.ok(accumulatorService.update(id, request));
    }

    @RequiresPermission(Permission.FISCAL_RULES_MANAGE)
    @DeleteMapping("/accumulators/{id}")
    public ResponseEntity<Void> deleteAccumulator(@PathVariable String id) {
        gate.requireEnabled();
        accumulatorService.delete(id);
        return ResponseEntity.noContent().build();
    }
}
