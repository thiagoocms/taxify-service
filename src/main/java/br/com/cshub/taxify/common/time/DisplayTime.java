package br.com.cshub.taxify.common.time;

import br.com.cshub.taxify.config.ClockConfig;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * Every time shown to the user (screen, PDF, report, e-mail) is in Recife (UTC-3). Storage does not change: this only
 * converts at the edge, from the zone the value was stored in.
 */
public final class DisplayTime {

    public static final ZoneId ZONE = ClockConfig.RECIFE;

    private DisplayTime() {
    }

    /** The current moment as the local time of Recife, for texts of PDFs and e-mails built without a Clock. */
    public static LocalDateTime nowRecife() {
        return LocalDateTime.now(ZONE);
    }

    /** A local time stored by the JVM clock (UTC) as the local time of Recife. */
    public static LocalDateTime utcToRecife(LocalDateTime utc) {
        return utc == null ? null : utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(ZONE).toLocalDateTime();
    }

    /** A local time stored in the given zone, as an offset date-time in Recife; SOURCE has no instant and gives null. */
    public static OffsetDateTime toRecifeOffset(LocalDateTime stored, StoredZone zone) {
        if (stored == null || zone == StoredZone.SOURCE) {
            return null;
        }
        ZoneId from = zone == StoredZone.UTC ? ZoneOffset.UTC : ZONE;
        return stored.atZone(from).withZoneSameInstant(ZONE).toOffsetDateTime();
    }

    /** The same instant with the offset of Recife. */
    public static OffsetDateTime toRecifeOffset(OffsetDateTime value) {
        return value == null ? null : value.atZoneSameInstant(ZONE).toOffsetDateTime();
    }
}
