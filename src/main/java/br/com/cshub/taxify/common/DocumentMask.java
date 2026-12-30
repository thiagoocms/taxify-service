package br.com.cshub.taxify.common;

/**
 * How a party's document is shown to a person (CX-RN-05): a CPF only by its middle ({@code ***.456.789-**}), a CNPJ in
 * full. One place for the lists, the PDFs and the reports, so no screen shows a whole CPF by accident.
 */
public final class DocumentMask {

    private static final int CPF_LENGTH = 11;

    private DocumentMask() {
    }

    /** A CPF shows only its middle; anything else (CNPJ, foreign ids, partial numbers) comes back as it is. */
    public static String mask(String document) {
        if (document == null) {
            return null;
        }
        String digits = DocumentNumbers.onlyDigits(document);
        if (digits.length() != CPF_LENGTH) {
            return document;
        }
        return "***." + digits.substring(3, 6) + "." + digits.substring(6, 9) + "-**";
    }

    /** For a printed document: a CNPJ formatted in full ({@code 00.000.000/0000-00}), a CPF masked, the rest as it is. */
    public static String forPrint(String document) {
        if (document == null || document.isBlank()) {
            return null;
        }
        String digits = DocumentNumbers.onlyDigits(document);
        return digits.length() == CPF_LENGTH ? mask(document) : DocumentNumbers.format(document);
    }
}
