package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.XmlPreview;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.XmlRequest;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.service.dominioexport.XmlMirrorSelector.XmlSelection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Map;

/** {@code POST /dominio-exports/xml/preview} (spec 2026-12-10, 6.2): reads only the database - no XML, no slot. */
@Service
public class DominioXmlPreviewService {

    private static final Logger log = LoggerFactory.getLogger(DominioXmlPreviewService.class);
    static final int DEFAULT_SIZE = 50;
    static final int MAX_SIZE = 200;

    private final DominioExportGate gate;
    private final DominioExportProperties properties;
    private final XmlMirrorSelector selector;
    private final CurrentUserService currentUser;
    private final MessageService messages;

    public DominioXmlPreviewService(DominioExportGate gate, DominioExportProperties properties, XmlMirrorSelector selector,
                                    CurrentUserService currentUser, MessageService messages) {
        this.gate = gate;
        this.properties = properties;
        this.selector = selector;
        this.currentUser = currentUser;
        this.messages = messages;
    }

    public XmlPreview preview(XmlRequest request) {
        gate.requireXmlMirrorEnabled();
        int page = request.page() == null ? 0 : request.page();
        int size = request.size() == null ? DEFAULT_SIZE : request.size();
        if (page < 0) {
            throw invalid("page");
        }
        if (size < 1 || size > MAX_SIZE) {
            throw invalid("size");
        }
        long started = System.nanoTime();
        XmlSelection selection = selector.select(request.toFilter());
        XmlPreview preview = XmlPreviewBuilder.build(selection, page, size, properties.getMaxDocuments());
        log.info("dominio.xmlExport.preview firmId={} companyId={} userId={} notesInFilter={} exportable={} mirroredNotes={} mirroredItems={} excluded={} ms={}",
                selection.firmId(), selection.company().getId(), currentUser.currentUserIdClaim().orElse(null),
                preview.notesInFilter(), preview.exportableNotes(),
                selection.notes().stream().filter(note -> note.exportable() && !note.mirroredItems().isEmpty()).count(),
                preview.mirroredItems(), excludedCounts(selection), (System.nanoTime() - started) / 1_000_000);
        return preview;
    }

    private static Map<String, Long> excludedCounts(XmlSelection selection) {
        Map<String, Long> counts = new java.util.LinkedHashMap<>();
        XmlPreviewBuilder.excluded(selection.notes()).forEach(line -> counts.put(line.reason(), line.notes()));
        return counts;
    }

    private BadRequestException invalid(String field) {
        String code = "error.dominioExport.filter.invalid";
        return new BadRequestException(code, messages.getMessage(code), Map.of("invalidField", field));
    }
}
