package br.com.cshub.taxify.service.xmlexport;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.exception.TooManyRequestsException;
import br.com.cshub.taxify.exception.UnprocessableEntityException;
import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import jakarta.annotation.PreDestroy;

/**
 * The common part of the three XML exports (spec 2026-12-02): takes one of the instance's slots (EXZ-RN-12 - no queue,
 * the next one is refused with 429), reads the screen's selection, applies the refusals of the volume (EXZ-RN-08 to 10)
 * and hands back an export ready to stream. The slot is only held from here to the end of the stream; no lock is shared
 * between instances (there is no state to protect).
 */
@Service
public class XmlZipExporter {

    private static final Logger log = LoggerFactory.getLogger(XmlZipExporter.class);
    private static final DateTimeFormatter COMPACT_DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final XmlExportProperties properties;
    private final FiscalXmlFileStorage storage;
    private final CurrentUserService currentUser;
    private final MessageService messages;
    private final Clock clock;
    private final Semaphore slots;
    private final ExecutorService readers;

    public XmlZipExporter(XmlExportProperties properties, FiscalXmlFileStorage storage, CurrentUserService currentUser,
                          MessageService messages, Clock clock) {
        this.properties = properties;
        this.storage = storage;
        this.currentUser = currentUser;
        this.messages = messages;
        this.clock = clock;
        this.slots = new Semaphore(Math.max(0, properties.getMaxConcurrent()));
        // EXZ-RN-11: the storage reads (S3: 30 to 60 ms each) run in parallel, bounded per instance
        this.readers = Executors.newFixedThreadPool(Math.max(1, properties.getReadParallelism()) * Math.max(1, properties.getMaxConcurrent()),
                runnable -> {
                    Thread thread = new Thread(runnable, "xml-export-reader");
                    thread.setDaemon(true);
                    return thread;
                });
    }

    @PreDestroy
    void shutdown() {
        readers.shutdownNow();
    }

    public int maxDocuments() {
        return properties.getMaxDocuments();
    }

    /** Slots in use right now - for the tests and the runbook. */
    public int slotsInUse() {
        return Math.max(0, properties.getMaxConcurrent()) - slots.availablePermits();
    }

    public PreparedXmlExport prepare(XmlExportScreen screen, XmlExportQuery query) {
        String userId = currentUser.currentUserIdClaim().orElse(null);
        if (!slots.tryAcquire()) {
            refuse(screen, null, userId, "BUSY", 0);
            throw new TooManyRequestsException("error.export.busy", messages.getMessage("error.export.busy"));
        }
        try {
            XmlExportSelection selection = query.select(properties.getMaxDocuments());
            long withoutXml = selection.rows().stream().filter(row -> row.knownMissingReason() != null).count();
            refuseWhenNotExportable(screen, selection, userId, withoutXml);
            return new PreparedXmlExport(screen, selection, fileName(selection), withoutXml, userId, storage, messages, clock,
                    slots::release, readers, properties.getReadParallelism());
        } catch (RuntimeException e) {
            slots.release();
            throw e;
        }
    }

    private void refuseWhenNotExportable(XmlExportScreen screen, XmlExportSelection selection, String userId, long withoutXml) {
        long total = selection.total();
        if (total == 0) {
            refuse(screen, selection, userId, "EMPTY", total);
            throw unprocessable("error.export.empty", extras("total", total));
        }
        if (total > properties.getMaxDocuments()) {
            refuse(screen, selection, userId, "TOO_MANY", total);
            Map<String, Object> extras = extras("total", total);
            extras.put("limit", properties.getMaxDocuments());
            throw unprocessable("error.export.too.many", extras, String.valueOf(total), String.valueOf(properties.getMaxDocuments()));
        }
        if (withoutXml == total) {
            refuse(screen, selection, userId, "NO_XML", total);
            Map<String, Object> extras = extras("total", total);
            extras.put("withoutXml", withoutXml);
            throw unprocessable("error.export.no.xml", extras, String.valueOf(total));
        }
    }

    private UnprocessableEntityException unprocessable(String code, Map<String, Object> extras, String... args) {
        return new UnprocessableEntityException(code, messages.getMessage(code, args), extras);
    }

    private static Map<String, Object> extras(String key, Object value) {
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put(key, value);
        return extras;
    }

    private static void refuse(XmlExportScreen screen, XmlExportSelection selection, String userId, String reason, long total) {
        log.info("xml.export.refused screen={} companyId={} userId={} reason={} total={}", screen,
                selection == null ? null : selection.companyId(), userId, reason, total);
    }

    /** EXZ-RN-14: {tipo}-{documento}-{periodo}.zip. */
    static String fileName(XmlExportSelection selection) {
        return selection.fileType() + "-" + selection.companyDocument() + "-" + period(selection.from(), selection.to()) + ".zip";
    }

    private static String period(LocalDate from, LocalDate to) {
        if (from != null && to != null) {
            return COMPACT_DAY.format(from) + "-a-" + COMPACT_DAY.format(to);
        }
        if (from != null) {
            return "desde-" + COMPACT_DAY.format(from);
        }
        return to != null ? "ate-" + COMPACT_DAY.format(to) : "todo-periodo";
    }
}
