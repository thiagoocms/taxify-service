package br.com.cshub.taxify.dto.capture;

import br.com.cshub.taxify.enumerated.SyncNowNotApplicableReason;
import br.com.cshub.taxify.enumerated.SyncNowSource;
import br.com.cshub.taxify.enumerated.SyncNowSourceStatus;

import java.time.OffsetDateTime;

/**
 * One line of {@code sources} in the answer of "Sincronizar agora" (spec 2026-12-03, section 6). {@code retryAt} in
 * Recife with the offset (WAITING); {@code notApplicableReason} only with NOT_APPLICABLE; {@code code} the error code of
 * the SIEG's refusal or {@code error.capture.syncnow.busy}. Never a CNPJ, key, count of notes or provider text.
 */
public record SyncNowSourceDTO(SyncNowSource source, SyncNowSourceStatus status, OffsetDateTime retryAt,
                               SyncNowNotApplicableReason notApplicableReason, String code) {

    public static SyncNowSourceDTO started(SyncNowSource source) {
        return new SyncNowSourceDTO(source, SyncNowSourceStatus.STARTED, null, null, null);
    }

    public static SyncNowSourceDTO alreadyRunning(SyncNowSource source) {
        return new SyncNowSourceDTO(source, SyncNowSourceStatus.ALREADY_RUNNING, null, null, null);
    }

    public static SyncNowSourceDTO waiting(SyncNowSource source, OffsetDateTime retryAt, String code) {
        return new SyncNowSourceDTO(source, SyncNowSourceStatus.WAITING, retryAt, null, code);
    }

    public static SyncNowSourceDTO notApplicable(SyncNowSource source, SyncNowNotApplicableReason reason, String code) {
        return new SyncNowSourceDTO(source, SyncNowSourceStatus.NOT_APPLICABLE, null, reason, code);
    }

    public static SyncNowSourceDTO refused(SyncNowSource source, String code) {
        return new SyncNowSourceDTO(source, SyncNowSourceStatus.REFUSED, null, null, code);
    }

    public boolean notApplicable() {
        return status == SyncNowSourceStatus.NOT_APPLICABLE;
    }
}
