package br.com.cshub.taxify.dto.signup;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import java.time.LocalDateTime;

/**
 * The new acceptance of the terms (NSU-RN-38): {@code required} = the firm is held until an ADMIN accepts
 * {@code currentVersion}; {@code acceptedVersion}/{@code acceptedAt} (Recife) = the firm's latest acceptance;
 * {@code canAccept} = the user is an ADMIN; the links come from {@code TAXIFY_TERMS_URL}, {@code TAXIFY_PRIVACY_URL}
 * and {@code TAXIFY_DPA_URL}.
 */
public record TermsAcceptanceDTO(boolean required, String currentVersion, String acceptedVersion, @StoredIn(StoredZone.RECIFE) LocalDateTime acceptedAt,
                                 boolean canAccept, String termsUrl, String privacyUrl, String dpaUrl) {

    /** {@code POST /terms-acceptance} body. */
    public record Accept(String termsVersion) {
    }
}
