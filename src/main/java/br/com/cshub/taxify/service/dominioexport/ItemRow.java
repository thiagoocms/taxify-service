package br.com.cshub.taxify.service.dominioexport;

import java.math.BigDecimal;
import java.util.UUID;

/** One item of a note of the selection, as stored (the preview reads no XML): its code, description, supplier CFOP and value. */
public record ItemRow(UUID documentId, Integer itemNumber, String productCode, String description, String supplierCfop,
                      BigDecimal totalAmount, String effectiveCfop) {

    public ItemRow(UUID documentId, Integer itemNumber, String productCode, String description, String supplierCfop,
                   BigDecimal totalAmount) {
        this(documentId, itemNumber, productCode, description, supplierCfop, totalAmount, null);
    }
}
