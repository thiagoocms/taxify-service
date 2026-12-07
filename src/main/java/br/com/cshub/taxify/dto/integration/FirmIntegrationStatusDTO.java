package br.com.cshub.taxify.dto.integration;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import br.com.cshub.taxify.enumerated.IntegrationType;

import java.time.LocalDateTime;

/**
 * What the front-end sees of one integration - never the credential itself.
 *
 * @param apiKeyBased       configured by pasting an API key (SIEG, Acessórias) instead of an OAuth login
 * @param apiKeyHint        masked key ("••••1234") when one is set
 * @param validation        N2-RN-16a: {@code VALID}, {@code INVALID}, {@code UNVERIFIED}, or null (never validated)
 * @param validatedAt       when the key was last validated (Recife)
 * @param providerDocuments the documents of the provider's account at the validation (SIEG: last - first NSU + 1)
 */
public record FirmIntegrationStatusDTO(
        IntegrationType type,
        boolean apiKeyBased,
        boolean configured,
        String apiKeyHint,
        @StoredIn(StoredZone.UTC) LocalDateTime connectedAt,
        @StoredIn(StoredZone.UTC) LocalDateTime lastSyncAt,
        String validation,
        @StoredIn(StoredZone.RECIFE) LocalDateTime validatedAt,
        Long providerDocuments
) {

    public FirmIntegrationStatusDTO(IntegrationType type, boolean apiKeyBased, boolean configured, String apiKeyHint,
                                    @StoredIn(StoredZone.UTC) LocalDateTime connectedAt, @StoredIn(StoredZone.UTC) LocalDateTime lastSyncAt) {
        this(type, apiKeyBased, configured, apiKeyHint, connectedAt, lastSyncAt, null, null, null);
    }
}
