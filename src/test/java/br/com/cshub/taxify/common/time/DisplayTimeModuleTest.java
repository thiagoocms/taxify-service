package br.com.cshub.taxify.common.time;

import br.com.cshub.taxify.dto.invoice.InvoiceAuditLogDTO;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/** Every moment goes out with the offset of Recife (-03:00), converted from the zone it is stored in. */
class DisplayTimeModuleTest {

    private final ObjectMapper mapper = JsonMapper.builder().addModule(new DisplayTimeModule()).build();

    record Sample(
            @StoredIn(StoredZone.UTC) LocalDateTime utcField,
            @StoredIn(StoredZone.RECIFE) LocalDateTime recifeField,
            @StoredIn(StoredZone.SOURCE) LocalDateTime sourceField,
            LocalDateTime createdDate,
            LocalDateTime unmarked,
            OffsetDateTime offsetField) {
    }

    @Test
    void aUtcFieldIsShownThreeHoursEarlierWithTheRecifeOffset() throws Exception {
        JsonNode json = write(new Sample(LocalDateTime.of(2026, 12, 7, 13, 35), null, null, null, null, null));

        assertThat(json.get("utcField").asString()).isEqualTo("2026-12-07T10:35:00-03:00");
    }

    @Test
    void aRecifeFieldKeepsItsClockTimeAndGetsTheOffset() throws Exception {
        JsonNode json = write(new Sample(null, LocalDateTime.of(2026, 12, 7, 10, 35), null, null, null, null));

        assertThat(json.get("recifeField").asString()).isEqualTo("2026-12-07T10:35:00-03:00");
    }

    @Test
    void aUtcFieldAcrossMidnightChangesTheDay() throws Exception {
        JsonNode json = write(new Sample(LocalDateTime.of(2026, 12, 8, 1, 5), null, null, null, null, null));

        assertThat(json.get("utcField").asString()).isEqualTo("2026-12-07T22:05:00-03:00");
    }

    @Test
    void theTimeOfTheNoteItselfGoesOutUnchanged() throws Exception {
        JsonNode json = write(new Sample(null, null, LocalDateTime.of(2026, 12, 7, 10, 35, 12), null, LocalDateTime.of(2026, 12, 7, 10, 35), null));

        assertThat(json.get("sourceField").asString()).isEqualTo("2026-12-07T10:35:12");
        assertThat(json.get("unmarked").asString()).isEqualTo("2026-12-07T10:35:00");
    }

    @Test
    void theAuditingColumnsAreUtcEvenWithoutTheMark() throws Exception {
        JsonNode json = write(new Sample(null, null, null, LocalDateTime.of(2026, 12, 7, 13, 35), null, null));

        assertThat(json.get("createdDate").asString()).isEqualTo("2026-12-07T10:35:00-03:00");
    }

    @Test
    void anOffsetDateTimeIsShownInRecifeWhateverItsOffset() throws Exception {
        OffsetDateTime utc = OffsetDateTime.of(2026, 12, 7, 13, 35, 0, 0, ZoneOffset.UTC);

        assertThat(write(new Sample(null, null, null, null, null, utc)).get("offsetField").asString()).isEqualTo("2026-12-07T10:35:00-03:00");
        assertThat(write(new Sample(null, null, null, null, null, utc.withOffsetSameInstant(ZoneOffset.ofHours(-3))))
                .get("offsetField").asString()).isEqualTo("2026-12-07T10:35:00-03:00");
    }

    @Test
    void theAuditOfTheNoteDoneAt1035InRecifeAndStoredAt1335UtcShows1035() throws Exception {
        InvoiceAuditLogDTO log = new InvoiceAuditLogDTO("1", "key", "u", "c", "OK", "ok", false,
                LocalDateTime.of(2026, 12, 7, 13, 35), "login");

        assertThat(write(log).get("createdDate").asString()).isEqualTo("2026-12-07T10:35:00-03:00");
    }

    @Test
    void aNullMomentStaysNull() throws Exception {
        assertThat(write(new Sample(null, null, null, null, null, null)).get("utcField").isNull()).isTrue();
    }

    private JsonNode write(Object value) throws Exception {
        return mapper.readTree(mapper.writeValueAsString(value));
    }
}
