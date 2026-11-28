package br.com.cshub.taxify.service.reform;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.reform.IbsCbsMath;
import br.com.cshub.taxify.domain.reform.IbsCbsRateValues;
import br.com.cshub.taxify.domain.reform.simulation.ClassCodeEvaluation;
import br.com.cshub.taxify.domain.reform.simulation.ClassCodeRow;
import br.com.cshub.taxify.domain.reform.simulation.ClassTableVersion;
import br.com.cshub.taxify.domain.reform.simulation.IbsCbsSimulation;
import br.com.cshub.taxify.domain.reform.simulation.IbsCbsSimulation.TaxLine;
import br.com.cshub.taxify.domain.reform.simulation.IbsCbsSimulation.Totals;
import br.com.cshub.taxify.dto.reform.IbsCbsSimulationDTO.Message;
import br.com.cshub.taxify.dto.reform.IbsCbsSimulationDTO.Step;
import br.com.cshub.taxify.enumerated.ClassCodeSituation;
import br.com.cshub.taxify.enumerated.IbsCbsRateStatus;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationReason;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationWarning;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * The texts of a simulation (spec 2026-11-28, CA-RN-08 and section 5): reasons, warnings and the memória de cálculo
 * step by step, from messages_*.properties, with numbers in the request's locale (pt: {@code 1.000,00}, rates with 4
 * places). Only formatting - every number comes from {@link IbsCbsSimulation}; nothing is computed here.
 */
@Component
public class IbsCbsSimulationTexts {

    private static final String PREFIX = "reform.simulation.";
    private static final Locale PT_BR = Locale.forLanguageTag("pt-BR");
    private static final int RATE_PLACES = 4;

    private final MessageService messages;

    public IbsCbsSimulationTexts(MessageService messages) {
        this.messages = messages;
    }

    public List<Message> reasons(IbsCbsSimulation simulation) {
        return simulation.reasons().stream()
                .map(reason -> new Message(reason.name(), reasonText(reason, simulation)))
                .toList();
    }

    public List<Message> warnings(IbsCbsSimulation simulation) {
        return simulation.warnings().stream()
                .map(warning -> new Message(warning.name(), warningText(warning, simulation)))
                .toList();
    }

    /** CA-RN-08: base, rates, classification, then one line per tax, IBS and total - or the reason it stopped. */
    public List<Step> steps(IbsCbsSimulation simulation) {
        List<Step> steps = new ArrayList<>();
        steps.add(new Step(1, text("step.base.label"), text("step.base.formula"), money(simulation.input().amount())));
        steps.add(rateStep(simulation));
        steps.add(classificationStep(simulation));
        if (!simulation.calculated()) {
            String why = reasons(simulation).stream().map(Message::text).collect(Collectors.joining(" "));
            steps.add(new Step(4, text("step.not.calculated.label"), why, text("none")));
            return steps;
        }
        int order = 4;
        for (TaxLine line : simulation.taxes()) {
            steps.add(new Step(order++, text("tax." + line.tax().name()), taxFormula(line), money(line.amount())));
        }
        Totals totals = simulation.totals();
        steps.add(new Step(order++, text("step.ibs.label"),
                text("step.ibs.formula", number(totals.ibsStateAmount()), number(totals.ibsMunicipalAmount())),
                money(totals.ibsAmount())));
        steps.add(new Step(order, text("step.total.label"),
                text("step.total.formula", number(totals.ibsAmount()), number(totals.cbsAmount())),
                money(totals.totalAmount())));
        return steps;
    }

    /** The status as shown (Lei, Pendente, Estimativa). */
    public String status(IbsCbsRateStatus status) {
        return text("status." + status.name());
    }

    // ------------------------------------------------------------------ steps

    private Step rateStep(IbsCbsSimulation simulation) {
        String year = String.valueOf(simulation.input().year());
        IbsCbsRateValues rate = simulation.rate();
        if (rate == null) {
            return new Step(2, text("step.rate.label", year), text("step.rate.missing", year), text("none"));
        }
        String basis = rate.legalBasis() == null ? text("none") : rate.legalBasis();
        return new Step(2, text("step.rate.label", year),
                text("step.rate.formula", rate(rate.cbsRate()), rate(rate.ibsStateRate()), rate(rate.ibsMunicipalRate()), basis),
                status(rate.status()));
    }

    private Step classificationStep(IbsCbsSimulation simulation) {
        ClassCodeEvaluation classification = simulation.classification();
        String label = text("step.class.label");
        if (classification.situation() == ClassCodeSituation.NOT_INFORMED) {
            return new Step(3, label, text("step.class.none"), text("step.class.full"));
        }
        ClassCodeRow row = classification.row();
        if (row == null) {
            return new Step(3, label, text("step.class.code", classification.classCode()),
                    text("class.situation." + classification.situation().name()));
        }
        String formula = text("step.class.row", row.classCode(), row.cst(), orNone(row.cstDescription()), row.description(),
                versionOf(classification));
        return new Step(3, label, formula, classificationValue(simulation));
    }

    private String classificationValue(IbsCbsSimulation simulation) {
        if (simulation.reasons().contains(IbsCbsSimulationReason.CST_NOT_SIMULATED)) {
            return text("step.class.not.simulated");
        }
        if (simulation.reasons().contains(IbsCbsSimulationReason.REDUCTION_MISSING)) {
            return text("step.class.reduction.missing");
        }
        if (IbsCbsMath.FULL_CST.equals(simulation.appliedCst())) {
            return text("step.class.full");
        }
        if (isZero(simulation.ibsReduction()) && isZero(simulation.cbsReduction())) {
            return text("step.class.reduced.zero");
        }
        return text("step.class.reduced", rate(simulation.ibsReduction()), rate(simulation.cbsReduction()));
    }

    private String taxFormula(TaxLine line) {
        if (isZero(line.reduction())) {
            return text("step.tax.formula", number(line.base()), rate(line.nominalRate()));
        }
        return text("step.tax.formula.reduced", number(line.base()), rate(line.nominalRate()), rate(line.reduction()),
                rate(line.effectiveRate()));
    }

    // ------------------------------------------------------------------ reasons and warnings

    private String reasonText(IbsCbsSimulationReason reason, IbsCbsSimulation simulation) {
        String key = "reason." + reason.name();
        String year = String.valueOf(simulation.input().year());
        String code = simulation.input().classCode();
        String version = versionOf(simulation.classification());
        return switch (reason) {
            case NO_RATE_FOR_YEAR -> text(key, year);
            case RATE_INCOMPLETE -> text(key, year, status(simulation.rate().status()));
            case CLASS_TABLE_MISSING -> text(key);
            case CLASS_CODE_UNKNOWN -> text(key, code, version);
            case CLASS_CODE_NOT_IN_FORCE -> text(key, code, when(simulation), version);
            case REDUCTION_MISSING -> text(key, version, code);
            case CST_NOT_SIMULATED -> text(key, simulation.appliedCst(), orNone(simulation.classification().row().cstDescription()));
        };
    }

    private String warningText(IbsCbsSimulationWarning warning, IbsCbsSimulation simulation) {
        String key = "warning." + warning.name();
        return switch (warning) {
            case RATE_NOT_LAW -> text(key, String.valueOf(simulation.input().year()), status(simulation.rate().status()));
            case CLASS_TABLE_STALE -> text(key, String.valueOf(simulation.classification().activeTable().daysSinceUpdate()));
            case NCM_UNKNOWN -> text(key, simulation.input().ncm(), orNone(simulation.ncm().tableVersionLabel()));
            case NCM_NOT_IN_FORCE -> text(key, simulation.input().ncm(), date(simulation.input().referenceDate()));
            case REDUCTION_IGNORED, NO_CLASS_CODE, TEST_YEAR, SIMULATION_ONLY -> text(key);
        };
    }

    /** "em 10/03/2026" with the operation date, "em 2026" without one. */
    private String when(IbsCbsSimulation simulation) {
        LocalDate date = simulation.input().operationDate();
        return date == null ? String.valueOf(simulation.input().year()) : date(date);
    }

    private String versionOf(ClassCodeEvaluation classification) {
        ClassTableVersion table = classification.citedTable();
        return table == null ? text("none") : table.versionLabel();
    }

    // ------------------------------------------------------------------ formatting

    private String text(String key, String... args) {
        return messages.getMessage(PREFIX + key, args);
    }

    private String money(BigDecimal value) {
        return text("money", number(value));
    }

    /** Amounts: 2 places, the locale's grouping ({@code 1.000,00}). */
    private String number(BigDecimal value) {
        return format("#,##0.00", value.setScale(2, RoundingMode.HALF_UP));
    }

    /**
     * Rates and reductions: 4 places HALF_UP - display only (the amount used the 10 places, CA-RN-07). A rate still
     * missing in a PENDING year is shown as "—".
     */
    private String rate(BigDecimal value) {
        return value == null ? text("none") : format("#,##0.0000", value.setScale(RATE_PLACES, RoundingMode.HALF_UP));
    }

    private String date(LocalDate date) {
        String pattern = isPortuguese() ? "dd/MM/yyyy" : "MM/dd/yyyy";
        return date.format(DateTimeFormatter.ofPattern(pattern));
    }

    private String format(String pattern, BigDecimal value) {
        DecimalFormat format = new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(isPortuguese() ? PT_BR : Locale.US));
        format.setRoundingMode(RoundingMode.HALF_UP);
        return format.format(value);
    }

    private static boolean isPortuguese() {
        return "pt".equals(LocaleContextHolder.getLocale().getLanguage());
    }

    private String orNone(String value) {
        return value == null || value.isBlank() ? text("none") : value;
    }

    private static boolean isZero(BigDecimal value) {
        return value == null || value.signum() == 0;
    }
}
