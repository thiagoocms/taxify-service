package br.com.cshub.taxify.dto.fiscalxml;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import java.time.LocalDateTime;

/** One SEFAZ event of a note, as the detail screen shows it. */
public record FiscalXmlEventDTO(
        String type,
        String description,
        int sequence,
        @StoredIn(StoredZone.SOURCE) LocalDateTime eventAt,
        String protocol,
        String text,
        boolean registered
) {
}
