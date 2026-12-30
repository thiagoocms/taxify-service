package br.com.cshub.taxify.service.report;

import br.com.cshub.taxify.domain.fiscaldocument.NfseTotals;
import br.com.cshub.taxify.enumerated.CompanyDocumentRole;
import br.com.cshub.taxify.repository.NfseReportRow;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The NFS-e report of a company and period, split in sections (NR-RN-03) with the totals of the two summable ones
 * (NR-RN-06/07). Pure: the rows come from the projection query; the withholding rule is {@code NfseAmounts}, the one of
 * the screen's cards, so the totals of Prestadas and Tomadas are the ones of {@code /notas-servico/totais}.
 *
 * @param issued   ISSUER, not canceled - summed
 * @param taken    TAKER, not canceled - summed
 * @param canceled any role, listed apart and never summed
 * @param others   any other role (the intermediary), not canceled - listed and never summed
 * @param total    Prestadas + Tomadas, column by column (NR-RN-07)
 */
public record NfseReport(LocalDate from, LocalDate to, Section issued, Section taken, List<NfseReportRow> canceled,
                         List<NfseReportRow> others, NfseTotals total) {

    private static final Locale PT_BR = Locale.of("pt", "BR");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final Comparator<NfseReportRow> ORDER = Comparator.comparing(NfseReportRow::issueDate)
            .thenComparing(NfseReport::compareNumbers).thenComparing(NfseReportRow::id);

    /** A summable section: its notes in order and their totals. */
    public record Section(List<NfseReportRow> rows, NfseTotals totals) {
    }

    public static NfseReport of(LocalDate from, LocalDate to, List<NfseReportRow> rows) {
        List<NfseReportRow> issued = pick(rows, CompanyDocumentRole.ISSUER);
        List<NfseReportRow> taken = pick(rows, CompanyDocumentRole.TAKER);
        Section issuedSection = new Section(issued, totalsOf(issued));
        Section takenSection = new Section(taken, totalsOf(taken));
        return new NfseReport(from, to, issuedSection, takenSection,
                rows.stream().filter(NfseReportRow::canceled).sorted(ORDER).toList(),
                rows.stream().filter(r -> !r.canceled() && r.companyRole() != CompanyDocumentRole.ISSUER
                        && r.companyRole() != CompanyDocumentRole.TAKER).sorted(ORDER).toList(),
                issuedSection.totals().plus(takenSection.totals()));
    }

    private static List<NfseReportRow> pick(List<NfseReportRow> rows, CompanyDocumentRole role) {
        return rows.stream().filter(r -> !r.canceled() && r.companyRole() == role).sorted(ORDER).toList();
    }

    private static NfseTotals totalsOf(List<NfseReportRow> rows) {
        NfseTotals totals = NfseTotals.EMPTY;
        for (NfseReportRow row : rows) {
            totals = totals.plus(row.amounts());
        }
        return totals;
    }

    /** NR-RN-10: the number as text, but two numeric ones compare as numbers (zeros to the left don't matter). */
    static int compareNumbers(NfseReportRow a, NfseReportRow b) {
        String x = a.number() == null ? "" : a.number().strip();
        String y = b.number() == null ? "" : b.number().strip();
        if (isNumeric(x) && isNumeric(y)) {
            int byValue = new java.math.BigInteger(x).compareTo(new java.math.BigInteger(y));
            return byValue != 0 ? byValue : x.compareTo(y);
        }
        return x.compareTo(y);
    }

    private static boolean isNumeric(String text) {
        return !text.isEmpty() && text.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    /** The sum of the service amounts of a list that is informative only (canceled, other participations). */
    public static BigDecimal serviceSum(List<NfseReportRow> rows) {
        return rows.stream().map(r -> r.serviceAmount() == null ? BigDecimal.ZERO : r.serviceAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** NR-RN-02: "Dezembro/2026" when the period is a whole month, otherwise "01/12/2026 a 15/12/2026". */
    public String periodLabel() {
        YearMonth month = YearMonth.from(from);
        if (wholeMonth()) {
            String name = month.getMonth().getDisplayName(TextStyle.FULL, PT_BR);
            return Character.toUpperCase(name.charAt(0)) + name.substring(1) + "/" + month.getYear();
        }
        return from.format(DAY) + " a " + to.format(DAY);
    }

    /** NR-RN-15: {@code relatorio-nfse-2026-12.pdf} or {@code relatorio-nfse-2026-12-01_2026-12-15.pdf}. */
    public String fileName() {
        return wholeMonth() ? "relatorio-nfse-" + YearMonth.from(from) + ".pdf" : "relatorio-nfse-" + from + "_" + to + ".pdf";
    }

    private boolean wholeMonth() {
        YearMonth month = YearMonth.from(from);
        return from.equals(month.atDay(1)) && to.equals(month.atEndOfMonth());
    }
}
