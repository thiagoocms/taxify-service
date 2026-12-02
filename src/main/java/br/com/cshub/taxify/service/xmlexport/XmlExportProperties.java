package br.com.cshub.taxify.service.xmlexport;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * {@code taxify.xml-export.*}: the volume limit of one ZIP (EXZ-RN-08) and how many exports one instance streams at
 * once (EXZ-RN-12; 0 refuses every export - the emergency switch).
 */
@Component
@ConfigurationProperties(prefix = "taxify.xml-export")
public class XmlExportProperties {

    private int maxDocuments = 20000;
    private int maxConcurrent = 2;
    /** How many XML files are read from the storage at once (and wait in memory) by one export. */
    private int readParallelism = 16;

    public int getMaxDocuments() {
        return maxDocuments;
    }

    public void setMaxDocuments(int maxDocuments) {
        this.maxDocuments = maxDocuments;
    }

    public int getReadParallelism() {
        return readParallelism;
    }

    public void setReadParallelism(int readParallelism) {
        this.readParallelism = readParallelism;
    }

    public int getMaxConcurrent() {
        return maxConcurrent;
    }

    public void setMaxConcurrent(int maxConcurrent) {
        this.maxConcurrent = maxConcurrent;
    }
}
