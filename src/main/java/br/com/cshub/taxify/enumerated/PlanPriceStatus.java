package br.com.cshub.taxify.enumerated;

/**
 * How far the price of a version is decided (CC-RN-01b): TO_DEFINE (no values, "Preço a definir"), PROVISIONAL (values
 * with the "Preço provisório" seal) or FINAL (the only one the checkout sells, delivery 2).
 */
public enum PlanPriceStatus {
    TO_DEFINE,
    PROVISIONAL,
    FINAL;

    public boolean hasValues() {
        return this != TO_DEFINE;
    }
}
