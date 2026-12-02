package br.com.cshub.taxify.dto.export;

/** {@code GET /exports/xml/limits}: what the front needs to disable the export button (EXZ-RN-16). */
public record XmlExportLimitsDTO(int maxDocuments) {
}
