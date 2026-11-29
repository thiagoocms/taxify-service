package br.com.cshub.taxify.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Contracting the Taxify (spec 2026-11-29, section 8). Delivery 1 has no gateway: with the checkout off (the default)
 * or the gateway NONE, the final button is a contracting request (CC-RN-04). Delivery 1 never charges anything:
 * {@link #isCheckoutActive()} is false even with the variable on, until the checkout of delivery 2 exists.
 */
@Component
@ConfigurationProperties(prefix = "taxify.billing")
public class TaxifyBillingProperties {

    static final Set<String> KNOWN_METHODS = Set.of("PIX", "BOLETO", "CARD");

    /** TAXIFY_BILLING_CHECKOUT_ENABLED. */
    private boolean checkoutEnabled = false;
    /** TAXIFY_PAYMENT_GATEWAY: NONE (default), FAKE or a real adapter (delivery 2 onwards). */
    private String paymentGateway = "NONE";
    /** TAXIFY_BILLING_METHODS: PIX, BOLETO, CARD (comma); empty = "Formas de pagamento a definir" (CC-RN-02). */
    private List<String> methods = new ArrayList<>();
    /** TAXIFY_PLATFORM_SALES_EMAIL: where the contracting requests go; empty = console only. */
    private String platformSalesEmail = "";

    /** Delivery 1: no checkout exists yet, so it is never active (the request is always the way). */
    public boolean isCheckoutActive() {
        return false;
    }

    /** The configured methods, upper case, only the known ones, in the order given. */
    public List<String> offeredMethods() {
        return methods.stream()
                .filter(method -> method != null && !method.isBlank())
                .map(method -> method.strip().toUpperCase(Locale.ROOT))
                .filter(KNOWN_METHODS::contains)
                .distinct()
                .toList();
    }

    public boolean isCheckoutEnabled() {
        return checkoutEnabled;
    }

    public void setCheckoutEnabled(boolean checkoutEnabled) {
        this.checkoutEnabled = checkoutEnabled;
    }

    public String getPaymentGateway() {
        return paymentGateway;
    }

    public void setPaymentGateway(String paymentGateway) {
        this.paymentGateway = paymentGateway;
    }

    public List<String> getMethods() {
        return methods;
    }

    public void setMethods(List<String> methods) {
        this.methods = methods == null ? new ArrayList<>() : methods;
    }

    public String getPlatformSalesEmail() {
        return platformSalesEmail;
    }

    public void setPlatformSalesEmail(String platformSalesEmail) {
        this.platformSalesEmail = platformSalesEmail;
    }
}
