package br.com.cshub.taxify.integration.fiscalxml;

import br.com.cshub.taxify.enumerated.CaptureStage;
import br.com.cshub.taxify.enumerated.FiscalDocumentType;

/**
 * The documents the period mode brings besides the NF-e (and the NFS-e, which has its own stage): each one is its own
 * capture stage, counted and paged per side like the NF-e. Provider-agnostic - the provider's own code of each type is
 * the provider's concern.
 */
public enum PeriodDocumentType {
    CTE(FiscalDocumentType.CTE, CaptureStage.SIEG_CTE, ProviderCallPurpose.CTE),
    NFCE(FiscalDocumentType.NFCE, CaptureStage.SIEG_NFCE, ProviderCallPurpose.NFCE);

    private final FiscalDocumentType documentType;
    private final CaptureStage stage;
    private final ProviderCallPurpose purpose;

    PeriodDocumentType(FiscalDocumentType documentType, CaptureStage stage, ProviderCallPurpose purpose) {
        this.documentType = documentType;
        this.stage = stage;
        this.purpose = purpose;
    }

    /** The type of the capture counts ({@code capture_period_counts.document_type}). */
    public FiscalDocumentType documentType() {
        return documentType;
    }

    public CaptureStage stage() {
        return stage;
    }

    public ProviderCallPurpose purpose() {
        return purpose;
    }
}
