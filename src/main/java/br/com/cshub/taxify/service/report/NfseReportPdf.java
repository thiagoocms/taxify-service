package br.com.cshub.taxify.service.report;

import br.com.cshub.taxify.common.DocumentMask;
import br.com.cshub.taxify.domain.fiscaldocument.NfseTotals;
import br.com.cshub.taxify.enumerated.CompanyDocumentRole;
import br.com.cshub.taxify.repository.NfseReportRow;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.ColumnText;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfWriter;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * The NFS-e report as an A4 landscape PDF (spec 2026-12-30, NR-RN-12), in the look of {@link ReportPdf}: title and company,
 * the Resumo, the sections and the text of how the totals were calculated. Pure rendering of an {@link NfseReport}.
 */
public final class NfseReportPdf {

    private static final Color BRAND = new Color(32, 80, 162);
    private static final Color HEADER_BG = new Color(238, 241, 246);
    private static final Color TOTAL_BG = new Color(248, 249, 251);
    private static final Font TITLE = new Font(Font.HELVETICA, 15, Font.BOLD, BRAND);
    private static final Font HEADING = new Font(Font.HELVETICA, 10.5f, Font.BOLD, BRAND);
    private static final Font TEXT = new Font(Font.HELVETICA, 8.5f, Font.NORMAL);
    private static final Font SMALL = new Font(Font.HELVETICA, 7.5f, Font.NORMAL, Color.DARK_GRAY);
    private static final Font CELL = new Font(Font.HELVETICA, 6.5f, Font.NORMAL);
    private static final Font CELL_BOLD = new Font(Font.HELVETICA, 6.5f, Font.BOLD);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter GENERATED = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final int PARTY_NAME_MAX = 60;
    private static final String NONE = "Nenhuma nota no período";
    private static final String[] MONEY_HEADERS = {"Valor do serviço", "ISS", "ISS retido", "IRRF", "PIS", "COFINS", "CSLL", "INSS",
            "Total retido"};

    private NfseReportPdf() {
    }

    public static byte[] render(NfseReport report, String companyName, String companyDocument, LocalDateTime generatedAt) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document document = new Document(PageSize.A4.rotate(), 28, 28, 28, 36);
        PdfWriter writer = PdfWriter.getInstance(document, out);
        writer.setPageEvent(new PageNumber());
        document.open();
        document.add(new Paragraph(PdfText.safe("Relatório de NFS-e: " + report.periodLabel()), TITLE));
        document.add(new Paragraph(PdfText.safe(companyName + (companyDocument == null ? "" : " - " + DocumentMask.forPrint(companyDocument))), TEXT));
        document.add(new Paragraph("Gerado em " + generatedAt.format(GENERATED) + " (horário de Recife) pelo Taxify a partir das NFS-e importadas.", SMALL));

        section(document, "Resumo");
        summary(document, report);
        noteSection(document, "Prestadas", report.issued().rows(), report.issued().totals(), Counterpart.RECIPIENT);
        noteSection(document, "Tomadas", report.taken().rows(), report.taken().totals(), Counterpart.ISSUER);
        if (!report.canceled().isEmpty()) {
            noteSection(document, "Canceladas (não somadas)", report.canceled(), null, Counterpart.BOTH);
        }
        if (!report.others().isEmpty()) {
            noteSection(document, "Outras participações (não somadas)", report.others(), null, Counterpart.BOTH);
        }
        calculationMemory(document);
        document.close();
        return out.toByteArray();
    }

    // ---------------------------------------------------------------- summary

    private static void summary(Document document, NfseReport report) {
        PdfPTable table = new PdfPTable(new float[]{2.4f, 0.8f, 1.5f, 1.2f, 1.2f, 1.1f, 1.1f, 1.1f, 1.1f, 1.1f, 1.3f});
        table.setWidthPercentage(100);
        header(table, "Seção", "Notas", MONEY_HEADERS);
        totalsRow(table, "Prestadas", report.issued().totals(), false);
        totalsRow(table, "Tomadas", report.taken().totals(), false);
        totalsRow(table, "Total geral", report.total(), true);
        document.add(table);
        document.add(informative("Canceladas", report.canceled()));
        document.add(informative("Outras participações", report.others()));
    }

    private static Paragraph informative(String label, List<NfseReportRow> rows) {
        Paragraph paragraph = new Paragraph(label + " (informativo, não somadas): " + rows.size() + " nota(s) · valor do serviço "
                + PdfText.money(NfseReport.serviceSum(rows)), SMALL);
        paragraph.setSpacingBefore(3);
        return paragraph;
    }

    private static void totalsRow(PdfPTable table, String label, NfseTotals totals, boolean bold) {
        Font font = bold ? CELL_BOLD : CELL;
        table.addCell(cell(label, font, Element.ALIGN_LEFT, bold ? HEADER_BG : null));
        table.addCell(cell(String.valueOf(totals.count()), font, Element.ALIGN_RIGHT, bold ? HEADER_BG : null));
        for (BigDecimal value : moneyColumns(totals)) {
            table.addCell(cell(PdfText.money(value), font, Element.ALIGN_RIGHT, bold ? HEADER_BG : null));
        }
    }

    private static BigDecimal[] moneyColumns(NfseTotals t) {
        return new BigDecimal[]{t.serviceAmount(), t.issAmount(), t.issWithheld(), t.irrf(), t.pis(), t.cofins(), t.csll(), t.inss(),
                t.totalWithheld()};
    }

    // ---------------------------------------------------------------- one section

    private enum Counterpart { RECIPIENT, ISSUER, BOTH }

    private static void noteSection(Document document, String title, List<NfseReportRow> rows, NfseTotals totals, Counterpart counterpart) {
        section(document, title);
        if (rows.isEmpty()) {
            document.add(new Paragraph(NONE, TEXT));
            return;
        }
        boolean typed = totals == null;
        PdfPTable table = new PdfPTable(columnWidths(typed));
        table.setWidthPercentage(100);
        table.setHeaderRows(1);
        headerOfNotes(table, counterpart, typed);
        for (NfseReportRow row : rows) {
            noteRow(table, row, counterpart, typed);
        }
        if (totals != null) {
            table.addCell(cell("Total (" + totals.count() + " nota(s))", CELL_BOLD, Element.ALIGN_LEFT, TOTAL_BG, 4));
            for (BigDecimal value : moneyColumns(totals)) {
                table.addCell(cell(PdfText.money(value), CELL_BOLD, Element.ALIGN_RIGHT, TOTAL_BG));
            }
        }
        document.add(table);
    }

    private static float[] columnWidths(boolean typed) {
        return typed ? new float[]{0.8f, 0.8f, 0.8f, 3.4f, 0.9f, 1.3f, 1.1f, 1.2f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.2f}
                : new float[]{0.8f, 0.8f, 3.6f, 0.9f, 1.3f, 1.1f, 1.2f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.2f};
    }

    private static void headerOfNotes(PdfPTable table, Counterpart counterpart, boolean typed) {
        String party = switch (counterpart) {
            case RECIPIENT -> "Tomador";
            case ISSUER -> "Prestador";
            case BOTH -> "Prestador / Tomador";
        };
        String[] lead = typed ? new String[]{"Número", "Emissão", "Tipo", party, "Município"}
                : new String[]{"Número", "Emissão", party, "Município"};
        String[] all = new String[lead.length + MONEY_HEADERS.length];
        System.arraycopy(lead, 0, all, 0, lead.length);
        System.arraycopy(MONEY_HEADERS, 0, all, lead.length, MONEY_HEADERS.length);
        for (String text : all) {
            table.addCell(cell(text, CELL_BOLD, Element.ALIGN_LEFT, HEADER_BG));
        }
    }

    private static void noteRow(PdfPTable table, NfseReportRow row, Counterpart counterpart, boolean typed) {
        var amounts = row.amounts();
        table.addCell(cell(orDash(row.number()), CELL, Element.ALIGN_LEFT, null));
        table.addCell(cell(row.issueDate().format(DAY), CELL, Element.ALIGN_LEFT, null));
        if (typed) {
            table.addCell(cell(typeOf(row.companyRole()), CELL, Element.ALIGN_LEFT, null));
        }
        table.addCell(cell(party(row, counterpart), CELL, Element.ALIGN_LEFT, null));
        table.addCell(cell(orDash(row.incidenceCityCode()), CELL, Element.ALIGN_LEFT, null));
        table.addCell(cell(PdfText.money(row.serviceAmount()), CELL, Element.ALIGN_RIGHT, null));
        table.addCell(cell(PdfText.money(row.issAmount()), CELL, Element.ALIGN_RIGHT, null));
        table.addCell(cell(issWithheld(row), CELL, Element.ALIGN_RIGHT, null));
        table.addCell(cell(PdfText.money(row.irrf()), CELL, Element.ALIGN_RIGHT, null));
        table.addCell(cell(withheldOnly(row, row.pisAmount()), CELL, Element.ALIGN_RIGHT, null));
        table.addCell(cell(withheldOnly(row, row.cofinsAmount()), CELL, Element.ALIGN_RIGHT, null));
        table.addCell(cell(PdfText.money(row.csll()), CELL, Element.ALIGN_RIGHT, null));
        table.addCell(cell(PdfText.money(row.inss()), CELL, Element.ALIGN_RIGHT, null));
        table.addCell(cell(PdfText.money(amounts.totalWithheld()), CELL, Element.ALIGN_RIGHT, null));
    }

    /** NR-RN-05: PIS and COFINS show only when the note flags them as withheld; otherwise the dash (and no sum). */
    private static String withheldOnly(NfseReportRow row, BigDecimal value) {
        return Boolean.TRUE.equals(row.pisCofinsWithheld()) ? PdfText.money(value) : PdfText.DASH;
    }

    private static String issWithheld(NfseReportRow row) {
        return Boolean.TRUE.equals(row.issWithheld()) ? "Sim " + PdfText.money(row.issWithheldAmount()) : "Não";
    }

    private static String typeOf(CompanyDocumentRole role) {
        return switch (role) {
            case ISSUER -> "Prestada";
            case TAKER -> "Tomada";
            default -> "Outra";
        };
    }

    private static String party(NfseReportRow row, Counterpart counterpart) {
        return switch (counterpart) {
            case RECIPIENT -> party(row.recipientName(), row.recipientDocument());
            case ISSUER -> party(row.issuerName(), row.issuerDocument());
            case BOTH -> "Prest.: " + party(row.issuerName(), row.issuerDocument()) + "\nTom.: "
                    + party(row.recipientName(), row.recipientDocument());
        };
    }

    private static String party(String name, String document) {
        String printed = DocumentMask.forPrint(document);
        String shownName = PdfText.limit(name == null || name.isBlank() ? null : name.strip(), PARTY_NAME_MAX);
        if (shownName == null) {
            return orDash(printed);
        }
        return printed == null ? shownName : shownName + " - " + printed;
    }

    private static String orDash(String text) {
        return text == null || text.isBlank() ? PdfText.DASH : text;
    }

    // ---------------------------------------------------------------- memory of the calculation

    private static void calculationMemory(Document document) {
        section(document, "Como os totais foram calculados");
        for (String line : List.of(
                "Prestadas: notas em que a empresa é a prestadora; Tomadas: notas em que é a tomadora. As canceladas ficam em seção própria e fora de qualquer total; "
                        + "outras participações (intermediário) são listadas e também não somam.",
                "O ISS retido conta só quando a nota marca retenção, com o valor retido. IRRF, CSLL e INSS entram pelo valor da nota. PIS e COFINS só entram quando a nota "
                        + "marca retenção de PIS/COFINS; sem retenção a célula mostra \"—\" e não soma. Total retido = ISS retido + IRRF + PIS + COFINS + CSLL + INSS.",
                "As somas são exatas, sem arredondamento entre as notas. O Total geral é a soma aritmética de Prestadas e Tomadas, coluna a coluna.",
                "Valores lidos do XML de cada NFS-e: padrão nacional (vServ, vISSQN, tpRetISSQN, vRetIRRF, vRetCSLL, vRetCP, tpRetPisCofins) ou ABRASF (ValorServicos, "
                        + "ValorIss, IssRetido, ValorIr, ValorPis, ValorCofins, ValorCsll, ValorInss).",
                "Os totais conferem com os cards da tela de NFS-e do mesmo período.")) {
            Paragraph paragraph = new Paragraph(PdfText.safe(line), SMALL);
            paragraph.setSpacingAfter(2);
            document.add(paragraph);
        }
    }

    // ---------------------------------------------------------------- pieces

    private static void section(Document document, String title) {
        Paragraph paragraph = new Paragraph(PdfText.safe(title), HEADING);
        paragraph.setSpacingBefore(12);
        paragraph.setSpacingAfter(4);
        paragraph.setKeepTogether(true);
        document.add(paragraph);
    }

    private static void header(PdfPTable table, String first, String second, String[] money) {
        table.addCell(cell(first, CELL_BOLD, Element.ALIGN_LEFT, HEADER_BG));
        table.addCell(cell(second, CELL_BOLD, Element.ALIGN_RIGHT, HEADER_BG));
        for (String text : money) {
            table.addCell(cell(text, CELL_BOLD, Element.ALIGN_RIGHT, HEADER_BG));
        }
    }

    private static PdfPCell cell(String text, Font font, int alignment, Color background) {
        return cell(text, font, alignment, background, 1);
    }

    private static PdfPCell cell(String text, Font font, int alignment, Color background, int colspan) {
        PdfPCell cell = new PdfPCell(new Phrase(PdfText.safe(text), font));
        cell.setPadding(2.5f);
        cell.setHorizontalAlignment(alignment);
        cell.setColspan(colspan);
        cell.setBorderColor(Color.LIGHT_GRAY);
        if (background != null) {
            cell.setBackgroundColor(background);
        }
        return cell;
    }

    /** "Página N" at the foot of every page (NR-RN-12). */
    private static final class PageNumber extends PdfPageEventHelper {
        @Override
        public void onEndPage(PdfWriter writer, Document document) {
            Rectangle page = document.getPageSize();
            ColumnText.showTextAligned(writer.getDirectContent(), Element.ALIGN_CENTER,
                    new Phrase("Página " + writer.getPageNumber(), SMALL), page.getWidth() / 2, 16, 0);
        }
    }
}
