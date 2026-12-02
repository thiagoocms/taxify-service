package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.Batch;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.BatchPage;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.Request;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.Response;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.Settings;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.StartRequest;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.StartResponse;
import br.com.cshub.taxify.enumerated.Permission;
import br.com.cshub.taxify.security.AdminOnly;
import br.com.cshub.taxify.security.RequiresPermission;
import br.com.cshub.taxify.service.certificate.CertificateImportService;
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
 * Bulk import of A1 certificates (spec 2026-12-02-importacao-certificados-a1-em-lote, section 6). Only the firm's ADMIN.
 * The POST routes carry no {@code @ReadOnlyOperation}: a blocked firm neither checks nor imports (403); the history and
 * the settings are reads. The .pfx and the password travel in the JSON body, never in the URL.
 */
@AdminOnly
@RequiresPermission(Permission.COMPANIES_VIEW)
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/certificate-imports")
public class CertificateImportResource {

    private final CertificateImportService service;

    public CertificateImportResource(CertificateImportService service) {
        this.service = service;
    }

    @GetMapping("/settings")
    public Settings settings() {
        return service.settings();
    }

    @PostMapping("/preview")
    public Response preview(@RequestBody Request request) {
        return service.preview(request);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public StartResponse start(@RequestBody StartRequest request) {
        return service.start(request);
    }

    @PostMapping("/{batchId}/items")
    public Response importItems(@PathVariable UUID batchId, @RequestBody Request request) {
        return service.importItems(batchId, request);
    }

    @PostMapping("/{batchId}/finish")
    public Batch finish(@PathVariable UUID batchId) {
        return service.finish(batchId);
    }

    @GetMapping
    public BatchPage history(@RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return service.history(page, size);
    }
}
