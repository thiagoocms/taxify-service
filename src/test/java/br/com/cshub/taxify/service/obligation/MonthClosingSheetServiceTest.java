package br.com.cshub.taxify.service.obligation;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.obligation.ObligationType;
import br.com.cshub.taxify.dto.assessment.AssessmentAlertDTO;
import br.com.cshub.taxify.dto.assessment.PeriodClosingDTO;
import br.com.cshub.taxify.dto.assessment.TaxAssessmentDTO;
import br.com.cshub.taxify.dto.assessment.TaxEstimateDTO;
import br.com.cshub.taxify.dto.obligation.MonthClosingDTOs;
import br.com.cshub.taxify.enumerated.TaxRegime;
import br.com.cshub.taxify.mapper.MonthClosingMapper;
import br.com.cshub.taxify.repository.EfiscoExtractRepository;
import br.com.cshub.taxify.service.assessment.TaxAssessmentService;
import br.com.cshub.taxify.service.fronteira.FronteiraService;
import br.com.cshub.taxify.service.retention.RetentionCalculator;
import br.com.cshub.taxify.service.retention.RetentionCalculator.Nature;
import br.com.cshub.taxify.service.retention.RetentionCalculator.Retention;
import br.com.cshub.taxify.service.retention.RetentionCalculator.Tax;
import br.com.cshub.taxify.validation.CompanyValidation;
import br.com.cshub.taxify.validation.MonthClosingValidation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The blocks of the sheet (FM-RN-10 to FM-RN-14) with the numbers of the spec: CA-12 (the Simples company of CT-06 of the
 * assessment: DAS_I 1.983,75 and DAS_III 982,50 with the preview warning), CA-13 and CT-16 (IRRF 15,00 + 30,00 = DARF 1708 of
 * 45,00 due on 18/12/2026; PCC 4,65 + 9,30 = DARF 5952 of 13,95) and CA-14 (PIS and COFINS, never IRPJ or CSLL). The values
 * come from the origins as they are - nothing is recalculated here.
 */
class MonthClosingSheetServiceTest {

    private static final YearMonth NOVEMBER = YearMonth.parse("2026-11");
    private static final UUID COMPANY_ID = UUID.randomUUID();

    private final MonthClosingAccess access = mock(MonthClosingAccess.class);
    private final CompanyValidation companyValidation = mock(CompanyValidation.class);
    private final ObligationLineService lineService = mock(ObligationLineService.class);
    private final TaxAssessmentService assessmentService = mock(TaxAssessmentService.class);
    private final RetentionCalculator retentionCalculator = mock(RetentionCalculator.class);
    private final EfiscoExtractRepository extractRepository = mock(EfiscoExtractRepository.class);
    private final FronteiraService fronteiraService = mock(FronteiraService.class);
    private final MessageService messages = mock(MessageService.class);
    private MonthClosingSheetService service;
    private Company company;

    @BeforeEach
    void setUp() {
        when(messages.getMessage(anyString())).thenAnswer(call -> call.getArgument(0));
        when(messages.getMessage(anyString(), any(String[].class))).thenAnswer(call -> call.getArgument(0));
        Clock clock = Clock.fixed(Instant.parse("2026-12-15T13:00:00Z"), ZoneId.of("America/Recife"));
        MonthClosingValidation validation = new MonthClosingValidation(messages, clock);
        service = new MonthClosingSheetService(access, validation, companyValidation, lineService, assessmentService, retentionCalculator,
                extractRepository, fronteiraService, new MonthClosingMapper(messages), messages);
        company = new Company(COMPANY_ID);
        company.setName("Empresa Exemplo Ltda");
        when(companyValidation.checkExist(COMPANY_ID)).thenReturn(company);
        when(lineService.linesOf(any(), eq(NOVEMBER))).thenReturn(new ObligationLineService.Result(Map.of(COMPANY_ID, List.of()),
                Map.<String, ObligationType>of(), false, java.util.Set.of(2026)));
        when(retentionCalculator.compute(any(), eq(NOVEMBER))).thenReturn(new RetentionCalculator.Result(List.of(), List.of()));
        when(extractRepository.findByCompany_IdAndPeriodAndDeletedIsFalse(any(), anyString())).thenReturn(Optional.empty());
    }

    @Test
    void ca12_theSimplesBlockCarriesTheDasLinesOfTheAssessmentAndTheFixedWarning() {
        when(assessmentService.assess(COMPANY_ID, "2026-11")).thenReturn(assessment(TaxRegime.SIMPLES_NACIONAL, List.of(
                new TaxEstimateDTO("DAS_I", "DAS - Anexo I", new BigDecimal("15000.00"), new BigDecimal("13.2250"),
                        new BigDecimal("1983.75"), "Revenda de mercadorias, 3ª faixa"),
                new TaxEstimateDTO("DAS_III", "DAS - Anexo III", new BigDecimal("7500.00"), new BigDecimal("13.1000"),
                        new BigDecimal("982.50"), "Serviços, 3ª faixa"))));

        MonthClosingDTOs.Block simples = service.sheet(COMPANY_ID, "2026-11").blocks().simples();

        assertThat(simples.origin()).isEqualTo("ASSESSMENT");
        assertThat(simples.lines()).extracting(MonthClosingDTOs.BlockLine::amount).containsExactly("1983.75", "982.50");
        assertThat(simples.lines()).extracting(MonthClosingDTOs.BlockLine::rate).containsExactly("13.2250", "13.1000");
        assertThat(simples.lines().get(0).memo()).contains("3ª faixa").contains("RBT12 R$ 120000.00");
        assertThat(simples.warnings()).containsExactly("monthClosing.simples.warning");
    }

    @Test
    void simplesWithRetainedIssGetsALineWithTheTotalAndTheCount() {
        when(assessmentService.assess(COMPANY_ID, "2026-11")).thenReturn(assessment(TaxRegime.SIMPLES_NACIONAL, List.of()));
        when(retentionCalculator.compute(any(), eq(NOVEMBER))).thenReturn(new RetentionCalculator.Result(List.of(
                retention(Nature.A_COMPENSAR, Tax.ISS, "20.00", null), retention(Nature.A_COMPENSAR, Tax.ISS, "30.50", null)), List.of()));

        MonthClosingDTOs.Block simples = service.sheet(COMPANY_ID, "2026-11").blocks().simples();

        assertThat(simples.lines()).hasSize(1);
        assertThat(simples.lines().get(0).amount()).isEqualTo("50.50");
        assertThat(simples.lines().get(0).description()).isEqualTo("monthClosing.simples.iss.description");
    }

    @Test
    void ca13_ct16_theRetentionsBlockSumsByDarfCodeWithTheDueDate() {
        LocalDate due = LocalDate.of(2026, 12, 18);
        when(assessmentService.assess(COMPANY_ID, "2026-11")).thenReturn(assessment(TaxRegime.LUCRO_REAL, List.of()));
        when(retentionCalculator.compute(any(), eq(NOVEMBER))).thenReturn(new RetentionCalculator.Result(List.of(
                retention(Nature.A_RECOLHER, Tax.IRRF, "15.00", due), retention(Nature.A_RECOLHER, Tax.IRRF, "30.00", due),
                retention(Nature.A_RECOLHER, Tax.PIS, "0.65", due), retention(Nature.A_RECOLHER, Tax.COFINS, "3.00", due),
                retention(Nature.A_RECOLHER, Tax.CSLL, "1.00", due), retention(Nature.A_RECOLHER, Tax.PIS, "4.00", due),
                retention(Nature.A_RECOLHER, Tax.COFINS, "5.30", due),
                // what the company suffered is not to be paid: it stays out of the block
                retention(Nature.A_COMPENSAR, Tax.IRRF, "99.00", null)), List.of()));

        MonthClosingDTOs.Block block = service.sheet(COMPANY_ID, "2026-11").blocks().retentions();

        assertThat(block.origin()).isEqualTo("RETENTIONS");
        assertThat(block.lines()).hasSize(2);
        assertThat(block.lines().get(0).description()).isEqualTo("monthClosing.retentions.darf1708");
        assertThat(block.lines().get(0).amount()).isEqualTo("45.00");
        assertThat(block.lines().get(0).dueDate()).isEqualTo(due);
        assertThat(block.lines().get(1).description()).isEqualTo("monthClosing.retentions.darf5952");
        assertThat(block.lines().get(1).amount()).isEqualTo("13.95");
        assertThat(block.lines().get(1).dueDate()).isEqualTo(due);
    }

    @Test
    void inssIsListedWithoutADarf() {
        when(assessmentService.assess(COMPANY_ID, "2026-11")).thenReturn(assessment(TaxRegime.LUCRO_REAL, List.of()));
        when(retentionCalculator.compute(any(), eq(NOVEMBER))).thenReturn(new RetentionCalculator.Result(List.of(
                retention(Nature.A_RECOLHER, Tax.INSS, "110.00", LocalDate.of(2026, 12, 18))), List.of()));

        MonthClosingDTOs.Block block = service.sheet(COMPANY_ID, "2026-11").blocks().retentions();

        assertThat(block.lines()).hasSize(1);
        assertThat(block.lines().get(0).description()).isEqualTo("monthClosing.retentions.inss");
        assertThat(block.lines().get(0).amount()).isEqualTo("110.00");
    }

    @Test
    void noRetentionToPayMeansNoBlock() {
        when(assessmentService.assess(COMPANY_ID, "2026-11")).thenReturn(assessment(TaxRegime.LUCRO_REAL, List.of()));
        assertThat(service.sheet(COMPANY_ID, "2026-11").blocks().retentions()).isNull();
    }

    @Test
    void ca14_thePresumidoBlockHasPisAndCofinsAndNeverIrpjNorCsll() {
        when(assessmentService.assess(COMPANY_ID, "2026-11")).thenReturn(assessment(TaxRegime.LUCRO_PRESUMIDO, List.of(
                new TaxEstimateDTO("PIS", "PIS (cumulativo)", new BigDecimal("10000.00"), new BigDecimal("0.6500"), new BigDecimal("65.00"), null),
                new TaxEstimateDTO("COFINS", "COFINS (cumulativo)", new BigDecimal("10000.00"), new BigDecimal("3.0000"), new BigDecimal("300.00"), null),
                new TaxEstimateDTO("IRPJ", "IRPJ (presumido)", new BigDecimal("800.00"), new BigDecimal("15.0000"), new BigDecimal("120.00"), "trimestral"),
                new TaxEstimateDTO("CSLL", "CSLL (presumido)", new BigDecimal("1200.00"), new BigDecimal("9.0000"), new BigDecimal("108.00"), "trimestral"))));

        MonthClosingDTOs.Block block = service.sheet(COMPANY_ID, "2026-11").blocks().presumido();

        assertThat(block.lines()).extracting(MonthClosingDTOs.BlockLine::amount).containsExactly("65.00", "300.00");
        assertThat(block.lines()).extracting(MonthClosingDTOs.BlockLine::description).noneMatch(text -> text.contains("IRPJ") || text.contains("CSLL"));
        assertThat(service.sheet(COMPANY_ID, "2026-11").blocks().simples()).isNull();
    }

    @Test
    void theHolidaysWarningNamesTheYearsWithoutHolidays() {
        when(assessmentService.assess(COMPANY_ID, "2026-11")).thenReturn(assessment(TaxRegime.LUCRO_REAL, List.of()));
        MonthClosingDTOs.Sheet sheet = service.sheet(COMPANY_ID, "2026-11");
        assertThat(sheet.holidaysLoaded()).isFalse();
        assertThat(sheet.holidaysWarning()).isEqualTo("monthClosing.holidays.notLoaded");
    }

    // ------------------------------------------------------------------ builders

    private static Retention retention(Nature nature, Tax tax, String amount, LocalDate due) {
        return new Retention("k", null, "NFSE", UUID.randomUUID(), "1", LocalDateTime.of(2026, 11, 10, 10, 0), NOVEMBER, "Contraparte Exemplo",
                "98765432000198", nature, tax, new BigDecimal(amount), new BigDecimal("1000.00"), due, "acao", false);
    }

    private static TaxAssessmentDTO assessment(TaxRegime regime, List<TaxEstimateDTO> taxes) {
        BigDecimal total = taxes.stream().map(TaxEstimateDTO::amount).filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new TaxAssessmentDTO(COMPANY_ID.toString(), "Empresa Exemplo Ltda", "11222333000181", "2026-11", regime, regime.label(), null,
                null, null, 0L, new BigDecimal("120000.00"), false, BigDecimal.ZERO, taxes, total,
                List.<AssessmentAlertDTO>of(), List.of(), PeriodClosingDTO.open(0), null);
    }
}
