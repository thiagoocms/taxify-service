package br.com.cshub.taxify.service.taxifybilling;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.platformplan.PlanQuote;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The calculation memory of a quote (CC-RN-01d) in the request's language: version, model, companies counted, tier,
 * monthly, and the annual with its discount. Display only: the amounts were calculated by
 * {@code PlanQuoteCalculator}; here they are only formatted.
 */
@Component
public class PlanQuoteTexts {

    private static final String PREFIX = "billing.quote.memory.";
    private static final Locale PT_BR = Locale.forLanguageTag("pt-BR");

    private final MessageService messages;

    public PlanQuoteTexts(MessageService messages) {
        this.messages = messages;
    }

    public List<String> memory(PlanQuote quote) {
        List<String> lines = new ArrayList<>();
        lines.add(text("version", String.valueOf(quote.versionNumber())));
        lines.add(text("model." + quote.pricingModel().name()));
        lines.add(text("companies", String.valueOf(quote.companiesCounted())));
        if (quote.tier() != null) {
            lines.add(quote.tier().toCompanies() == null
                    ? text("tier.open", String.valueOf(quote.tier().fromCompanies()), money(quote.monthlyAmount()))
                    : text("tier", String.valueOf(quote.tier().fromCompanies()), String.valueOf(quote.tier().toCompanies()),
                    money(quote.monthlyAmount())));
        }
        lines.add(text("monthly", money(quote.monthlyAmount())));
        if (quote.annualAmount() == null) {
            lines.add(text("annual.disabled"));
        } else {
            lines.add(text("annual", money(quote.monthlyAmount()), money(quote.annualGross()),
                    percent(quote.annualDiscountPercent()), money(quote.annualAmount())));
        }
        return lines;
    }

    private String text(String key, String... args) {
        return messages.getMessage(PREFIX + key, args);
    }

    private String money(BigDecimal value) {
        return "R$ " + format("#,##0.00", value.setScale(2, RoundingMode.HALF_UP));
    }

    private String percent(BigDecimal value) {
        return format("0.##", value);
    }

    private static String format(String pattern, BigDecimal value) {
        boolean portuguese = "pt".equals(LocaleContextHolder.getLocale().getLanguage());
        DecimalFormat format = new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(portuguese ? PT_BR : Locale.US));
        format.setRoundingMode(RoundingMode.HALF_UP);
        return format.format(value);
    }
}
