package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** CA-DOM-14 / CT-DOM-16: no free slot - the export is a 429 and the preview does not use slots. Test layout codes only. */
@TaxifySpringBootTest
@TestPropertySource(properties = {"taxify.dominio-export.enabled=true", "taxify.dominio-export.max-concurrent=0",
        "taxify.dominio-export.layout.species-code-nfe=36", "taxify.dominio-export.layout.situation-code-regular=0",
        "taxify.dominio-export.layout.tax-code-icms=1"})
class DominioExportBusyIntegrationTest extends DominioSwitchesBase {

    @org.junit.jupiter.api.Test
    void withoutASlotTheExportIs429AndThePreviewStillWorks() throws Exception {
        note("1");
        MvcResult busy = it.call(post(EXPORTS).contentType(MediaType.APPLICATION_JSON).content(body()), admin);
        assertThat(ReformItSupport.status(busy)).isEqualTo(429);
        assertThat(it.code(busy)).isEqualTo("error.export.busy");
        assertThat(ReformItSupport.status(it.call(post(EXPORTS + "/preview").contentType(MediaType.APPLICATION_JSON).content(body()), admin)))
                .isEqualTo(200);
    }
}
