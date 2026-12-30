package br.com.cshub.taxify.service.report;

import br.com.cshub.taxify.common.time.DisplayTime;
import br.com.cshub.taxify.integration.nfse.NfsePdfView;
import com.lowagie.text.Chunk;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.ColumnText;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfGState;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfWriter;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Draws the PDF of one NFS-e from {@link NfsePdfView} (spec 2026-12-30): a plain reading copy, never presented as the
 * document itself - the notice is on top and at the foot of every page, and a canceled note carries the diagonal
 * "CANCELADA" mark on every page. Pure rendering, no I/O.
 */
public final class NfsePdfRenderer {

    private static final Color BRAND = new Color(32, 80, 162);
    private static final Color HEADER_BG = new Color(238, 241, 246);
    private static final Font TITLE = new Font(Font.HELVETICA, 13f, Font.BOLD, BRAND);
    private static final Font HEADING = new Font(Font.HELVETICA, 8.5f, Font.BOLD, BRAND);
    private static final Font LABEL = new Font(Font.HELVETICA, 6.5f, Font.NORMAL, Color.DARK_GRAY);
    private static final Font VALUE = new Font(Font.HELVETICA, 8f, Font.NORMAL);
    private static final Font NOTICE = new Font(Font.HELVETICA, 7.5f, Font.BOLD, Color.DARK_GRAY);
    private static final Font FOOT = new Font(Font.HELVETICA, 6.5f, Font.NORMAL, Color.GRAY);
    private static final DateTimeFormatter GENERATED = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private NfsePdfRenderer() {
    }

    /** @param generatedAt the "Gerado em" of the foot, in Recife time (the caller's clock) */
    public static byte[] render(NfsePdfView view, LocalDateTime generatedAt) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document document = new Document(PageSize.A4, 30, 30, 30, 48);
        PdfWriter writer = PdfWriter.getInstance(document, out);
        writer.setPageEvent(new PageDecoration(view, generatedAt));
        document.open();
        document.add(new Paragraph(PdfText.safe(view.title()), TITLE));
        document.add(notice(view.notice()));
        for (NfsePdfView.Block block : view.blocks()) {
            document.add(heading(block.title()));
            addFields(document, block.fields());
        }
        document.close();
        return out.toByteArray();
    }

    /** Pages of a rendered PDF (for the log). */
    public static int pageCount(byte[] pdf) {
        try {
            return new com.lowagie.text.pdf.PdfReader(pdf).getNumberOfPages();
        } catch (java.io.IOException e) {
            return 0;
        }
    }

    private static PdfPTable notice(String text) {
        PdfPTable table = new PdfPTable(1);
        table.setWidthPercentage(100);
        table.setSpacingBefore(6);
        PdfPCell cell = new PdfPCell(new Phrase(PdfText.safe(text), NOTICE));
        cell.setBackgroundColor(HEADER_BG);
        cell.setPadding(5);
        table.addCell(cell);
        return table;
    }

    private static Paragraph heading(String title) {
        Paragraph paragraph = new Paragraph(new Chunk(PdfText.safe(title), HEADING));
        paragraph.setSpacingBefore(10);
        paragraph.setSpacingAfter(3);
        paragraph.setKeepTogether(true);
        return paragraph;
    }

    /** Short fields in a label/value grid; a long text flows as paragraphs so it can run over several pages. */
    private static void addFields(Document document, List<NfsePdfView.Field> fields) {
        List<NfsePdfView.Field> pending = new ArrayList<>();
        for (NfsePdfView.Field field : fields) {
            if (field.longText()) {
                flush(document, pending);
                Paragraph label = new Paragraph(PdfText.safe(field.label()), LABEL);
                label.setKeepTogether(true);
                document.add(label);
                document.add(new Paragraph(PdfText.safe(field.value()), VALUE));
            } else {
                pending.add(field);
            }
        }
        flush(document, pending);
    }

    private static void flush(Document document, List<NfsePdfView.Field> pending) {
        if (pending.isEmpty()) {
            return;
        }
        PdfPTable table = new PdfPTable(new float[]{1.1f, 2.9f});
        table.setWidthPercentage(100);
        for (NfsePdfView.Field field : pending) {
            table.addCell(cell(field.label(), LABEL, HEADER_BG));
            table.addCell(cell(field.value(), VALUE, null));
        }
        document.add(table);
        pending.clear();
    }

    private static PdfPCell cell(String text, Font font, Color background) {
        PdfPCell cell = new PdfPCell(new Phrase(PdfText.safe(text), font));
        cell.setPadding(3);
        cell.setBorderColor(Color.LIGHT_GRAY);
        if (background != null) {
            cell.setBackgroundColor(background);
        }
        return cell;
    }

    /** The mark of a canceled note under the text and the notice + page number at the foot, on every page. */
    private static final class PageDecoration extends PdfPageEventHelper {
        private final NfsePdfView view;
        private final String generated;

        private PageDecoration(NfsePdfView view, LocalDateTime generatedAt) {
            this.view = view;
            this.generated = "Gerado em " + (generatedAt == null ? DisplayTime.nowRecife() : generatedAt).format(GENERATED)
                    + " (horário de Recife)";
        }

        @Override
        public void onEndPage(PdfWriter writer, Document document) {
            Rectangle page = document.getPageSize();
            if (view.canceled()) {
                PdfContentByte under = writer.getDirectContentUnder();
                PdfGState state = new PdfGState();
                state.setFillOpacity(0.18f);
                under.saveState();
                under.setGState(state);
                ColumnText.showTextAligned(under, Element.ALIGN_CENTER,
                        new Phrase(new Chunk("CANCELADA", new Font(Font.HELVETICA, 80, Font.BOLD, Color.RED))),
                        page.getWidth() / 2, page.getHeight() / 2, 45);
                under.restoreState();
            }
            PdfContentByte canvas = writer.getDirectContent();
            ColumnText.showTextAligned(canvas, Element.ALIGN_CENTER, new Phrase(PdfText.safe(view.notice()), FOOT),
                    page.getWidth() / 2, 26, 0);
            ColumnText.showTextAligned(canvas, Element.ALIGN_CENTER,
                    new Phrase(generated + " - Página " + writer.getPageNumber(), FOOT), page.getWidth() / 2, 16, 0);
        }
    }
}
