package br.com.cshub.taxify.dto.obligation;

import br.com.cshub.taxify.enumerated.ObligationKind;
import br.com.cshub.taxify.enumerated.ObligationStatus;
import br.com.cshub.taxify.enumerated.TaxRegime;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * The month closing board and sheet (spec 2026-11-30-fechamento-mes-etapas-4-a-6, section 4.4). Competence as
 * {@code AAAA-MM}, dates as {@code AAAA-MM-DD}, money and percentages as decimal strings (money with 2 places).
 */
public final class MonthClosingDTOs {

    private MonthClosingDTOs() {
    }

    /** Companies counted once per situation of their obligations: the sum of the situations is the obligations, not the companies. */
    public record Summary(int companies, int overdue, int dueSoon, int pending, int done, int notApplicable, int noDeadline,
                          int paidAtSource) {
    }

    /**
     * One obligation of a company on the board. {@code version} is the marking's lock (null while nothing is marked).
     */
    public record ObligationLine(String code, String name, ObligationKind kind, LocalDate dueDate, ObligationStatus status,
                                 String amount, String markedBy, OffsetDateTime markedAt, Long version) {
    }

    public record BoardRow(UUID companyId, String name, String document, TaxRegime taxRegime, List<String> alerts,
                           String closingStatus, String estimatedTotalTaxes, List<ObligationLine> obligations) {
    }

    public record Board(String competence, boolean holidaysLoaded, Summary summary, int page, int size, long totalElements,
                        List<BoardRow> content) {
    }

    /** The sheet's obligation: the board's line plus its source, rule in words and the marking's details. */
    public record SheetObligation(String code, String name, ObligationKind kind, LocalDate dueDate, ObligationStatus status,
                                  String amount, String markedBy, OffsetDateTime markedAt, Long version, String sourceReference,
                                  String sourceUrl, String revenueCode, String dueRuleText, LocalDate doneAt, String notes) {
    }

    /**
     * One line of a block of values to type in the official portal; {@code memo} is the calculation memory of the origin,
     * {@code dueDate} the deadline the origin gives (retentions, e-Fisco extract) or null.
     */
    public record BlockLine(String description, String base, String rate, String amount, String memo, LocalDate dueDate) {

        public BlockLine(String description, String base, String rate, String amount, String memo) {
            this(description, base, rate, amount, memo, null);
        }
    }

    /** {@code origin}: ASSESSMENT, RETENTIONS or EFISCO_EXTRACT (FM-RN-14). */
    public record Block(String origin, String label, List<BlockLine> lines, List<String> warnings) {
    }

    /** A block that does not apply to the company is {@code null}. */
    public record Blocks(Block simples, Block retentions, Block presumido, Block fronteira) {
    }

    public record Sheet(String competence, boolean holidaysLoaded, String holidaysWarning, UUID companyId, String name,
                        String document, TaxRegime taxRegime, List<String> alerts, String closingStatus,
                        String estimatedTotalTaxes, List<SheetObligation> obligations, Blocks blocks) {
    }

    /** The marking: {@code status} DONE, NOT_APPLICABLE or PENDING (removes the marking); {@code version} of the marking read. */
    public record MarkRequest(ObligationStatus status, String amount, LocalDate doneAt, String notes, Long version) {
    }

    /** Money as text with 2 places (HALF_UP); null stays null. */
    public static String money(BigDecimal value) {
        return value == null ? null : value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    /** A percentage as text with 4 places. */
    public static String percent(BigDecimal value) {
        return value == null ? null : value.setScale(4, RoundingMode.HALF_UP).toPlainString();
    }
}
