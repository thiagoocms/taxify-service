package br.com.cshub.taxify.domain.taxifybilling;

/**
 * The firm's billing data as shown in the contracting summary (CC-RN-08): the CNPJ and the phone masked, only the
 * first two and the last two digits of the CNPJ and the last four of the phone visible. Pure, no I/O.
 */
public final class BillingDataMasks {

    private BillingDataMasks() {
    }

    /** {@code 11222333000181} → {@code 11.***.***\/****-81}; null or anything that isn't 14 digits stays hidden. */
    public static String cnpj(String document) {
        String digits = digits(document);
        if (digits == null) {
            return null;
        }
        if (digits.length() != 14) {
            return "**************";
        }
        return digits.substring(0, 2) + ".***.***/****-" + digits.substring(12);
    }

    /** {@code (81) 99999-1234} → {@code ****1234}. */
    public static String phone(String phone) {
        String digits = digits(phone);
        if (digits == null) {
            return null;
        }
        return digits.length() <= 4 ? "****" : "****" + digits.substring(digits.length() - 4);
    }

    private static String digits(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String digits = value.replaceAll("\\D", "");
        return digits.isEmpty() ? null : digits;
    }
}
