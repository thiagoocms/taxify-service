package br.com.cshub.taxify.enumerated;

import java.util.Set;

public enum InvoiceAuditStatus {
    OK,                   // Nota validada e correta
    NEEDS_RECTIFICATION,  // Precisa ser retificada pelo cliente/empresa
    PENDING_DOCUMENTATION,// Pendente de alguma informação ou documento complementar
    REJECTED,             // Nota inválida ou recusada pelo contado
    RECTIFIED,             // Retificada automaticamente pela rotina (novo arquivo gerado a partir de uma regra)
    RECTIFICATION_REVERTED,// Nenhuma regra diverge mais - a nota volta a usar o XML original
    DIVERGENT,             // Conferida com divergência (ver as observações)
    REVIEW_REOPENED,       // Conferência desfeita - a nota voltou para "a conferir"
    CANCELED,              // Cancelada na SEFAZ (evento de cancelamento registrado)
    MANUALLY_RECTIFIED,    // Retificada manualmente pelo analista, por dentro da nota (spec 2026-12-30)
    MANUAL_RECTIFICATION_REVERTED; // Retificação manual desfeita

    /** The statuses only the system writes (the manual rectification): the manual audit log refuses them (MR-RN-32). */
    private static final Set<InvoiceAuditStatus> SYSTEM_ONLY = Set.of(MANUALLY_RECTIFIED, MANUAL_RECTIFICATION_REVERTED);

    public boolean isSystemOnly() {
        return SYSTEM_ONLY.contains(this);
    }
}
