package br.com.cshub.taxify.service.platformplan;

import br.com.cshub.taxify.domain.platformplan.PlanAssignmentQuote;
import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms.Tier;
import br.com.cshub.taxify.enumerated.PlanPriceStatus;
import br.com.cshub.taxify.enumerated.PlanPricingModel;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The calculation memory of a plan assignment (VP-RN-05), in Portuguese whatever the request's language: it is
 * written once in {@code quote_memory} and shown as it is (the trail of the contract). Display only - the amounts were
 * calculated by {@code PlanAssignmentCalculator}; here they are only formatted.
 */
@Component
public class PlanAssignmentTexts {

    private static final String PREFIX = "plan.assignment.memory.";
    private static final Locale PT = Locale.forLanguageTag("pt-BR");
    private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final MessageSource messages;

    public PlanAssignmentTexts(MessageSource messages) {
        this.messages = messages;
    }

    /**
     * @param countedAt when the companies were counted (Recife)
     */
    public List<String> memory(String planName, PlanPriceStatus priceStatus, PlanPricingModel model,
                               PlanAssignmentQuote quote, LocalDateTime countedAt) {
        List<String> lines = new ArrayList<>();
        lines.add(priceStatus == PlanPriceStatus.PROVISIONAL
                ? text("plan.provisional", planName, String.valueOf(quote.versionNumber()))
                : text("plan", planName, String.valueOf(quote.versionNumber())));
        lines.add(text("model." + model.name()));
        String at = AT.format(countedAt);
        lines.add(quote.calculatedTier() == null
                ? text("companies", at, String.valueOf(quote.companiesCounted()))
                : text("companies.tier", at, String.valueOf(quote.companiesCounted()), range(quote.calculatedTier())));
        if (quote.tier() == null) {
            lines.add(text("monthly", money(quote.monthlyAmount())));
        } else {
            lines.add(text(quote.tierChosen() ? "tier.chosen" : "tier.calculated", range(quote.tier()),
                    money(quote.monthlyAmount())));
        }
        if (quote.annualGross() == null) {
            lines.add(text("cycle.monthly", money(quote.cycleAmount())));
        } else {
            BigDecimal factor = HUNDRED.subtract(quote.annualDiscountPercent()).movePointLeft(2);
            lines.add(text("cycle.annual", number(quote.monthlyAmount()), number(quote.annualGross()),
                    format("0.##", quote.annualDiscountPercent()), format("0.00##", factor), number(quote.cycleAmount())));
        }
        return lines;
    }

    private String range(Tier tier) {
        return tier.toCompanies() == null
                ? text("range.open", String.valueOf(tier.fromCompanies()))
                : text("range", String.valueOf(tier.fromCompanies()), String.valueOf(tier.toCompanies()));
    }

    private String text(String key, String... args) {
        return messages.getMessage(PREFIX + key, args, PT);
    }

    private static String money(BigDecimal value) {
        return "R$ " + number(value);
    }

    private static String number(BigDecimal value) {
        return format("#,##0.00", value.setScale(2, RoundingMode.HALF_UP));
    }

    private static String format(String pattern, BigDecimal value) {
        DecimalFormat format = new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(PT));
        format.setRoundingMode(RoundingMode.HALF_UP);
        return format.format(value);
    }
}
