package br.com.cshub.taxify.service.report;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * {@code taxify.nfse-report.*}: the most notes one NFS-e report reads (NR-RN-13) and how many reports one instance builds
 * at once (NR-RN-14; 0 refuses every report - the emergency switch).
 */
@Component
@ConfigurationProperties(prefix = "taxify.nfse-report")
public class NfseReportProperties {

    private int maxNotes = 10_000;
    private int maxConcurrent = 2;

    public int getMaxNotes() {
        return maxNotes;
    }

    public void setMaxNotes(int maxNotes) {
        this.maxNotes = maxNotes;
    }

    public int getMaxConcurrent() {
        return maxConcurrent;
    }

    public void setMaxConcurrent(int maxConcurrent) {
        this.maxConcurrent = maxConcurrent;
    }
}
