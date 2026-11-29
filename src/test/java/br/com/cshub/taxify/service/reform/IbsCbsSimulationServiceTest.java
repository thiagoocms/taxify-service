package br.com.cshub.taxify.service.reform;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.config.IbsCbsSimulationProperties;
import br.com.cshub.taxify.config.StockSurveyProperties;
import br.com.cshub.taxify.support.FeatureServices;
import br.com.cshub.taxify.domain.reform.IbsCbsRate;
import br.com.cshub.taxify.domain.reform.IbsCbsRateValues;
import br.com.cshub.taxify.domain.reform.simulation.ClassCodeCatalog;
import br.com.cshub.taxify.domain.reform.simulation.ClassCodeLookup;
import br.com.cshub.taxify.domain.reform.simulation.ClassTableVersion;
import br.com.cshub.taxify.domain.reform.simulation.SimulationFixtures;
import br.com.cshub.taxify.dto.reform.IbsCbsSimulationDTO;
import br.com.cshub.taxify.dto.reform.IbsCbsSimulationDTO.Message;
import br.com.cshub.taxify.dto.reform.IbsCbsSimulationDTO.Step;
import br.com.cshub.taxify.dto.reform.IbsCbsSimulationRequestDTO;
import br.com.cshub.taxify.enumerated.ClassCodeSituation;
import br.com.cshub.taxify.enumerated.IbsCbsRateStatus;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationOutcome;
import br.com.cshub.taxify.enumerated.IbsCbsSimulationResultType;
import br.com.cshub.taxify.enumerated.OfficialTableSituation;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.repository.IbsCbsRateRepository;
import br.com.cshub.taxify.validation.IbsCbsSimulationValidation;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ReloadableResourceBundleMessageSource;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The Calculadora's application service (spec 2026-11-28) with the real texts (messages_pt/en) and the fictitious
 * table "TESTE v1": the flag (CA-RN-01), the answer of CA-CA-04 with its memória (CA-RN-08), the 400 with periods
 * (CT-CA-12), no cache between calls (CT-CA-23 and 24), the Recife clock (CT-CA-28) and the log (CA-CA-10).
 */
class IbsCbsSimulationServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-28T13:15:00Z"), ClockConfig.RECIFE);

    private final IbsCbsSimulationProperties properties = new IbsCbsSimulationProperties();
    private final IbsCbsRateRepository rates = mock(IbsCbsRateRepository.class);
    private final AtomicReference<ClassCodeCatalog> catalog = new AtomicReference<>(SimulationFixtures.catalog(SimulationFixtures.TEST_V1));
    private final CurrentUserService users = mock(CurrentUserService.class);
    private final Map<Integer, IbsCbsRateValues> yearRates = new HashMap<>();
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger serviceLog = (Logger) LoggerFactory.getLogger(IbsCbsSimulationService.class);

    @BeforeEach
    void setUp() {
        properties.setEnabled(true);
        when(users.currentUserIdClaim()).thenReturn(Optional.of("00000000-0000-0000-0000-00000000ca01"));
        when(rates.findFirstByIdAndDeletedIsFalse(anyInt())).thenAnswer(call -> {
            Integer year = call.getArgument(0);
            return Optional.ofNullable(yearRates.get(year)).map(values -> new IbsCbsRate(year, values));
        });
        rate(2026, SimulationFixtures.RATE_2026);
        LocaleContextHolder.setLocale(Locale.forLanguageTag("pt-BR"));
        logs.start();
        serviceLog.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        serviceLog.detachAppender(logs);
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void ca01FlagOffIsA404WithoutAnyQuery() {
        properties.setEnabled(false);
        ResourceNotFoundException error = catchThrowableOfType(ResourceNotFoundException.class,
                () -> service(CLOCK).simulate(body(2026, "1000.00", "200010", null, "2026-03-10")));
        assertThat(error.getCode()).isEqualTo("error.reform.simulation.disabled");
        verifyNoInteractions(rates);
    }

    @Test
    void ca04ReducedCodeWithTheMemory() {
        IbsCbsSimulationDTO result = service(CLOCK).simulate(body(2026, "1000.00", "200010", null, "2026-03-10"));

        assertThat(result.outcome()).isEqualTo(IbsCbsSimulationOutcome.CALCULATED);
        assertThat(result.resultType()).isEqualTo(IbsCbsSimulationResultType.OFFICIAL);
        assertThat(result.amount()).isEqualTo(new BigDecimal("1000.00"));
        assertThat(result.rate().status()).isEqualTo(IbsCbsRateStatus.LAW);
        assertThat(result.rate().cbsRate()).isEqualTo(new BigDecimal("0.9000"));
        assertThat(result.classification().situation()).isEqualTo(ClassCodeSituation.IN_FORCE);
        assertThat(result.classification().cst()).isEqualTo("200");
        assertThat(result.classification().ibsReduction()).isEqualTo(new BigDecimal("40.0000"));
        assertThat(result.classification().cbsReduction()).isEqualTo(new BigDecimal("60.0000"));
        assertThat(result.classification().tableVersionLabel()).isEqualTo("TESTE v1");
        assertThat(result.classification().tableSituation()).isEqualTo(OfficialTableSituation.OK);
        assertThat(result.taxes()).extracting(IbsCbsSimulationDTO.Tax::effectiveRate)
                .containsExactly(new BigDecimal("0.3600"), new BigDecimal("0.0600"), new BigDecimal("0.0000"));
        assertThat(result.taxes()).extracting(IbsCbsSimulationDTO.Tax::amount)
                .containsExactly(new BigDecimal("3.60"), new BigDecimal("0.60"), new BigDecimal("0.00"));
        assertThat(result.totals().totalAmount()).isEqualTo(new BigDecimal("4.20"));
        assertThat(result.totals().ibsAmount()).isEqualTo(new BigDecimal("0.60"));
        assertThat(result.reasons()).isEmpty();
        assertThat(result.warnings()).extracting(Message::code).containsExactly("TEST_YEAR", "SIMULATION_ONLY");

        List<Step> steps = result.calculationSteps();
        assertThat(steps).extracting(Step::order).containsExactly(1, 2, 3, 4, 5, 6, 7, 8);
        assertThat(steps.get(0).value()).isEqualTo("R$ 1.000,00");
        assertThat(steps.get(1).label()).isEqualTo("Alíquotas de 2026");
        assertThat(steps.get(1).formula()).contains("CBS 0,9000%").contains("IBS estadual 0,1000%").contains("LC 214/2025: teste");
        assertThat(steps.get(1).value()).isEqualTo("Lei");
        assertThat(steps.get(2).formula()).contains("cClassTrib 200010").contains("CST 200").contains("tabela TESTE v1");
        assertThat(steps.get(2).value()).isEqualTo("Redução IBS 40,0000% · CBS 60,0000%");
        assertThat(steps.get(3).label()).isEqualTo("CBS");
        assertThat(steps.get(3).formula()).isEqualTo("1.000,00 × 0,9000% × (1 − 60,0000%) = 1.000,00 × 0,3600%");
        assertThat(steps.get(3).value()).isEqualTo("R$ 3,60");
        assertThat(steps.get(4).formula()).isEqualTo("1.000,00 × 0,1000% × (1 − 40,0000%) = 1.000,00 × 0,0600%");
        assertThat(steps.get(6).formula()).isEqualTo("IBS estadual 0,60 + IBS municipal 0,00");
        assertThat(steps.get(7).value()).isEqualTo("R$ 4,20");
        assertThat(result.calculatedAt().getOffset()).isEqualTo(ZoneOffset.ofHours(-3));
    }

    @Test
    void ca02OnlyNcmWithoutTable() {
        catalog.set(code -> ClassCodeLookup.noTable());
        IbsCbsSimulationDTO result = service(CLOCK).simulate(body(2026, "1000.00", null, "10063021", null));
        assertThat(result.totals().totalAmount()).isEqualTo(new BigDecimal("10.00"));
        assertThat(result.classification().situation()).isEqualTo(ClassCodeSituation.NOT_INFORMED);
        assertThat(result.classification().cst()).isEqualTo("000");
        assertThat(result.ncmInfo().situation().name()).isEqualTo("NOT_CHECKED");
        assertThat(result.warnings()).extracting(Message::code).containsExactly("NO_CLASS_CODE", "TEST_YEAR", "SIMULATION_ONLY");
        assertThat(result.calculationSteps().get(3).formula()).isEqualTo("1.000,00 × 0,9000%");
    }

    @Test
    void ca03NoTableIsNotCalculatedWithTheReason() {
        catalog.set(code -> ClassCodeLookup.noTable());
        IbsCbsSimulationDTO result = service(CLOCK).simulate(body(2026, "1000.00", "200010", null, null));
        assertThat(result.outcome()).isEqualTo(IbsCbsSimulationOutcome.NOT_CALCULATED);
        assertThat(result.reasons()).containsExactly(new Message("CLASS_TABLE_MISSING",
                "A tabela oficial de cClassTrib ainda não foi carregada no Taxify."));
        assertThat(result.taxes()).isEmpty();
        assertThat(result.totals()).isNull();
        assertThat(result.resultType()).isNull();
        assertThat(result.classification().situation()).isEqualTo(ClassCodeSituation.NO_TABLE);
        assertThat(result.classification().tableSituation()).isEqualTo(OfficialTableSituation.NO_TABLE);
        assertThat(result.calculationSteps()).hasSize(4);
        assertThat(result.calculationSteps().get(3).label()).isEqualTo("Não calculado");
        assertThat(result.calculationSteps().get(3).formula()).isEqualTo(result.reasons().getFirst().text());
    }

    @Test
    void ct09And10And19And20ReasonTexts() {
        assertThat(service(CLOCK).simulate(body(2026, "1000.00", "410001", null, null)).reasons().getFirst().text())
                .isEqualTo("CST 410 (Teste: CST 410): a Calculadora não simula este regime nesta fase.");
        assertThat(service(CLOCK).simulate(body(2026, "1000.00", "999999", null, null)).reasons().getFirst().text())
                .isEqualTo("cClassTrib 999999 não existe na tabela TESTE v1.");
        assertThat(service(CLOCK).simulate(body(2026, "1000.00", "200010", null, "2026-07-01")).reasons().getFirst().text())
                .isEqualTo("cClassTrib 200010 não está vigente em 01/07/2026 (tabela TESTE v1).");
        assertThat(service(CLOCK).simulate(body(2026, "1000.00", "200040", null, null)).reasons().getFirst().text())
                .isEqualTo("A tabela TESTE v1 não traz o percentual de redução do cClassTrib 200040.");
        IbsCbsSimulationDTO noRate = service(CLOCK).simulate(body(2030, "1000.00", null, "10063021", null));
        assertThat(noRate.rate()).isNull();
        assertThat(noRate.reasons().getFirst().text()).isEqualTo("Não há alíquotas de IBS/CBS cadastradas para 2030.");
        rate(2029, SimulationFixtures.RATE_2029);
        assertThat(service(CLOCK).simulate(body(2029, "1000.00", null, "10063021", null)).reasons().getFirst().text())
                .isEqualTo("As alíquotas de 2029 ainda não estão completas (status Pendente).");
    }

    @Test
    void ct12DateRequiredIsA400WithPeriodsAndALog() {
        BadRequestException error = catchThrowableOfType(BadRequestException.class,
                () -> service(CLOCK).simulate(body(2026, "1000.00", "200010", null, null)));
        assertThat(error.getCode()).isEqualTo("error.reform.simulation.date.required");
        assertThat(error.getExtras()).containsKey("periods");
        assertThat(messages()).anyMatch(m -> m.startsWith("reform.simulation.invalid code=error.reform.simulation.date.required"));
    }

    /** CST 200 with both reductions 0: the memória says the reduction has no effect, not "tributação integral". */
    @Test
    void reducedCstWithZeroReductions() {
        catalog.set(code -> ClassCodeLookup.found(SimulationFixtures.TEST_V1, SimulationFixtures.TEST_V1, List.of(
                SimulationFixtures.row("200", "200099", "2026-01-01", null, "0", "0", "Teste: redução zero"))));
        IbsCbsSimulationDTO result = service(CLOCK).simulate(body(2026, "1000.00", "200099", null, null));
        assertThat(result.totals().totalAmount()).isEqualTo(new BigDecimal("10.00"));
        assertThat(result.calculationSteps().get(2).value()).isEqualTo("Redução de 0% (sem efeito)");
        IbsCbsSimulationDTO full = service(CLOCK).simulate(body(2026, "1000.00", null, "10063021", null));
        assertThat(full.calculationSteps().get(2).value()).isEqualTo("Tributação integral (sem redução)");
    }

    @Test
    void ct22StaleTableWarning() {
        catalog.set(SimulationFixtures.catalog(SimulationFixtures.TEST_V1_STALE));
        IbsCbsSimulationDTO result = service(CLOCK).simulate(body(2026, "1000.00", "200010", null, "2026-03-10"));
        assertThat(result.warnings()).extracting(Message::text)
                .contains("A tabela de cClassTrib está há 61 dias sem atualização.");
        assertThat(result.classification().tableSituation()).isEqualTo(OfficialTableSituation.STALE);
    }

    @Test
    void ct05ReferenceWarningText() {
        rate(2027, SimulationFixtures.RATE_2027);
        IbsCbsSimulationDTO result = service(CLOCK).simulate(body(2027, "1000.00", "000001", null, null));
        assertThat(result.resultType()).isEqualTo(IbsCbsSimulationResultType.REFERENCE);
        assertThat(result.warnings().getFirst()).isEqualTo(new Message("RATE_NOT_LAW",
                "Alíquotas de 2027 com status Estimativa: resultado de referência, não oficial."));
    }

    @Test
    void ct23And24EveryCallReadsTheRateAndTheCatalogAgain() {
        IbsCbsSimulationService service = service(CLOCK);
        rate(2027, SimulationFixtures.RATE_2027);
        assertThat(service.simulate(body(2027, "1000.00", "000001", null, null)).resultType())
                .isEqualTo(IbsCbsSimulationResultType.REFERENCE);
        // instance A turned 2027 into LAW and activated "TESTE v2": the next simulation here uses both, no restart
        rate(2027, SimulationFixtures.rate(IbsCbsRateStatus.LAW, "8.8000", "0.1000", "0.0000"));
        catalog.set(SimulationFixtures.catalog(new ClassTableVersion("TESTE v2", LocalDate.of(2026, 11, 1),
                "https://exemplo.test/v2", OfficialTableSituation.OK, 0)));
        IbsCbsSimulationDTO after = service.simulate(body(2027, "1000.00", "000001", null, null));
        assertThat(after.resultType()).isEqualTo(IbsCbsSimulationResultType.OFFICIAL);
        assertThat(after.classification().tableVersionLabel()).isEqualTo("TESTE v2");
        verify(rates, times(2)).findFirstByIdAndDeletedIsFalse(2027);
    }

    @Test
    void ct28CalculatedAtUsesRecifeEvenWithTheJvmInUtc() {
        TimeZone previous = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
            Clock lastMinute = Clock.fixed(Instant.parse("2027-01-01T02:59:00Z"), ClockConfig.RECIFE);
            IbsCbsSimulationDTO result = service(lastMinute).simulate(body(2026, "1000.00", null, "10063021", null));
            assertThat(result.calculatedAt().getOffset()).isEqualTo(ZoneOffset.ofHours(-3));
            assertThat(result.calculatedAt().toLocalDate()).isEqualTo(LocalDate.of(2026, 12, 31));
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    @Test
    void ca10TheLogHasNoAmountNcmNorMemory() {
        service(CLOCK).simulate(body(2026, "4567.89", "200010", "10063021", "2026-03-10"));
        List<String> lines = messages();
        assertThat(lines).anyMatch(m -> m.startsWith("reform.simulation.done year=2026 outcome=CALCULATED reason=null"
                + " resultType=OFFICIAL cst=200 hasClassCode=true hasNcm=true"));
        assertThat(String.join("\n", lines)).doesNotContain("4567").doesNotContain("4.567").doesNotContain("10063021")
                .doesNotContain("×").doesNotContain("R$");
    }

    @Test
    void everyTextExistsInEnglish() {
        LocaleContextHolder.setLocale(Locale.US);
        rate(2027, SimulationFixtures.RATE_2027);
        rate(2029, SimulationFixtures.RATE_2029);
        catalog.set(SimulationFixtures.catalog(SimulationFixtures.TEST_V1_STALE));
        List<IbsCbsSimulationDTO> results = new ArrayList<>();
        for (IbsCbsSimulationRequestDTO body : List.of(body(2026, "1000.00", "200010", null, "2026-03-10"),
                body(2026, "1000.00", "000002", "10063021", null), body(2027, "1000.00", "000001", null, null),
                body(2026, "1000.00", "410001", null, null), body(2026, "1000.00", "999999", null, null),
                body(2026, "1000.00", "200050", null, null), body(2026, "1000.00", "200040", null, null),
                body(2029, "1000.00", null, "10063021", null), body(2030, "1000.00", null, "10063021", null))) {
            results.add(service(CLOCK).simulate(body));
        }
        catalog.set(code -> ClassCodeLookup.noTable());
        results.add(service(CLOCK).simulate(body(2026, "1000.00", "200010", null, null)));
        for (IbsCbsSimulationDTO result : results) {
            List<String> texts = new ArrayList<>();
            result.reasons().forEach(m -> texts.add(m.text()));
            result.warnings().forEach(m -> texts.add(m.text()));
            result.calculationSteps().forEach(s -> {
                texts.add(s.label());
                texts.add(s.formula());
                texts.add(s.value());
            });
            assertThat(texts).allSatisfy(text -> assertThat(text).isNotBlank().doesNotContain("reform.simulation")
                    .doesNotContain("{0}"));
        }
        assertThat(results.getFirst().calculationSteps().get(0).value()).isEqualTo("R$ 1,000.00");
        assertThat(results.getFirst().calculationSteps().get(3).formula())
                .isEqualTo("1,000.00 × 0.9000% × (1 − 60.0000%) = 1,000.00 × 0.3600%");
    }

    // ------------------------------------------------------------------ helpers

    private IbsCbsSimulationService service(Clock clock) {
        MessageService messages = messageService();
        ClassCodeCatalog current = code -> catalog.get().lookup(code);
        return new IbsCbsSimulationService(FeatureServices.ceilingsOnly(properties, new StockSurveyProperties()),
                new IbsCbsSimulationValidation(messages), rates, current,
                new UnavailableNcmCatalog(), new IbsCbsSimulationTexts(messages), users, clock);
    }

    private void rate(int year, IbsCbsRateValues values) {
        yearRates.put(year, values);
    }

    private List<String> messages() {
        return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    private static IbsCbsSimulationRequestDTO body(int year, String amount, String classCode, String ncm, String date) {
        return new IbsCbsSimulationRequestDTO(year, new BigDecimal(amount), classCode, ncm, date);
    }

    private static MessageService messageService() {
        ReloadableResourceBundleMessageSource source = new ReloadableResourceBundleMessageSource();
        source.setBasenames("classpath:/i18n/fields", "classpath:/i18n/errors", "classpath:/i18n/messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return new MessageService(source);
    }
}
