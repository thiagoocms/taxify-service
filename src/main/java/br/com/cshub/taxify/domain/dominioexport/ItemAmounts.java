package br.com.cshub.taxify.domain.dominioexport;

import java.math.BigDecimal;

/**
 * The amounts of one item of the original XML that make up its accounting value (P-DOM-04, decided 07/12/2026):
 * {@code vProd - vDesc + vFrete + vSeg + vOutro + vIPI + vST + vFCPST}. No rounding: the sums keep the XML's scale.
 */
public record ItemAmounts(BigDecimal products, BigDecimal discount, BigDecimal freight, BigDecimal insurance,
                          BigDecimal otherExpenses, BigDecimal ipi, BigDecimal icmsSt, BigDecimal fcpSt) {

    public static final ItemAmounts ZERO = new ItemAmounts(null, null, null, null, null, null, null, null);

    public ItemAmounts {
        products = orZero(products);
        discount = orZero(discount);
        freight = orZero(freight);
        insurance = orZero(insurance);
        otherExpenses = orZero(otherExpenses);
        ipi = orZero(ipi);
        icmsSt = orZero(icmsSt);
        fcpSt = orZero(fcpSt);
    }

    public BigDecimal accountingValue() {
        return products.subtract(discount).add(freight).add(insurance).add(otherExpenses).add(ipi).add(icmsSt).add(fcpSt);
    }

    public ItemAmounts plus(ItemAmounts other) {
        return new ItemAmounts(products.add(other.products), discount.add(other.discount), freight.add(other.freight),
                insurance.add(other.insurance), otherExpenses.add(other.otherExpenses), ipi.add(other.ipi),
                icmsSt.add(other.icmsSt), fcpSt.add(other.fcpSt));
    }

    private static BigDecimal orZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
