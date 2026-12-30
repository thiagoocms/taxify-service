package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.dto.capture.PeriodRequestQueuedDTO;
import br.com.cshub.taxify.service.capture.period.PeriodRequestService;
import br.com.cshub.taxify.security.ReadOnlyOperation;
import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.fiscalxml.ServiceInvoiceDTOs;
import br.com.cshub.taxify.enumerated.Permission;
import br.com.cshub.taxify.security.RequiresPermission;
import br.com.cshub.taxify.service.NfsePdfService;
import br.com.cshub.taxify.service.NfseReportService;
import br.com.cshub.taxify.service.ServiceInvoiceQueryService;
import br.com.cshub.taxify.service.ServiceInvoiceService;
import br.com.cshub.taxify.validation.CompanyValidation;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.LinkedHashMap;
import org.springframework.http.HttpStatus;

/** Service invoices (NFS-e) of a company: list, totals, one note, its XML and a SIEG fetch for a period. */
@RequiresPermission(Permission.INVOICES_VIEW)
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/notas-servico")
public class ServiceInvoiceResource {

    private static final Logger log = LoggerFactory.getLogger(ServiceInvoiceResource.class);
    /** Companies with a manual SIEG fetch running - a second click doesn't double it. */
    private final Set<UUID> fetching = ConcurrentHashMap.newKeySet();

    private final ServiceInvoiceQueryService queryService;
    private final ServiceInvoiceService service;
    private final CompanyValidation companyValidation;

    /** The period queue (NSU-RN-28); null = the background fetch of before. */
    private PeriodRequestService periodRequests;

    @Autowired(required = false)
    public void setPeriodRequests(PeriodRequestService periodRequests) {
        this.periodRequests = periodRequests;
    }

    private final NfsePdfService pdfService;
    private final NfseReportService reportService;

    public ServiceInvoiceResource(ServiceInvoiceQueryService queryService, ServiceInvoiceService service,
                                  CompanyValidation companyValidation, NfsePdfService pdfService,
                                  NfseReportService reportService) {
        this.pdfService = pdfService;
        this.reportService = reportService;
        this.queryService = queryService;
        this.service = service;
        this.companyValidation = companyValidation;
    }

    @ReadOnlyOperation
    @PostMapping("/buscar")
    public ResponseEntity<Page<ServiceInvoiceDTOs.Summary>> search(@Valid @RequestBody ServiceInvoiceDTOs.Filter filter) {
        return ResponseEntity.ok(queryService.search(filter));
    }

    @ReadOnlyOperation
    @PostMapping("/totais")
    public ResponseEntity<ServiceInvoiceDTOs.Totals> totals(@Valid @RequestBody ServiceInvoiceDTOs.Filter filter) {
        return ResponseEntity.ok(queryService.totals(filter));
    }

    /** NFS-e report of a company and period (spec 2026-12-30, NR): a read, so a read-only firm gets it too. */
    @GetMapping("/relatorio.pdf")
    public ResponseEntity<byte[]> report(@RequestParam(required = false) String companyId,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dataEmissaoInicio,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dataEmissaoFim) {
        NfseReportService.GeneratedReport report = reportService.generate(companyId, dataEmissaoInicio, dataEmissaoFim);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + report.fileName() + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.APPLICATION_PDF)
                .body(report.content());
    }

    @GetMapping("/{id}")
    public ResponseEntity<ServiceInvoiceDTOs.Detail> detail(@PathVariable UUID id) {
        return ResponseEntity.ok(queryService.detail(id));
    }

    /** The NFS-e as a PDF made from its stored XML (spec 2026-12-30, NP): a reading copy, never the NFS-e itself. */
    @GetMapping("/{id}/pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable UUID id) {
        NfsePdfService.NfsePdf pdf = pdfService.generate(id);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + pdf.fileName() + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf.content());
    }

    @GetMapping("/{id}/xml")
    public ResponseEntity<byte[]> xml(@PathVariable UUID id) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"nfse-" + id + ".xml\"")
                .contentType(MediaType.APPLICATION_XML)
                .body(queryService.xml(id));
    }

    /**
     * Fetches the company's NFS-e of the period from SIEG in the background (SIEG allows 2 requests a
     * minute, so a long period takes a while); the daily sync keeps the recent weeks up to date anyway.
     */
    @RequiresPermission(Permission.INVOICES_SYNC)
    @PostMapping("/sincronizar")
    public ResponseEntity<Map<String, Object>> fetch(@RequestParam String companyId,
                                                     @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate inicio,
                                                     @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fim) {
        if (periodRequests != null && periodRequests.queueEnabled()) {
            // NSU-RN-28: the months go to the period queue (202), with the old "iniciado" kept for one release
            PeriodRequestQueuedDTO queued = periodRequests.requestManual(companyId, inicio, fim, null,
                    PeriodRequestService.DocumentType.NFSE);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("requestId", queued.requestId());
            body.put("tasks", queued.tasks());
            body.put("position", queued.position());
            body.put("estimatedAt", queued.estimatedAt());
            body.put("iniciado", true);
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(body);
        }
        UUID id = companyValidation.checkExist(UUID.fromString(companyId.strip())).getId();
        if (!fetching.add(id)) {
            return ResponseEntity.ok(Map.of("iniciado", false));
        }
        Thread.ofVirtual().name("nfse-fetch-" + id).start(() -> {
            try {
                service.syncFromSieg(id, inicio, fim);
            } catch (RuntimeException e) {
                log.warn("Manual NFS-e fetch failed for company {}", id, e);
            } finally {
                fetching.remove(id);
            }
        });
        return ResponseEntity.ok(Map.of("iniciado", true));
    }
}
