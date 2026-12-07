package br.com.cshub.taxify.dto.company;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * The A1 certificate a company uses for the SEFAZ capture - its own or, for a branch, the
 * one of another company with the same CNPJ root ({@code inherited}) - and how the last
 * capture went. {@code present=false}: none, the capture skips the company.
 */
public record CompanyCertificateDTO(
        boolean present,
        boolean inherited,
        UUID ownerCompanyId,
        String ownerCompanyName,
        String subjectName,
        String cnpj,
        @StoredIn(StoredZone.UTC) LocalDateTime validFrom,
        @StoredIn(StoredZone.UTC) LocalDateTime validUntil,
        boolean expired,
        boolean encryptionConfigured,
        /** Today's plan has note import with SEFAZ as a source - without it the capture doesn't run. */
        boolean sefazInPlan,
        SefazStatus sefaz,
        /** CT-e pela SEFAZ (CTD-RN-18, seção 7 da spec): never a text of SEFAZ. */
        CteStatus cte
) {

    /**
     * The CT-e channel of the company. {@code enabled}: {@code TAXIFY_SEFAZ_CTE_ENABLED}. Times in Recife ({@code -03:00});
     * {@code failureCode}/{@code failureMessage} of the last run that failed ({@code capture.failure.*} of the i18n);
     * {@code warningCode}/{@code warningMessage}: {@code SEFAZ_CONSUMO_INDEVIDO} of the last run, with the NSU moved by
     * SEFAZ when {@code nsuJumped}. All null except {@code enabled} while the company was never read.
     */
    public record CteStatus(
            boolean enabled,
            OffsetDateTime lastRunAt,
            String lastStatus,
            Integer lastNewDocuments,
            Integer lastEvents,
            OffsetDateTime nextQueryAt,
            String failureCode,
            String failureMessage,
            String warningCode,
            String warningMessage,
            boolean nsuJumped
    ) {
    }

    public record SefazStatus(
            @StoredIn(StoredZone.UTC) LocalDateTime lastRunAt,
            String lastStatus,
            String lastDetail,
            Integer lastNewNotes,
            Integer lastSummaries,
            @StoredIn(StoredZone.UTC) LocalDateTime nextQueryAt,
            String ultNsu,
            String maxNsu
    ) {
    }
}
