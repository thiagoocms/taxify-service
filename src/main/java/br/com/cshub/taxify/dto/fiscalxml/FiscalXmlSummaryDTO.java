package br.com.cshub.taxify.dto.fiscalxml;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import br.com.cshub.taxify.enumerated.ReviewStatus;
import br.com.cshub.taxify.enumerated.FiscalDocumentStatus;
import br.com.cshub.taxify.enumerated.FiscalDirection;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One row of the "Notas fiscais" list - only what the table shows, read straight from
 * the fiscal_documents columns (no XML file is opened to build it). The full note
 * is fetched on demand: header via {@code GET /{id}}, items via {@code GET /{id}/produtos}
 * and the raw file via {@code GET /{id}/xml}.
 */
public record FiscalXmlSummaryDTO(
        UUID id,
        String accessKey,
        String documentType,
        @StoredIn(StoredZone.SOURCE) LocalDateTime issueDate,
        String modelo,
        String serie,
        String numero,
        String tipoOperacao,
        String naturezaOperacao,
        String emitenteNome,
        String issuerCnpj,
        String emitenteCpf,
        String destinatarioNome,
        String recipientCnpj,
        String destinatarioCpf,
        BigDecimal valorTotalNota,
        long quantidadeItens,
        boolean retificada,
        FiscalDirection direction,
        /** Issued by the company itself (can't be rectified). */
        boolean ownIssue,
        FiscalDocumentStatus status,
        ReviewStatus reviewStatus,
        /** Distinct CFOPs of the items, sorted - one = the whole note uses it; more = "segmentado". */
        java.util.List<String> cfops,
        /** SIEG, SEFAZ_DIST or UPLOAD - where the note came from first. */
        String origem,
        /** What the fiscal checks found on the note; null = nothing (or canceled - never checked). */
        DivergenceSummary divergencias,
        /** NSU-RN-33 (a, additive): NFE, NFCE or CTE; {@code documentType} and {@code modelo} stay as they were. */
        String fiscalDocumentType,
        /** Spec 2026-12-30 (6.4, additive): some field of the note was corrected by hand. */
        boolean retificadaManualmente,
        /** Manual corrections that diverge from a rule changed afterwards (MR-RN-22). */
        int conflitosRetificacao
) {

    /** {@code messages}: the first few, distinct - for the badge tooltip. */
    public record DivergenceSummary(int errors, int warnings, java.util.List<String> messages) {
    }
}
