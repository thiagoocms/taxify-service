package br.com.cshub.taxify.enumerated;

import java.util.Locale;

/**
 * What happens to each file of a bulk A1 import (spec 2026-12-02-importacao-certificados-a1-em-lote, CI-RN-07). The
 * {@link #column()} is the counter of the result in {@code certificate_import_batches}; {@link #messageKey()} the i18n
 * text shown on the screen (never a text of the JDK).
 */
public enum CertificateImportResult {

    LINKED(true),
    REPLACED(true),
    KEPT_CURRENT(false),
    ALREADY_CURRENT(false),
    DUPLICATE(false),
    COMPANY_NOT_FOUND(false),
    COMPANY_AMBIGUOUS(false),
    COMPANY_INACTIVE(false),
    WRONG_PASSWORD(false),
    INVALID_FILE(false),
    NO_CNPJ(false),
    EXPIRED(false),
    BATCH_LIMIT(false),
    ERROR(false);

    private final boolean stores;

    CertificateImportResult(boolean stores) {
        this.stores = stores;
    }

    /** Whether the certificate is (or, in a check, would be) written. */
    public boolean stores() {
        return stores;
    }

    /** Column of the batch's counter: {@code KEPT_CURRENT} to {@code kept_current}. */
    public String column() {
        return name().toLowerCase(Locale.ROOT);
    }

    public String messageKey() {
        return "certificate.import.result." + name();
    }
}
