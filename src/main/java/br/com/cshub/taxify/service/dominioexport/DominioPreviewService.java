package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.Filter;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.Preview;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.Settings;
import br.com.cshub.taxify.service.dominioexport.DominioExportSelector.Selection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** {@code GET /settings} and {@code POST /preview} (DOM-RN-19): reads only the database - no XML, no slot. */
@Service
public class DominioPreviewService {

    private static final Logger log = LoggerFactory.getLogger(DominioPreviewService.class);

    private final DominioExportGate gate;
    private final DominioExportProperties properties;
    private final DominioExportSelector selector;
    private final CurrentUserService currentUser;

    public DominioPreviewService(DominioExportGate gate, DominioExportProperties properties, DominioExportSelector selector,
                                 CurrentUserService currentUser) {
        this.gate = gate;
        this.properties = properties;
        this.selector = selector;
        this.currentUser = currentUser;
    }

    public Settings settings() {
        return gate.enabled()
                ? new Settings(true, properties.getMaxDocuments(), properties.isAccumulatorRequired())
                : Settings.off();
    }

    public Preview preview(Filter filter) {
        gate.requireEnabled();
        long started = System.nanoTime();
        Selection selection = selector.select(filter);
        Preview preview = PreviewBuilder.build(selection, properties.getMaxDocuments());
        log.info("dominio.export.preview firmId={} companyId={} userId={} notesInFilter={} exportable={} excluded={} ms={}",
                selection.firmId(), selection.company().getId(), currentUser.currentUserIdClaim().orElse(null),
                preview.notesInFilter(), preview.exportableNotes(), PreviewBuilder.excludedCounts(selection.notes()),
                (System.nanoTime() - started) / 1_000_000);
        return preview;
    }
}
