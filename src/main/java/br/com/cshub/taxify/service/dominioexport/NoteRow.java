package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.enumerated.CompanyDocumentRole;
import br.com.cshub.taxify.enumerated.FiscalDocumentStatus;
import br.com.cshub.taxify.enumerated.ReviewStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * What the selection needs of one NF-e of the filter - a projection, no entity and no items (DOM-RN-19). The review
 * status is never null here (a missing one reads as PENDING).
 */
public record NoteRow(UUID id, String number, String series, LocalDateTime issueDate, String accessKey,
                      FiscalDocumentStatus status, CompanyDocumentRole companyRole, ReviewStatus reviewStatus,
                      String supplierDocument, String xmlFilePath, LocalDateTime xmlPurgedAt, BigDecimal totalAmount,
                      String idDest) {

    public boolean hasXmlFile() {
        return xmlPurgedAt == null && xmlFilePath != null && !xmlFilePath.isBlank();
    }
}
