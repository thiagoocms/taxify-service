package br.com.cshub.taxify.domain.certificate;

import java.time.LocalDateTime;
import java.util.UUID;

/** A stored certificate without the secrets: what the bulk import checks needs of it (one query per request). */
public record CertificateSummary(UUID companyId, String cnpj, String fingerprint, LocalDateTime validFrom,
                                 LocalDateTime validUntil) {
}
