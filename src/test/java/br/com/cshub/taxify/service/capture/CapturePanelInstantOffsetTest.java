package br.com.cshub.taxify.service.capture;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** The NSU's {@code lastSuccessAt} (an instant kept in UTC) is shown with the offset of Recife, like the panel's other times. */
class CapturePanelInstantOffsetTest {

    @Test
    void anInstantOfTheStreamIsShownInRecifeWithoutChangingIt() {
        Instant success = Instant.parse("2026-11-27T13:15:30Z");

        assertThat(CapturePanelQueryService.offset(success)).hasToString("2026-11-27T10:15:30-03:00");
        assertThat(CapturePanelQueryService.offset(success).toInstant()).isEqualTo(success);
        // the same format as a time of Recife of the panel
        assertThat(CapturePanelQueryService.offset(LocalDateTime.of(2026, 11, 27, 10, 15, 30)))
                .isEqualTo(CapturePanelQueryService.offset(success));
        assertThat(CapturePanelQueryService.offset((Instant) null)).isNull();
    }
}
