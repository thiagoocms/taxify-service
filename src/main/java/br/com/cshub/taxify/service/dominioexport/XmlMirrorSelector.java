package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscalrule.ProductRules;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.Filter;
import br.com.cshub.taxify.service.dominioexport.DominioExportSelector.Loaded;
import br.com.cshub.taxify.service.dominioexport.XmlNoteEvaluator.XmlNote;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** The selection of the XML format (spec 2026-12-10, XES-RN-01): the same notes and isolation as the TXT, judged by {@link XmlNoteEvaluator}. */
@Service
public class XmlMirrorSelector {

    /** The notes with their verdict and what the preview and the warnings need. */
    public record XmlSelection(Company company, UUID firmId, LocalDate periodStart, LocalDate periodEnd, List<XmlNote> notes,
                               ProductRules rules, List<String> filterNames, boolean includeDivergent) {
    }

    private final DominioExportSelector selector;

    public XmlMirrorSelector(DominioExportSelector selector) {
        this.selector = selector;
    }

    public XmlSelection select(Filter filter) {
        Loaded loaded = selector.load(filter);
        List<XmlNote> notes = loaded.rows().stream()
                .map(row -> XmlNoteEvaluator.evaluate(row, loaded.items().getOrDefault(row.id(), List.of()), filter.includesDivergent()))
                .toList();
        return new XmlSelection(loaded.company(), loaded.firmId(), loaded.periodStart(), loaded.periodEnd(), notes, loaded.rules(),
                loaded.filterNames(), filter.includesDivergent());
    }
}
