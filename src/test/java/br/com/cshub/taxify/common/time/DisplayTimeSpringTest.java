package br.com.cshub.taxify.common.time;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/** The mapper of the application (the one of the HTTP responses) uses the module, over the default java.time one. */
@TaxifySpringBootTest
class DisplayTimeSpringTest {

    @Autowired
    private ObjectMapper mapper;

    record Sample(@StoredIn(StoredZone.UTC) LocalDateTime utc, @StoredIn(StoredZone.SOURCE) LocalDateTime source,
                  OffsetDateTime offset) {
    }

    @Test
    void theApplicationMapperSendsTheOffsetOfRecife() {
        String json = mapper.writeValueAsString(new Sample(LocalDateTime.of(2026, 12, 7, 13, 35),
                LocalDateTime.of(2026, 12, 7, 13, 35), OffsetDateTime.of(2026, 12, 7, 13, 35, 0, 0, ZoneOffset.UTC)));

        assertThat(json).contains("\"utc\":\"2026-12-07T10:35:00-03:00\"")
                .contains("\"source\":\"2026-12-07T13:35:00\"")
                .contains("\"offset\":\"2026-12-07T10:35:00-03:00\"");
    }
}
