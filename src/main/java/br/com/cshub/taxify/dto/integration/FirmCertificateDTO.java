package br.com.cshub.taxify.dto.integration;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import java.time.LocalDateTime;

/**
 * The accountant's e-CPF of the firm, as the screen sees it - never the file or the password, the CPF masked -
 * and how the last e-Fisco sync went. {@code present=false}: none, the e-Fisco sync doesn't run.
 */
public record FirmCertificateDTO(
        boolean present,
        String holder,
        String cpf,
        @StoredIn(StoredZone.UTC) LocalDateTime validFrom,
        @StoredIn(StoredZone.UTC) LocalDateTime validUntil,
        boolean expired,
        @StoredIn(StoredZone.UTC) LocalDateTime lastSyncAt,
        String lastSyncStatus,
        String lastSyncDetail
) {
}
