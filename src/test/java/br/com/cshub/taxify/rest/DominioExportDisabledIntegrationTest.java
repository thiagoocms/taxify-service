package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** CA-DOM-01: the key off (the default) - only the settings answer; every other route is a 404. */
@TaxifySpringBootTest
class DominioExportDisabledIntegrationTest extends DominioSwitchesBase {

    @org.junit.jupiter.api.Test
    void withTheKeyOffOnlyTheSettingsAnswerAndEveryOtherRouteIsA404() throws Exception {
        JsonNode settings = it.ok(get(EXPORTS + "/settings"), admin);
        assertThat(settings.get("enabled").asBoolean()).isFalse();
        assertThat(settings.has("maxDocuments")).isFalse();
        for (MvcResult result : new MvcResult[]{
                it.call(post(EXPORTS).contentType(MediaType.APPLICATION_JSON).content(body()), admin),
                it.call(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON).content(body()), admin),
                it.call(get(EXPORTS + "?companyId=" + company), admin),
                it.call(get(EXPORTS + "/accumulators"), admin),
                it.call(post(EXPORTS + "/accumulators").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"entryCfop\":\"1556\",\"accumulatorCode\":\"12\"}"), admin)}) {
            assertThat(ReformItSupport.status(result)).isEqualTo(404);
            assertThat(it.code(result)).isEqualTo("error.dominioExport.disabled");
        }
    }
}
