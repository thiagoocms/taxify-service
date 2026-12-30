package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.domain.fiscaldocument.NfseAmounts;
import br.com.cshub.taxify.enumerated.CompanyDocumentRole;
import br.com.cshub.taxify.enumerated.FiscalDocumentStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One NFS-e of the report as a projection (NR-RN-13): only the columns the report prints - no entity, no sources, no XML.
 * The money and the withholding rule are {@link NfseAmounts}, the same one the cards of the screen use.
 */
public record NfseReportRow(UUID id, String number, LocalDateTime issueDate, CompanyDocumentRole companyRole,
                            FiscalDocumentStatus status, String issuerName, String issuerDocument, String recipientName,
                            String recipientDocument, String incidenceCityCode, BigDecimal serviceAmount,
                            BigDecimal issAmount, Boolean issWithheld, BigDecimal issWithheldAmount, BigDecimal irrf,
                            BigDecimal pisAmount, BigDecimal cofinsAmount, Boolean pisCofinsWithheld, BigDecimal csll,
                            BigDecimal inss) {

    public boolean canceled() {
        return status == FiscalDocumentStatus.CANCELED;
    }

    public NfseAmounts amounts() {
        return new NfseAmounts(serviceAmount, issAmount, Boolean.TRUE.equals(issWithheld), issWithheldAmount, irrf, csll, inss,
                Boolean.TRUE.equals(pisCofinsWithheld), pisAmount, cofinsAmount);
    }
}
