package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** CA-DOM-13 / CT-DOM-15: three notes with a limit of two; then none; then none exportable. Test layout codes only. */
@TaxifySpringBootTest
@TestPropertySource(properties = {"taxify.dominio-export.enabled=true", "taxify.dominio-export.max-documents=2",
        "taxify.dominio-export.layout.species-code-nfe=36", "taxify.dominio-export.layout.situation-code-regular=0",
        "taxify.dominio-export.layout.tax-code-icms=1"})
class DominioExportLimitsIntegrationTest extends DominioSwitchesBase {

    @org.junit.jupiter.api.Test
    void overTheLimitIs422WithTotalAndLimitAndAnEmptyFilterIs422() throws Exception {
        MvcResult empty = it.call(post(EXPORTS).contentType(MediaType.APPLICATION_JSON).content(body()), admin);
        assertThat(ReformItSupport.status(empty)).isEqualTo(422);
        assertThat(it.code(empty)).isEqualTo("error.dominioExport.empty");
        note("1");
        note("2");
        note("3");
        for (MvcResult result : new MvcResult[]{it.call(post(EXPORTS).contentType(MediaType.APPLICATION_JSON).content(body()), admin),
                it.call(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON).content(body()), admin)}) {
            assertThat(ReformItSupport.status(result)).isEqualTo(422);
            assertThat(it.code(result)).isEqualTo("error.dominioExport.too.many");
            assertThat(it.body(result).get("total").asInt()).isEqualTo(3);
            assertThat(it.body(result).get("limit").asInt()).isEqualTo(2);
        }
        // nothing exportable: two notes without items (only a summary)
        jdbc.update("DELETE FROM fiscal_documents WHERE company_id = ? AND number = '3'", company);
        MvcResult nothing = it.call(post(EXPORTS).contentType(MediaType.APPLICATION_JSON).content(body()), admin);
        assertThat(ReformItSupport.status(nothing)).isEqualTo(422);
        assertThat(it.code(nothing)).isEqualTo("error.dominioExport.nothing.exportable");
        assertThat(it.body(nothing).get("total").asInt()).isEqualTo(2);
        assertThat(it.body(nothing).get("excludedByReason").get("RESUMO_SEM_XML_COMPLETO").asInt()).isEqualTo(2);
    }

    /** The divergence filter runs in memory: the cap is checked on the count BEFORE the notes are loaded. */
    @org.junit.jupiter.api.Test
    void divergenceFilterOverTheLimitIs422BeforeLoadingTheNotes() throws Exception {
        note("1");
        note("2");
        note("3");
        String divergent = body().replace("}", ",\"divergencia\":true}");
        MvcResult result = it.call(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON).content(divergent), admin);
        assertThat(ReformItSupport.status(result)).isEqualTo(422);
        assertThat(it.code(result)).isEqualTo("error.dominioExport.too.many");
        assertThat(it.body(result).get("total").asInt()).isEqualTo(3);
        assertThat(it.body(result).get("limit").asInt()).isEqualTo(2);
    }
}
