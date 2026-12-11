package br.com.cshub.taxify.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** DOM-RN-24 / XES-RN-22: no export of the Domínio (TXT or XML) holds a pooled connection for the response. */
class ExportOpenInViewConfigTest {

    @Test
    void theDominioExportRoutesSkipOpenInView() {
        assertThat(ExportOpenInViewConfig.skips("/api/v1/dominio-exports")).isTrue();
        assertThat(ExportOpenInViewConfig.skips("/api/v1/dominio-exports/xml")).isTrue();
    }

    @Test
    void otherRoutesKeepIt() {
        assertThat(ExportOpenInViewConfig.skips("/api/v1/dominio-exports/xml/preview")).isFalse();
        assertThat(ExportOpenInViewConfig.skips("/api/v1/dominio-exports/accumulators")).isFalse();
        assertThat(ExportOpenInViewConfig.skips("/api/v1/companies")).isFalse();
    }
}
