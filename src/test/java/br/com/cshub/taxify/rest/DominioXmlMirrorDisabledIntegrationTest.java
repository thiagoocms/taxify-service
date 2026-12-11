package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** CA-XES-14 / CT-XES-24: the general key on, the XML key off (the default) and the TXT layout configured. */
@TaxifySpringBootTest
@TestPropertySource(properties = {"taxify.dominio-export.enabled=true", "taxify.dominio-export.layout.species-code-nfe=36",
        "taxify.dominio-export.layout.situation-code-regular=0", "taxify.dominio-export.layout.tax-code-icms=1"})
class DominioXmlMirrorDisabledIntegrationTest extends DominioSwitchesBase {

    @Test
    void settingsOfferOnlyTheTxtAndTheXmlRoutesAre404() throws Exception {
        JsonNode settings = it.ok(get(EXPORTS + "/settings"), admin);
        assertThat(settings.get("formats")).hasSize(1);
        assertThat(settings.get("formats").get(0).asText()).isEqualTo("TXT");
        assertThat(settings.get("defaultFormat").asText()).isEqualTo("TXT");
        assertThat(settings.get("txtAvailable").asBoolean()).isTrue();
        assertThat(settings.get("xmlMirrorAvailable").asBoolean()).isFalse();
        for (String route : new String[]{"/xml/preview", "/xml"}) {
            MvcResult result = it.call(post(EXPORTS + route).contentType(MediaType.APPLICATION_JSON).content(body()), admin);
            assertThat(ReformItSupport.status(result)).isEqualTo(404);
            assertThat(it.code(result)).isEqualTo("error.dominioExport.xmlMirror.disabled");
        }
    }
}
