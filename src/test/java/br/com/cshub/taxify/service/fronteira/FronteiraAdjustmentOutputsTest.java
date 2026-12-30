package br.com.cshub.taxify.service.fronteira;

import br.com.cshub.taxify.domain.fronteira.FronteiraAdjustment;
import br.com.cshub.taxify.dto.fronteira.FronteiraAdjustmentDTOs.AdjustmentSummary;
import br.com.cshub.taxify.dto.fronteira.FronteiraDTOs;
import br.com.cshub.taxify.dto.fronteira.FronteiraRuleDTOs.NoteCalc;
import br.com.cshub.taxify.enumerated.FronteiraAdjustmentMode;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static br.com.cshub.taxify.service.fronteira.AdjustmentFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The PDF and the CSV of the report (CT-05, CT-06) and the draft of the revision request (CT-04) of the spec 2026-12-30 month:
 * N1 zeroed, N2 with item 2 at 40,00, N3 as calculated - charged 550,00, 300,00 and 120,00.
 */
class FronteiraAdjustmentOutputsTest {

    // 31/12/2026 02:30 UTC is 30/12/2026 23:30 in Recife (CT-18)
    private static final LocalDateTime SAVED_AT = LocalDateTime.of(2026, 12, 31, 2, 30);
    private static final String ITEM_REASON = "Regime especial do fornecedor (fictício)";

    private final UUID doc1 = UUID.randomUUID();
    private final UUID doc2 = UUID.randomUUID();

    @Test
    void ct05ThePdfShowsTheAdjustedValueTheReasonTheSummaryLineAndTheSection() throws IOException {
        String text = pdfText(FronteiraReportPdf.pdf(adjustedMonth(REASON), "11444777000161", Map.of()));
        String flat = text.replace('\u00a0', ' ').replaceAll("\\s+", " ");

        assertThat(flat).contains("Ajustes manuais: 2 nota(s), cálculo do Taxify R$ 850,00 -> ajustado R$ 240,00 (diferença -R$ 610,00).")
                .contains("R$ 0,00 (ajustado)")
                .contains("R$ 240,00 (ajustado)")
                .contains("Ajustado manualmente: " + REASON.substring(0, 20))
                .contains("Item 2 ajustado: " + ITEM_REASON.substring(0, 20))
                .contains("Ajustes manuais (2)")
                .contains("Fiscal Um")
                .contains("30/12/2026 23:30");
        assertThat(flat).doesNotContain("com cálculo alterado depois do ajuste");
    }

    @Test
    void thePdfWarnsWhenTheCalculationChangedAfterTheAdjustment() throws IOException {
        FronteiraAdjustment zeroed = zeroOfNote(doc1, "550.00");
        NoteCalc changed = FronteiraAdjustments.apply(note(item(1, "560.00", "559.98", "560.02", "MERCADORIA")), List.of(zeroed)).orElseThrow().calc();
        FronteiraAdjustments.Totals totals = new FronteiraAdjustments.Totals();
        totals.add(FronteiraAdjustments.apply(note(item(1, "560.00", "559.98", "560.02", "MERCADORIA")), List.of(zeroed)).orElseThrow());
        FronteiraDTOs.Report report = AdjustmentFixtures.report(List.of(line(1, "R1", "1", "550.00", changed)),
                new AdjustmentFixtures.FronteiraAdjustmentSummaryHolder(new AdjustmentSummary(totals.build(),
                        AdjustmentSummary.EMPTY.semCobranca())));

        String flat = pdfText(FronteiraReportPdf.pdf(report, null, Map.of())).replace('\u00a0', ' ').replaceAll("\\s+", " ");
        assertThat(flat).contains("1 ajuste(s) com cálculo alterado depois do ajuste - confira.")
                .contains("cálculo mudou: era R$ 550,00, agora R$ 560,00");
    }

    @Test
    void ct06TheCsvKeepsTheOldHeaderAndAddsTheSixColumnsAtTheEnd() {
        String csv = new String(FronteiraReportPdf.csv(adjustedMonth("=SOMA(A1) motivo"), "11444777000161", Map.of()), StandardCharsets.UTF_8);
        List<String> rows = csv.lines().toList();

        assertThat(rows.get(0)).isEqualTo("﻿Empresa;CNPJ;Período;Registro;NF;Data de passagem;UF;CNPJ do fornecedor;Fornecedor;"
                + "Valor da NF;Cobrado no e-Fisco;Cálculo do Taxify;Diferença;Resultado;Cálculo usado;Regras;Regra a conferir;"
                + "Cálculo original do Taxify;Ajuste manual;Motivo do ajuste;Ajustado por;Ajustado em;Cálculo mudou desde o ajuste");
        // N1: the value is the adjusted one, the original and the formula protection of the reason
        assertThat(rows.get(1)).contains(";550,00;0,00;550,00;Cobrou a mais;")
                .endsWith(";550,00;nota;'=SOMA(A1) motivo;Fiscal Um;30/12/2026 23:30;não");
        // N2: item level
        assertThat(rows.get(2)).contains(";300,00;240,00;60,00;Cobrou a mais;")
                .endsWith(";300,00;itens 2;Item 2: " + ITEM_REASON + ";Fiscal Um;30/12/2026 23:30;não");
        // N3: not adjusted - the new columns are empty
        assertThat(rows.get(3)).contains(";120,00;100,00;20,00;Cobrou a mais;").endsWith(";;;;;;");
        assertThat(rows.get(3).split(";", -1)).hasSameSizeAs(rows.get(0).split(";", -1));
    }

    @Test
    void ct21AMonthWithoutAdjustmentsHasNoMentionOfThemInThePdfAndTheCsv() throws IOException {
        FronteiraDTOs.Report plain = AdjustmentFixtures.report(List.of(line(1, "R1", "1", "550.00", n1()), line(2, "R2", "2", "300.00", n2())),
                new AdjustmentFixtures.FronteiraAdjustmentSummaryHolder(AdjustmentSummary.EMPTY));

        String pdf = pdfText(FronteiraReportPdf.pdf(plain, null, Map.of()));
        assertThat(pdf).doesNotContainIgnoringCase("ajustado manualmente").doesNotContain("(ajustado)").doesNotContain("Ajustes manuais")
                .doesNotContain("ajuste(s)");
        List<String> rows = new String(FronteiraReportPdf.csv(plain, null, Map.of()), StandardCharsets.UTF_8).lines().toList();
        assertThat(rows.get(1)).endsWith(";;;;;;");
        assertThat(rows.get(2)).endsWith(";;;;;;");
    }

    @Test
    void ct04TheRevisionRequestListsTheAdjustedNotesWithTheReasonAndNoUser() throws IOException {
        FronteiraRevisionRequestPdf.Draft draft = FronteiraRevisionRequestPdf.draft(adjustedMonth(REASON),
                new FronteiraRevisionRequestPdf.Taxpayer("EMPRESA EXEMPLO LTDA", "11444777000161", "1234567-89", "Caruaru"), Map.of(),
                LocalDate.of(2026, 12, 30));

        assertThat(draft.itens()).hasSize(3);
        assertThat(draft.chargedOnInvoices()).isEqualByComparingTo("970.00");
        assertThat(draft.dueOnInvoices()).isEqualByComparingTo("340.00");
        assertThat(draft.contestado()).isEqualByComparingTo("630.00");
        assertThat(draft.extractAfterRevision()).isEqualByComparingTo("340.00");
        assertThat(draft.adjusted()).isEqualTo(2);
        FronteiraRevisionRequestPdf.Item n1 = draft.itens().get(0);
        assertThat(n1.cenario()).isEqualTo("Ajuste manual do ICMS");
        assertThat(n1.legalBases()).containsExactly("Motivo do ajuste: " + REASON);
        assertThat(n1.memoria().get(n1.memoria().size() - 1).replace('\u00a0', ' ')).isEqualTo("Ajuste manual: cálculo R$ 550,00 → R$ 0,00. Motivo: " + REASON);
        FronteiraRevisionRequestPdf.Item n2 = draft.itens().get(1);
        assertThat(n2.cenario()).endsWith(" · item(ns) 2 com ajuste manual");
        assertThat(n2.legalBases()).containsExactly("Item 2 - motivo do ajuste: " + ITEM_REASON);
        assertThat(draft.itens().get(2).adjusted()).isFalse();

        String text = FronteiraRevisionRequestPdf.text(draft);
        assertThat(text).contains("ATENÇÃO: Há 2 nota(s) com ICMS ajustado manualmente (marcadas abaixo) - confira o motivo antes de protocolar.")
                .contains("[AJUSTE MANUAL]")
                .contains("Cenário/regra: Ajuste manual do ICMS")
                .contains("Fundamento: Motivo do ajuste: " + REASON)
                .doesNotContain(FronteiraRevisionRequestPdf.NO_BASIS.substring(0, 12) + "x")
                .doesNotContain("Fiscal Um").doesNotContain("30/12/2026 23:30");
        // N1 and N2 have a reason as basis; N3 has no rule here, so only it carries the "no basis" mark
        assertThat(text.split(java.util.regex.Pattern.quote(FronteiraRevisionRequestPdf.NO_BASIS), -1)).hasSize(2);

        String pdf = pdfText(FronteiraRevisionRequestPdf.pdf(draft)).replace('\u00a0', ' ').replaceAll("\\s+", " ");
        assertThat(pdf).contains("Há 2 nota(s) com ICMS ajustado manualmente").contains("AJUSTE MANUAL").doesNotContain("Fiscal Um");
    }

    @Test
    void aReasonWithAnArrowPrintsInThePdfsWithoutAQuestionMark() throws IOException {
        String reason = "Isento → crédito presumido conforme decreto fictício";
        FronteiraDTOs.Report report = adjustedMonth(reason);
        String flat = pdfText(FronteiraReportPdf.pdf(report, null, Map.of())).replace('\u00a0', ' ').replaceAll("\\s+", " ");
        assertThat(flat).contains("Isento -> crédito presumido").doesNotContain("?");
        FronteiraRevisionRequestPdf.Draft draft = FronteiraRevisionRequestPdf.draft(report,
                new FronteiraRevisionRequestPdf.Taxpayer("EMPRESA EXEMPLO LTDA", null, null, null), Map.of(), LocalDate.of(2026, 12, 30));
        String request = pdfText(FronteiraRevisionRequestPdf.pdf(draft)).replace('\u00a0', ' ').replaceAll("\\s+", " ");
        assertThat(request).contains("Motivo do ajuste: Isento -> crédito").contains("Isento -> crédito").doesNotContain("?");
        assertThat(FronteiraRevisionRequestPdf.text(draft)).contains("Isento → crédito");
    }

    @Test
    void aRevisionRequestWithoutAdjustmentsStaysAsItWas() {
        FronteiraDTOs.Report plain = AdjustmentFixtures.report(List.of(line(1, "R1", "3", "120.00", n3())),
                new AdjustmentFixtures.FronteiraAdjustmentSummaryHolder(AdjustmentSummary.EMPTY));
        String text = FronteiraRevisionRequestPdf.text(FronteiraRevisionRequestPdf.draft(plain,
                new FronteiraRevisionRequestPdf.Taxpayer("EMPRESA EXEMPLO LTDA", null, null, null), Map.of(), LocalDate.of(2026, 12, 30)));
        assertThat(text).doesNotContainIgnoringCase("ajust");
    }

    // ---------------------------------------------------------------- month of the spec

    private FronteiraDTOs.Report adjustedMonth(String reasonOfN1) {
        FronteiraAdjustment zero = zeroOfNote(doc1, "550.00");
        zero.setReason(reasonOfN1);
        FronteiraAdjustment item = itemValue(doc2, 2, "40.00", "100.00", ITEM_REASON);
        for (FronteiraAdjustment adjustment : List.of(zero, item)) {
            ReflectionTestUtils.setField(adjustment, "createdDate", SAVED_AT);
        }
        FronteiraAdjustments.Applied a1 = FronteiraAdjustments.apply(n1(), List.of(zero)).orElseThrow();
        FronteiraAdjustments.Applied a2 = FronteiraAdjustments.apply(n2(), List.of(item)).orElseThrow();
        FronteiraAdjustments.Totals totals = new FronteiraAdjustments.Totals();
        totals.add(a1);
        totals.add(a2);
        return AdjustmentFixtures.report(List.of(line(1, "R1", "1", "550.00", a1.calc()), line(2, "R2", "2", "300.00", a2.calc()),
                        line(3, "R3", "3", "120.00", n3())),
                new AdjustmentFixtures.FronteiraAdjustmentSummaryHolder(new AdjustmentSummary(totals.build(),
                        AdjustmentSummary.EMPTY.semCobranca())));
    }

    private static String pdfText(byte[] pdf) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdf)) {
            return new PDFTextStripper().getText(document);
        }
    }
}
