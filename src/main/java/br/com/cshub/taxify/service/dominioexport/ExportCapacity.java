package br.com.cshub.taxify.service.dominioexport;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * What the two exports of one instance - the TXT and the XML with the mirror CFOP - share (DOM-RN-23, XES-RN-22): the
 * slots (a third export is a 429, whatever its format) and the threads that read the XMLs from the storage. No state
 * shared between instances.
 */
@Component
public class ExportCapacity {

    private final ExportSlots slots;
    private final ExecutorService readers;

    public ExportCapacity(DominioExportProperties properties) {
        this.slots = new ExportSlots(properties.getMaxConcurrent());
        this.readers = Executors.newFixedThreadPool(Math.max(1, properties.getReadParallelism()) * Math.max(1, properties.getMaxConcurrent()),
                runnable -> {
                    Thread thread = new Thread(runnable, "dominio-export-reader");
                    thread.setDaemon(true);
                    return thread;
                });
    }

    public ExportSlots slots() {
        return slots;
    }

    public ExecutorService readers() {
        return readers;
    }

    @PreDestroy
    void shutdown() {
        readers.shutdownNow();
    }
}
