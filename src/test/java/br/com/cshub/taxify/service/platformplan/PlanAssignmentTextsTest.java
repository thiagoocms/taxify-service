package br.com.cshub.taxify.service.platformplan;

import br.com.cshub.taxify.domain.platformplan.PlanAssignmentCalculator;
import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms;
import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms.Tier;
import br.com.cshub.taxify.enumerated.PlanCycle;
import br.com.cshub.taxify.enumerated.PlanPriceStatus;
import br.com.cshub.taxify.enumerated.PlanPricingModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ReloadableResourceBundleMessageSource;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** VP-RN-05: the calculation memory written in the assignment, in Portuguese whatever the request's language. */
class PlanAssignmentTextsTest {

    private static final PlanVersionTerms FAIXA_TESTE = new PlanVersionTerms(PlanPriceStatus.PROVISIONAL,
            PlanPricingModel.TIERED_BY_COMPANIES, null,
            List.of(new Tier(1, 50, new BigDecimal("100.00")), new Tier(51, 100, new BigDecimal("180.00")),
                    new Tier(101, 200, new BigDecimal("300.00"))),
            true, new BigDecimal("15"), 200, 10, Set.of());
    private static final LocalDateTime AT = LocalDateTime.of(2026, 11, 30, 10, 15);

    private final PlanAssignmentTexts texts = new PlanAssignmentTexts(messages());

    private static ReloadableResourceBundleMessageSource messages() {
        ReloadableResourceBundleMessageSource source = new ReloadableResourceBundleMessageSource();
        source.setBasenames("classpath:/i18n/messages");
        source.setDefaultEncoding("UTF-8");
        return source;
    }

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    /** CT-VP-04: the example of the spec - 37 companies, tier 51-100 chosen, annual with 15%. */
    @Test
    void theMemoryOfTheSpec() {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        var quote = PlanAssignmentCalculator.quote(1, FAIXA_TESTE, PlanCycle.ANNUAL, 51, 37, 2);

        assertThat(texts.memory("Faixa Teste", PlanPriceStatus.PROVISIONAL, PlanPricingModel.TIERED_BY_COMPANIES, quote, AT))
                .containsExactly(
                        "Plano Faixa Teste, versão 1 (preço provisório).",
                        "Modelo: por faixa de empresas.",
                        "Empresas em uso em 30/11/2026 10:15 (Recife): 37. Faixa calculada: 1 a 50.",
                        "Faixa contratada: 51 a 100 (escolhida pela CS Hub): R$ 180,00 por mês.",
                        "Ciclo anual: 180,00 × 12 = 2.160,00; desconto de 15%: 2.160,00 × 0,85 = 1.836,00.");
    }

    /** CT-VP-01: "Fixo Teste" monthly - final price, fixed model, monthly cycle. */
    @Test
    void aFixedMonthlyMemory() {
        PlanVersionTerms fixed = new PlanVersionTerms(PlanPriceStatus.FINAL, PlanPricingModel.FIXED, new BigDecimal("123.45"),
                List.of(), true, new BigDecimal("10"), 10, 2, Set.of());
        var monthly = PlanAssignmentCalculator.quote(2, fixed, PlanCycle.MONTHLY, null, 3, 1);
        assertThat(texts.memory("Fixo Teste", PlanPriceStatus.FINAL, PlanPricingModel.FIXED, monthly, AT)).containsExactly(
                "Plano Fixo Teste, versão 2.",
                "Modelo: valor fixo por mês.",
                "Empresas em uso em 30/11/2026 10:15 (Recife): 3.",
                "Valor mensal: R$ 123,45.",
                "Ciclo mensal: R$ 123,45.");
        var annual = PlanAssignmentCalculator.quote(2, fixed, PlanCycle.ANNUAL, null, 3, 1);
        assertThat(texts.memory("Fixo Teste", PlanPriceStatus.FINAL, PlanPricingModel.FIXED, annual, AT).getLast())
                .isEqualTo("Ciclo anual: 123,45 × 12 = 1.481,40; desconto de 10%: 1.481,40 × 0,90 = 1.333,26.");
    }
}
