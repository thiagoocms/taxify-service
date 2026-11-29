package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.domain.capture.nsu.NsuRange;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * A provider that delivers documents by a sequential cursor (NSU-RN-01; the {@code CursorStrategy} of the phase P in
 * its minimal form). The core never names the provider (FD-RN-41): the SIEG implements this in
 * {@code integration/sieg}. Every call is synchronous, outside any transaction (C1), and already counted in its lane
 * by the caller. Failures are {@link CursorProviderException} with a code of the closed list - never the provider's
 * text.
 */
public interface CursorCaptureProvider {

    /** The provider key ({@code fiscal_document_sources.source}, {@code firm_capture_providers.provider_key}). */
    String providerKey();

    /** The NSUs the provider has now for the credential. */
    NsuRange range(String credential);

    /**
     * The range with a short wait - the validation of a key being saved (N2-RN-16a), inside a request. A timeout is
     * {@code PROVIDER_UNAVAILABLE}. By default the same as {@link #range(String)}.
     */
    default NsuRange range(String credential, Duration timeout) {
        return range(credential);
    }

    /** The XMLs of up to 50 NSUs (one per NSU found, in no promised order), read in memory. */
    List<byte[]> batch(String credential, List<Long> numbers);

    /** The XML of one NSU; empty when the provider has none for it. */
    Optional<byte[]> single(String credential, long number);
}
