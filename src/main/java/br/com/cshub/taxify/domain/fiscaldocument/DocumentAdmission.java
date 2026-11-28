package br.com.cshub.taxify.domain.fiscaldocument;

import java.util.Collection;
import java.util.Optional;

/**
 * Whether a document the parser read may enter the model at all (NSU-RN-30 e, NSU-RN-33 b, CX-RN-31) - pure, before
 * anything is built or stored: a CT-e of another model (CT-e OS, 67) is {@code UNSUPPORTED_TYPE}; a CT-e in which the
 * company is in no participant group is {@code COMPANY_NOT_IN_DOCUMENT}; an NFC-e without a 44-digit key is
 * {@code MISSING_ACCESS_KEY} (the unique key per company cannot protect it from counting twice).
 */
public final class DocumentAdmission {

    public enum Refusal { COMPANY_NOT_IN_DOCUMENT, UNSUPPORTED_TYPE, MISSING_ACCESS_KEY }

    private static final int ACCESS_KEY_LENGTH = 44;

    private DocumentAdmission() {
    }

    /**
     * @param supportedModel  the CT-e is model 57
     * @param companyDocument the digits of the company's CNPJ/CPF
     * @param groupDocuments  the digits of the document of every participant group of the CT-e
     */
    public static Optional<Refusal> ofCte(boolean supportedModel, String companyDocument, Collection<String> groupDocuments) {
        if (!supportedModel) {
            return Optional.of(Refusal.UNSUPPORTED_TYPE);
        }
        boolean participates = companyDocument != null && !companyDocument.isEmpty() && groupDocuments.contains(companyDocument);
        return participates ? Optional.empty() : Optional.of(Refusal.COMPANY_NOT_IN_DOCUMENT);
    }

    /** @param model the {@code ide/mod} of the NF-e/NFC-e */
    public static Optional<Refusal> ofGoodsInvoice(String model, String accessKey) {
        boolean nfce = Nfce.MODEL.equals(FiscalText.trimSpaces(model));
        if (nfce && (accessKey == null || accessKey.length() != ACCESS_KEY_LENGTH)) {
            return Optional.of(Refusal.MISSING_ACCESS_KEY);
        }
        return Optional.empty();
    }
}
