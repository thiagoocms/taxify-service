package br.com.cshub.taxify.service.taxifybilling;

import br.com.cshub.taxify.enumerated.FirmSubscriptionStatus;
import br.com.cshub.taxify.enumerated.PlanCycle;
import br.com.cshub.taxify.integration.mail.MailMessage;

import java.util.List;

/**
 * The e-mail of a contracting request to the CS Hub (CC-RN-04): the firm's name, the plan's name, the cycle, the
 * firm's situation and the console's link. Never the CNPJ, an amount, nor the client's e-mail or phone (they are in
 * the console).
 */
public final class BillingMailTemplates {

    static final String CONSOLE_PATH = "/plataforma/pedidos-contratacao";

    private BillingMailTemplates() {
    }

    public static MailMessage contactRequest(String to, String firmName, String planName, PlanCycle cycle,
                                             FirmSubscriptionStatus firmStatus, String publicUrl) {
        String plan = planName == null ? "nenhum (quer conversar com a CS Hub)" : planName;
        String cycleText = cycle == null ? "-" : cycle == PlanCycle.ANNUAL ? "anual" : "mensal";
        String body = """
                Olá!

                O escritório %s pediu a contratação do Taxify.

                Plano escolhido: %s
                Ciclo: %s
                Situação do escritório: %s

                Os dados de contato e de cobrança estão no console:
                %s

                Taxify - CS Hub
                """.formatted(firmName, plan, cycleText, situation(firmStatus), stripSlash(publicUrl) + CONSOLE_PATH);
        return new MailMessage(List.of(to), "Pedido de contratação do Taxify", body);
    }

    static String situation(FirmSubscriptionStatus status) {
        if (status == null) {
            return "-";
        }
        return switch (status) {
            case TRIAL -> "em teste grátis";
            case ACTIVE -> "ativo";
            case PAST_DUE -> "pagamento em atraso";
            case BLOCKED -> "somente leitura";
            case SUSPENDED -> "suspenso";
            case CANCELED -> "cancelado";
            case PENDING_VERIFICATION -> "cadastro não verificado";
        };
    }

    private static String stripSlash(String url) {
        String value = url == null ? "" : url.strip();
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
