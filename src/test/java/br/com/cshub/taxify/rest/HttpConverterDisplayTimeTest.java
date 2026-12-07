package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.dto.subscription.SubscriptionDTO;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.converter.AbstractJacksonHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA guard: the JSON converter that Spring MVC really uses to answer requests must carry the DisplayTimeModule. The
 * {@code ObjectMapper} bean having the module (DisplayTimeSpringIT) is not enough: with {@code @EnableWebMvc}
 * (WebMvcConfig) the MVC converters are the framework defaults, built apart from that bean.
 */
@TaxifySpringBootTest
class HttpConverterDisplayTimeTest {

    @Autowired
    private RequestMappingHandlerAdapter adapter;

    @Test
    void theJsonConverterOfTheControllersSendsRecifeOffsets() {
        for (HttpMessageConverter<?> converter : adapter.getMessageConverters()) {
            if (converter.getClass().getSimpleName().equals("JacksonJsonHttpMessageConverter")
                    && converter instanceof AbstractJacksonHttpMessageConverter<?> jackson) {
                ObjectMapper mapper = (ObjectMapper) ReflectionTestUtils.getField(jackson, "defaultMapper");
                String json = mapper.writeValueAsString(new SubscriptionDTO(null, "c", "p", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31),
                        null, null, null, null, null, null, null, null, LocalDateTime.of(2026, 12, 7, 13, 35), null, null));
                assertThat(json).contains("\"lastSyncedAt\":\"2026-12-07T10:35:00-03:00\"").contains("\"startDate\":\"2026-12-01\"");
                return;
            }
        }
        throw new AssertionError("no JacksonJsonHttpMessageConverter among the MVC converters");
    }
}
