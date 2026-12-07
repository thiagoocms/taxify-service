package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** CA-DOM-19: the layout codes empty - the export is a 503 and the preview keeps working. */
@TaxifySpringBootTest
@TestPropertySource(properties = "taxify.dominio-export.enabled=true")
class DominioExportLayoutNotConfiguredIntegrationTest extends DominioSwitchesBase {

    @org.junit.jupiter.api.Test
    void exportIs503AndThePreviewWorks() throws Exception {
        note("1");
        MvcResult export = it.call(post(EXPORTS).contentType(MediaType.APPLICATION_JSON).content(body()), admin);
        assertThat(ReformItSupport.status(export)).isEqualTo(503);
        assertThat(it.code(export)).isEqualTo("error.dominioExport.layout.notConfigured");
        JsonNode preview = it.ok(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON).content(body()), admin);
        assertThat(preview.get("notesInFilter").asLong()).isEqualTo(1);
        assertThat(preview.get("excludedByReason").get(0).get("reason").asText()).isEqualTo("RESUMO_SEM_XML_COMPLETO");
    }
}
