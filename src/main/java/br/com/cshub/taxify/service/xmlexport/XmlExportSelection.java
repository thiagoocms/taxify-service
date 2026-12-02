package br.com.cshub.taxify.service.xmlexport;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The documents a list shows with a filter, read once before the ZIP starts (EXZ-RN-01, 11). {@code total} is what
 * the list would show; {@code rows} is empty when {@code total} is 0 or over the limit (nothing is read then).
 *
 * @param fileType    nfe, nfce, nfe-nfce, cte or nfse (EXZ-RN-14)
 * @param filterLines the filters in text, one line each, for {@code _filtros.txt}
 * @param filterNames only the names of the active filters, for the log (EXZ-RN-20)
 */
public record XmlExportSelection(UUID companyId, UUID firmId, String companyName, String companyDocument, String fileType,
                                 LocalDate from, LocalDate to, List<String> filterLines, List<String> filterNames,
                                 long total, List<XmlExportRow> rows) {

    public XmlExportSelection {
        filterLines = List.copyOf(filterLines);
        filterNames = List.copyOf(filterNames);
        rows = List.copyOf(rows);
    }
}
