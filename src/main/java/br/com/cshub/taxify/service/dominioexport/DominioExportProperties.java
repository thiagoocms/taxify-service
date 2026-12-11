package br.com.cshub.taxify.service.dominioexport;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * {@code taxify.dominio-export.*} (spec 2026-12-07): the switch (off by default), the volume limits (DOM-RN-22/23), the
 * charset of the TXT (DOM-RN-21), whether the accumulator is mandatory (DOM-RN-12) and the {@link Layout} codes that only
 * the homologation in the Domínio (D-DOM-01) can confirm - empty until then, so no guessed code ever reaches a file.
 */
@Component
@ConfigurationProperties(prefix = "taxify.dominio-export")
public class DominioExportProperties {

    private boolean enabled = false;
    /** The XML with the mirror CFOP (spec 2026-12-10): off by default, on only after the homologation in the Domínio. */
    private boolean xmlMirrorEnabled = false;
    private int maxDocuments = 5000;
    private int maxConcurrent = 2;
    private String charset = "windows-1252";
    private boolean accumulatorRequired = true;
    /** How many original XMLs are read from the storage at once by one export (DOM-RN-24). */
    private int readParallelism = 16;
    private int readTimeoutSeconds = 60;
    private Layout layout = new Layout();

    /** The codes of the layout "Domínio Sistemas com Separador" that depend on the homologation (section 7 of the spec). */
    public static class Layout {

        private String speciesCodeNfe = "";
        private String situationCodeRegular = "";
        private String taxCodeIcms = "";
        private String taxCodeIpi = "";
        private String taxCodeIcmsSt = "";
        private boolean lineLeadingPipe = false;
        private boolean fillDocumentCfopField57 = false;

        public String getSpeciesCodeNfe() {
            return speciesCodeNfe;
        }

        public void setSpeciesCodeNfe(String speciesCodeNfe) {
            this.speciesCodeNfe = speciesCodeNfe;
        }

        public String getSituationCodeRegular() {
            return situationCodeRegular;
        }

        public void setSituationCodeRegular(String situationCodeRegular) {
            this.situationCodeRegular = situationCodeRegular;
        }

        public String getTaxCodeIcms() {
            return taxCodeIcms;
        }

        public void setTaxCodeIcms(String taxCodeIcms) {
            this.taxCodeIcms = taxCodeIcms;
        }

        public String getTaxCodeIpi() {
            return taxCodeIpi;
        }

        public void setTaxCodeIpi(String taxCodeIpi) {
            this.taxCodeIpi = taxCodeIpi;
        }

        public String getTaxCodeIcmsSt() {
            return taxCodeIcmsSt;
        }

        public void setTaxCodeIcmsSt(String taxCodeIcmsSt) {
            this.taxCodeIcmsSt = taxCodeIcmsSt;
        }

        public boolean isLineLeadingPipe() {
            return lineLeadingPipe;
        }

        public void setLineLeadingPipe(boolean lineLeadingPipe) {
            this.lineLeadingPipe = lineLeadingPipe;
        }

        public boolean isFillDocumentCfopField57() {
            return fillDocumentCfopField57;
        }

        public void setFillDocumentCfopField57(boolean fillDocumentCfopField57) {
            this.fillDocumentCfopField57 = fillDocumentCfopField57;
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isXmlMirrorEnabled() {
        return xmlMirrorEnabled;
    }

    public void setXmlMirrorEnabled(boolean xmlMirrorEnabled) {
        this.xmlMirrorEnabled = xmlMirrorEnabled;
    }

    /** The TXT needs the three required codes and a known charset (DOM-RN-21); the same test as the 503 of the export. */
    public boolean isTxtLayoutConfigured() {
        if (blank(layout.getSpeciesCodeNfe()) || blank(layout.getSituationCodeRegular()) || blank(layout.getTaxCodeIcms())) {
            return false;
        }
        try {
            java.nio.charset.Charset.forName(charset);
            return true;
        } catch (IllegalArgumentException unknown) {
            return false;
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    public int getMaxDocuments() {
        return maxDocuments;
    }

    public void setMaxDocuments(int maxDocuments) {
        this.maxDocuments = maxDocuments;
    }

    public int getMaxConcurrent() {
        return maxConcurrent;
    }

    public void setMaxConcurrent(int maxConcurrent) {
        this.maxConcurrent = maxConcurrent;
    }

    public String getCharset() {
        return charset;
    }

    public void setCharset(String charset) {
        this.charset = charset;
    }

    public boolean isAccumulatorRequired() {
        return accumulatorRequired;
    }

    public void setAccumulatorRequired(boolean accumulatorRequired) {
        this.accumulatorRequired = accumulatorRequired;
    }

    public int getReadTimeoutSeconds() {
        return readTimeoutSeconds;
    }

    public void setReadTimeoutSeconds(int readTimeoutSeconds) {
        this.readTimeoutSeconds = readTimeoutSeconds;
    }

    public int getReadParallelism() {
        return readParallelism;
    }

    public void setReadParallelism(int readParallelism) {
        this.readParallelism = readParallelism;
    }

    public Layout getLayout() {
        return layout;
    }

    public void setLayout(Layout layout) {
        this.layout = layout;
    }
}
