package br.com.cshub.taxify.service.fronteira;

import br.com.cshub.taxify.domain.fronteira.FronteiraAdjustment;
import br.com.cshub.taxify.dto.fronteira.FronteiraDTOs;
import br.com.cshub.taxify.dto.fronteira.FronteiraDTOs.Result;
import br.com.cshub.taxify.dto.fronteira.FronteiraRuleDTOs;
import br.com.cshub.taxify.enumerated.FronteiraAdjustmentMode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Fictitious month of the spec 2026-12-30 (section 11): the notes N1, N2, N3, their calculation and the adjustments. */
final class AdjustmentFixtures {

    static final String REASON = "Benefício fiscal: crédito presumido conforme Decreto nº 00.000/0000, art. 0º (fictício)";

    private AdjustmentFixtures() {
    }

    /** A note that is not canceled (the result only asks that). */
    static br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice liveNote() {
        return org.mockito.Mockito.mock(br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice.class);
    }

    static BigDecimal d(String value) {
        return new BigDecimal(value);
    }

    static FronteiraRuleDTOs.ItemCalc item(int number, String value, String min, String max, String treatment) {
        BigDecimal v = d(value);
        return new FronteiraRuleDTOs.ItemCalc(number, "P" + number, "Produto " + number, "61091000", "6101", treatment, treatment,
                d("1000"), v, d(min), d(max), true, List.of(), List.of("Partida: produto 1.000,00", "Resultado: R$ " + value),
                null, Map.of(), null, null, null, null, false);
    }

    static FronteiraRuleDTOs.NoteCalc note(FronteiraRuleDTOs.ItemCalc... items) {
        BigDecimal value = BigDecimal.ZERO;
        BigDecimal min = BigDecimal.ZERO;
        BigDecimal max = BigDecimal.ZERO;
        boolean withoutRule = false;
        for (FronteiraRuleDTOs.ItemCalc item : items) {
            if ("SEM_REGRA".equals(item.tratamento())) {
                withoutRule = true;
                continue;
            }
            value = value.add(item.valor());
            min = min.add(item.minimo());
            max = max.add(item.maximo());
        }
        return new FronteiraRuleDTOs.NoteCalc(value, min, max, true, withoutRule, List.of(items));
    }

    /** N1: 550,00 (549,98 to 550,02). */
    static FronteiraRuleDTOs.NoteCalc n1() {
        return note(item(1, "550.00", "549.98", "550.02", "MERCADORIA"));
    }

    /** N2: item 1 200,00 (199,99 to 200,01) + item 2 100,00. */
    static FronteiraRuleDTOs.NoteCalc n2() {
        return note(item(1, "200.00", "199.99", "200.01", "MERCADORIA"), item(2, "100.00", "100.00", "100.00", "MERCADORIA"));
    }

    /** N3: 100,00. */
    static FronteiraRuleDTOs.NoteCalc n3() {
        return note(item(1, "100.00", "100.00", "100.00", "MERCADORIA"));
    }

    static FronteiraAdjustment adjustment(UUID document, int itemNumber, FronteiraAdjustmentMode mode, String value, String calculated,
                                          String reason) {
        FronteiraAdjustment adjustment = new FronteiraAdjustment();
        adjustment.setPeriod("2026-12");
        adjustment.setDocumentId(document);
        adjustment.setItemNumber(itemNumber);
        adjustment.setMode(mode);
        adjustment.setAdjustedValue(d(value));
        adjustment.setCalculatedValue(calculated == null ? null : d(calculated));
        adjustment.setReason(reason);
        adjustment.setCreatedByName("Fiscal Um");
        adjustment.setModifiedByName("Fiscal Um");
        return adjustment;
    }

    static FronteiraAdjustment zeroOfNote(UUID document, String calculated) {
        return adjustment(document, FronteiraAdjustment.NOTE_LEVEL, FronteiraAdjustmentMode.ZERAR, "0.00", calculated, REASON);
    }

    static FronteiraAdjustment itemValue(UUID document, int item, String value, String calculated, String reason) {
        return adjustment(document, item, FronteiraAdjustmentMode.VALOR, value, calculated, reason);
    }

    static FronteiraDTOs.Line line(int index, String registro, String numero, String charged, FronteiraRuleDTOs.NoteCalc calc) {
        BigDecimal due = d(charged);
        FronteiraDTOs.NoteRef nota = new FronteiraDTOs.NoteRef(UUID.randomUUID(), "FORNECEDOR EXEMPLO LTDA", "MG",
                LocalDateTime.of(2026, 12, 1, 10, 0), d("15000"), "VENDA", List.of("6102"), false, List.of(), false, null,
                "26261211222333000181550010000000011000000010");
        Result result = FronteiraService.resultado(due, liveNote(), calc);
        BigDecimal difference = result == Result.SEM_REGRA || result == Result.PENDENTE ? null : due.subtract(calc.valor());
        return new FronteiraDTOs.Line(index, registro, "01/12/2026", numero, "MG", "11222333000181", d("15000"), due, null, null,
                List.of(), nota, result, calc.conferido(), difference, calc);
    }

    static FronteiraDTOs.Report report(List<FronteiraDTOs.Line> lines, FronteiraAdjustmentSummaryHolder adjustments) {
        FronteiraDTOs.Extract extract = new FronteiraDTOs.Extract("2026-12", "0001", "1234567-89", "EMPRESA EXEMPLO", null, "058-2", null,
                null, LocalDate.of(2027, 1, 10), null, d("970.00"), BigDecimal.ZERO, null, null, null, null, null, "extrato.pdf", null,
                "qa", false);
        BigDecimal due = lines.stream().map(FronteiraDTOs.Line::icmsDevido).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal above = lines.stream().filter(line -> line.resultado() == Result.COBROU_A_MAIS).map(FronteiraDTOs.Line::diferenca)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal calculated = lines.stream().map(line -> line.calculo().valor()).reduce(BigDecimal.ZERO, BigDecimal::add);
        FronteiraDTOs.Summary summary = new FronteiraDTOs.Summary(lines.size(), d("45000"), due, null, 0, BigDecimal.ZERO,
                BigDecimal.ZERO, 0, 0, 0, 0, 0, calculated, above, BigDecimal.ZERO, 0, 0, 0, 0, 0, 0, 0, due.subtract(above));
        return new FronteiraDTOs.Report(UUID.randomUUID(), "EMPRESA EXEMPLO LTDA", "2026-12", extract, summary, lines, List.of(),
                BigDecimal.ZERO, List.of()).withAdjustments(adjustments.summary());
    }

    /** Totals of the lines' adjustments, the way the service sums them. */
    record FronteiraAdjustmentSummaryHolder(br.com.cshub.taxify.dto.fronteira.FronteiraAdjustmentDTOs.AdjustmentSummary summary) {
    }
}
