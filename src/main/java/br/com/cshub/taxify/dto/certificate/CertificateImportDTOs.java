package br.com.cshub.taxify.dto.certificate;

import br.com.cshub.taxify.enumerated.CertificateImportResult;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Contract of the bulk A1 certificate import (spec 2026-12-02-importacao-certificados-a1-em-lote, section 6). The
 * request carries the .pfx in base64 and the password: neither is ever printed ({@link ItemRequest#toString()}), and the
 * file name is never sent (CI-RN-04).
 */
public final class CertificateImportDTOs {

    private CertificateImportDTOs() {
    }

    /** {@code GET /certificate-imports/settings}: answers even with the feature off. */
    public record Settings(boolean enabled, boolean encryptionConfigured, int maxFilesPerRequest, int maxFilesPerBatch,
                           int maxFileSizeBytes, int expiringWarningDays, boolean allowWithoutEncryptionKey) {
    }

    /** One file: {@code ref} is the position on the screen, chosen by the front. */
    public record ItemRequest(Integer ref, String contentBase64, String password, UUID targetCompanyId) {
        @Override
        public String toString() {
            return "ItemRequest[ref=" + ref + "]";
        }
    }

    /** Body of {@code /preview} and {@code /{batchId}/items}. */
    public record Request(List<ItemRequest> items) {
        @Override
        public String toString() {
            return "Request[items=" + (items == null ? 0 : items.size()) + "]";
        }
    }

    /** Body of {@code POST /certificate-imports}. */
    public record StartRequest(Integer expectedFiles) {
    }

    public record StartResponse(UUID batchId, OffsetDateTime startedAt) {
    }

    /** What was read from the file; {@code cnpj} is null for an e-CPF. */
    public record CertificateInfo(String cnpj, String holderName, OffsetDateTime validFrom, OffsetDateTime validUntil,
                                  boolean expiringSoon) {
    }

    public record CompanyInfo(UUID id, String name, String cnpj) {
    }

    /** {@code source}: {@code OWN}, {@code HEAD_OFFICE} (uses the head office's, by the CNPJ root) or {@code NONE}. */
    public record Current(OffsetDateTime validUntil, String source) {
    }

    public record ItemResult(int ref, CertificateImportResult result, CertificateInfo certificate, CompanyInfo company,
                             Current current, List<CompanyInfo> sameRootCompanies, String message) {
    }

    /** {@code items} in the order of the request; {@code summary} always with every result. */
    public record Response(List<ItemResult> items, Map<CertificateImportResult, Integer> summary) {
    }

    public record Batch(UUID batchId, String userName, OffsetDateTime startedAt, OffsetDateTime finishedAt, String status,
                        int expectedFiles, int processedFiles, Map<CertificateImportResult, Integer> summary) {
    }

    public record BatchPage(List<Batch> content, int page, int size, long totalElements, int totalPages) {
    }
}
