package br.com.cshub.taxify.service.report;

import br.com.cshub.taxify.domain.fiscaldocument.NfseTotals;
import br.com.cshub.taxify.enumerated.CompanyDocumentRole;
import br.com.cshub.taxify.enumerated.FiscalDocumentStatus;
import br.com.cshub.taxify.repository.NfseReportRow;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** CT-NR-01 to 04 with the numbers of the spec (NR-RN-03 to 11): the conta of December 2026, fictitious data. */
class NfseReportTest {

    private static final LocalDate FROM = LocalDate.of(2026, 12, 1);
    private static final LocalDate TO = LocalDate.of(2026, 12, 31);
    private static final String PJ = "11444777000161";
    private static final String PF = "11144477735";

    private static BigDecimal d(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    private static NfseReportRow row(String number, LocalDateTime issued, CompanyDocumentRole role, FiscalDocumentStatus status,
                                     String service, String iss, boolean issWithheld, String irrf, String pis, String cofins,
                                     boolean pisCofinsWithheld, String csll, String inss) {
        boolean taker = role == CompanyDocumentRole.TAKER;
        return new NfseReportRow(UUID.randomUUID(), number, issued, role, status,
                taker ? "Prestador Exemplo Ltda" : "Empresa Exemplo Servicos Ltda", taker ? PJ : "11222333000181",
                taker ? "Empresa Exemplo Servicos Ltda" : "Tomador Exemplo", taker ? "11222333000181" : (number.equals("102") ? PF : PJ),
                "2611606", d(service), d(iss), issWithheld, issWithheld ? d(iss) : null, d(irrf), d(pis), d(cofins),
                pisCofinsWithheld, d(csll), d(inss));
    }

    /** The table of CT-NR-01 (the note 9003 of 01/01/2027 is outside the period and not in the rows). */
    static List<NfseReportRow> december() {
        FiscalDocumentStatus ok = FiscalDocumentStatus.AUTHORIZED;
        return List.of(
                row("9002", LocalDateTime.of(2026, 12, 31, 23, 30), CompanyDocumentRole.TAKER, ok, "1000.00", "50.00", false, null, null, null, false, null, null),
                row("101", LocalDateTime.of(2026, 12, 5, 10, 0), CompanyDocumentRole.ISSUER, ok, "10000.00", "500.00", false, "150.00", "65.00", "300.00", true, "100.00", null),
                row("102", LocalDateTime.of(2026, 12, 10, 9, 0), CompanyDocumentRole.ISSUER, ok, "2000.00", "100.00", true, null, null, null, false, null, null),
                row("103", LocalDateTime.of(2026, 12, 15, 9, 0), CompanyDocumentRole.ISSUER, FiscalDocumentStatus.CANCELED, "5000.00", "250.00", false, null, null, null, false, null, null),
                row("9001", LocalDateTime.of(2026, 12, 20, 9, 0), CompanyDocumentRole.TAKER, ok, "3000.00", "90.00", true, null, "19.50", "90.00", false, null, "330.00"));
    }

    @Test
    void ctNr01TheTotalsOfPrestadasTomadasAndTheGeneralTotalAreThoseOfTheSpec() {
        NfseReport report = NfseReport.of(FROM, TO, december());

        NfseTotals issued = report.issued().totals();
        assertThat(issued.count()).isEqualTo(2);
        assertThat(issued.serviceAmount()).isEqualByComparingTo("12000.00");
        assertThat(issued.issAmount()).isEqualByComparingTo("600.00");
        assertThat(issued.issWithheld()).isEqualByComparingTo("100.00");
        assertThat(issued.irrf()).isEqualByComparingTo("150.00");
        assertThat(issued.pis()).isEqualByComparingTo("65.00");
        assertThat(issued.cofins()).isEqualByComparingTo("300.00");
        assertThat(issued.csll()).isEqualByComparingTo("100.00");
        assertThat(issued.inss()).isEqualByComparingTo("0");
        assertThat(issued.federalWithheld()).isEqualByComparingTo("615.00");
        assertThat(issued.totalWithheld()).isEqualByComparingTo("715.00");

        NfseTotals taken = report.taken().totals();
        assertThat(taken.count()).isEqualTo(2);
        assertThat(taken.serviceAmount()).isEqualByComparingTo("4000.00");
        assertThat(taken.issAmount()).isEqualByComparingTo("140.00");
        assertThat(taken.issWithheld()).isEqualByComparingTo("90.00");
        assertThat(taken.pis()).isEqualByComparingTo("0"); // 19.50 informed, but tpRetPisCofins = 2: not retained
        assertThat(taken.cofins()).isEqualByComparingTo("0");
        assertThat(taken.inss()).isEqualByComparingTo("330.00");
        assertThat(taken.federalWithheld()).isEqualByComparingTo("330.00");
        assertThat(taken.totalWithheld()).isEqualByComparingTo("420.00");

        NfseTotals total = report.total();
        assertThat(total.count()).isEqualTo(4);
        assertThat(total.serviceAmount()).isEqualByComparingTo("16000.00");
        assertThat(total.issAmount()).isEqualByComparingTo("740.00");
        assertThat(total.issWithheld()).isEqualByComparingTo("190.00");
        assertThat(total.irrf()).isEqualByComparingTo("150.00");
        assertThat(total.pis()).isEqualByComparingTo("65.00");
        assertThat(total.cofins()).isEqualByComparingTo("300.00");
        assertThat(total.csll()).isEqualByComparingTo("100.00");
        assertThat(total.inss()).isEqualByComparingTo("330.00");
        assertThat(total.totalWithheld()).isEqualByComparingTo("1135.00");
        assertThat(total.totalWithheld()).isEqualByComparingTo(issued.totalWithheld().add(taken.totalWithheld()));
    }

    @Test
    void theCanceledNoteIsListedApartAndChangesNoTotal() {
        NfseReport report = NfseReport.of(FROM, TO, december());

        assertThat(report.canceled()).extracting(NfseReportRow::number).containsExactly("103");
        assertThat(NfseReport.serviceSum(report.canceled())).isEqualByComparingTo("5000.00");
        assertThat(report.issued().rows()).extracting(NfseReportRow::number).containsExactly("101", "102");
        assertThat(report.taken().rows()).extracting(NfseReportRow::number).containsExactly("9001", "9002");
    }

    @Test
    void ctNr03TheIntermediaryIsListedAndNeverSummed() {
        List<NfseReportRow> rows = new java.util.ArrayList<>(december());
        rows.add(row("500", LocalDateTime.of(2026, 12, 12, 9, 0), CompanyDocumentRole.THIRD_PARTY, FiscalDocumentStatus.AUTHORIZED,
                "800.00", "40.00", false, null, null, null, false, null, null));

        NfseReport report = NfseReport.of(FROM, TO, rows);

        assertThat(report.others()).extracting(NfseReportRow::number).containsExactly("500");
        assertThat(NfseReport.serviceSum(report.others())).isEqualByComparingTo("800.00");
        assertThat(report.total().serviceAmount()).isEqualByComparingTo("16000.00");
    }

    @Test
    void ordersByIssueDateThenNumberAsNumberThenId() {
        LocalDateTime day = LocalDateTime.of(2026, 12, 5, 10, 0);
        FiscalDocumentStatus ok = FiscalDocumentStatus.AUTHORIZED;
        List<NfseReportRow> rows = List.of(
                row("10", day, CompanyDocumentRole.ISSUER, ok, "1.00", "0.05", false, null, null, null, false, null, null),
                row("9", day, CompanyDocumentRole.ISSUER, ok, "1.00", "0.05", false, null, null, null, false, null, null),
                row("0008", day, CompanyDocumentRole.ISSUER, ok, "1.00", "0.05", false, null, null, null, false, null, null),
                row("1", day.minusDays(1), CompanyDocumentRole.ISSUER, ok, "1.00", "0.05", false, null, null, null, false, null, null));

        assertThat(NfseReport.of(FROM, TO, rows).issued().rows()).extracting(NfseReportRow::number)
                .containsExactly("1", "0008", "9", "10");
    }

    @Test
    void titleAndFileNameFollowTheWholeMonthOrThePeriod() {
        NfseReport month = NfseReport.of(FROM, TO, List.of());
        assertThat(month.periodLabel()).isEqualTo("Dezembro/2026");
        assertThat(month.fileName()).isEqualTo("relatorio-nfse-2026-12.pdf");

        NfseReport half = NfseReport.of(FROM, LocalDate.of(2026, 12, 15), List.of());
        assertThat(half.periodLabel()).isEqualTo("01/12/2026 a 15/12/2026");
        assertThat(half.fileName()).isEqualTo("relatorio-nfse-2026-12-01_2026-12-15.pdf");
    }

    @Test
    void thePdfShowsTheSummaryTheDashOfPisCofinsNotRetainedAndTheMemory() throws IOException {
        NfseReport report = NfseReport.of(FROM, TO, december());

        byte[] pdf = NfseReportPdf.render(report, "Empresa Exemplo Servicos Ltda", "11222333000181", LocalDateTime.of(2026, 12, 30, 9, 5));

        PdfReader reader = new PdfReader(pdf);
        assertThat(reader.getPageSizeWithRotation(1).getWidth()).isGreaterThan(reader.getPageSizeWithRotation(1).getHeight()); // landscape
        StringBuilder all = new StringBuilder();
        for (int p = 1; p <= reader.getNumberOfPages(); p++) {
            all.append(new PdfTextExtractor(reader).getTextFromPage(p)).append('\n');
        }
        String text = all.toString();
        assertThat(text).contains("Relatório de NFS-e: Dezembro/2026", "Empresa Exemplo Servicos Ltda", "11.222.333/0001-81",
                "Gerado em 30/12/2026 09:05 (horário de Recife)", "Resumo", "Total geral", "16.000,00", "1.135,00", "740,00", "715,00",
                "420,00", "Canceladas (não somadas)", "***.444.777-**", "11.444.777/0001-61", "Como os totais foram calculados",
                "Os totais conferem com os cards da tela de NFS-e do mesmo período", "Página 1");
        assertThat(text).doesNotContain("19,50"); // PIS informed but not retained: never shown, never summed
    }

    @Test
    void anEmptyPeriodShowsTheEmptySectionsAndNoCanceledSection() throws IOException {
        byte[] pdf = NfseReportPdf.render(NfseReport.of(FROM, TO, List.of()), "Empresa Exemplo Servicos Ltda", null,
                LocalDateTime.of(2026, 12, 30, 9, 5));

        String text = new PdfTextExtractor(new PdfReader(pdf)).getTextFromPage(1);
        assertThat(text).contains("Nenhuma nota no período").doesNotContain("Canceladas (não somadas)").doesNotContain("Outras participações (não");
    }
}
