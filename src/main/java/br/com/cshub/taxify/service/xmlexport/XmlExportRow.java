package br.com.cshub.taxify.service.xmlexport;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * What the ZIP needs of one listed document - no entity, no items (EXZ-RN-11). {@code type} is the document type name
 * (NFE, NFCE, CTE, NFSE).
 */
public record XmlExportRow(UUID id, String type, String number, String series, LocalDateTime issueDate, String accessKey,
                           String xmlFilePath, String rectifiedFilePath, LocalDateTime xmlPurgedAt) {

    /** EXZ-RN-07: why a document has no file to deliver, known before the ZIP is written. */
    public enum MissingReason {
        EXPURGADO,
        SEM_ARQUIVO,
        ILEGIVEL
    }

    /** The file to read: the rectified one when there is one (EXZ-RN-06), else the original. */
    public String filePath() {
        return rectifiedFilePath != null && !rectifiedFilePath.isBlank() ? rectifiedFilePath : xmlFilePath;
    }

    /** The reason known without reading anything; null = there is a file to try. */
    public MissingReason knownMissingReason() {
        if (xmlPurgedAt != null) {
            return MissingReason.EXPURGADO;
        }
        String path = filePath();
        return path == null || path.isBlank() ? MissingReason.SEM_ARQUIVO : null;
    }
}
