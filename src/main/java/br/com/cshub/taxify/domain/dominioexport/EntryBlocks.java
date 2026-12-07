package br.com.cshub.taxify.domain.dominioexport;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Splits a received note into the blocks that become one {@code 1000} record each: one per entry CFOP (P-DOM-03,
 * decided 07/12/2026). Pure, with the calculation memory of the accounting value (P-DOM-04).
 *
 * <ul>
 *   <li>A note with <b>one</b> CFOP is one block with the document's own totals ({@code ICMSTot}) and the accounting
 *       value {@code vNF} (DOM-RN-14).</li>
 *   <li>A note with <b>several</b> CFOPs: each block sums its items, and its accounting value is
 *       {@code vProd - vDesc + vFrete + vSeg + vOutro + vIPI + vST + vFCPST} over them. The sum of the blocks is
 *       compared with {@code vNF}; a difference is kept in the memory (DIFERENCA_VALOR_CONTABIL), never "fixed".</li>
 * </ul>
 */
public final class EntryBlocks {

    public static final String METHOD_NOTE_TOTAL = "VNF";
    public static final String METHOD_FORMULA = "FORMULA";
    public static final String DIFFERENCE_WARNING = "DIFERENCA_VALOR_CONTABIL";

    /** An item of the note: what the rules decided and what its original XML says. */
    public record ResolvedItem(int itemNumber, CfopResolution resolution, XmlItem xml) {
    }

    /** One item of the original XML: its amounts and the ICMS of its group. */
    public record XmlItem(int number, String cfop, ItemAmounts amounts, BigDecimal icmsBase, BigDecimal icmsRate,
                          BigDecimal icmsAmount, BigDecimal icmsStBase) {
    }

    /** The totals of the original XML ({@code total/ICMSTot}) and {@code vNF}. */
    public record NoteTotals(BigDecimal noteTotal, ItemAmounts amounts) {
    }

    /** One ICMS line of a block ({@code 1020}): the items of one rate. */
    public record IcmsLine(BigDecimal base, BigDecimal rate, BigDecimal amount) {
    }

    /** One {@code 1000} record: the CFOP, its accumulator and its values. */
    public record Block(String cfop, String accumulatorCode, String supplierCfop, BigDecimal accountingValue,
                        ItemAmounts amounts, BigDecimal icmsStBase, List<IcmsLine> icms, List<ResolvedItem> items) {
    }

    /** How the accounting value of a block was reached (the {@code _memoria-valor-contabil.csv} line). */
    public record BlockMemory(String cfop, String method, int items, BigDecimal accountingValue, BigDecimal formulaValue,
                              BigDecimal noteTotal, BigDecimal difference, String warning) {
    }

    public record Grouping(List<Block> blocks, List<BlockMemory> memories) {
    }

    private EntryBlocks() {
    }

    /** @param accumulatorOf the accumulator code of an entry CFOP; null = none */
    public static Grouping group(List<ResolvedItem> items, NoteTotals totals, Function<String, String> accumulatorOf) {
        Map<String, List<ResolvedItem>> byCfop = new TreeMap<>();
        for (ResolvedItem item : items) {
            byCfop.computeIfAbsent(item.resolution().entryCfop(), key -> new ArrayList<>()).add(item);
        }
        boolean single = byCfop.size() == 1;
        List<Block> blocks = new ArrayList<>();
        List<BlockMemory> memories = new ArrayList<>();
        BigDecimal sum = BigDecimal.ZERO;
        for (Map.Entry<String, List<ResolvedItem>> entry : byCfop.entrySet()) {
            List<ResolvedItem> group = entry.getValue();
            ItemAmounts summed = group.stream().map(item -> item.xml().amounts()).reduce(ItemAmounts.ZERO, ItemAmounts::plus);
            ItemAmounts shown = single ? totals.amounts() : summed;
            BigDecimal formula = summed.accountingValue();
            BigDecimal accounting = single ? totals.noteTotal() : formula;
            sum = sum.add(accounting);
            blocks.add(new Block(entry.getKey(), accumulatorOf.apply(entry.getKey()), firstSupplierCfop(group), accounting, shown,
                    group.stream().map(item -> item.xml().icmsStBase()).filter(java.util.Objects::nonNull)
                            .reduce(BigDecimal.ZERO, BigDecimal::add),
                    icmsLines(group), List.copyOf(group)));
            memories.add(new BlockMemory(entry.getKey(), single ? METHOD_NOTE_TOTAL : METHOD_FORMULA, group.size(), accounting,
                    formula, totals.noteTotal(), null, null));
        }
        return new Grouping(blocks, single ? memories : withDifference(memories, sum, totals.noteTotal()));
    }

    private static List<BlockMemory> withDifference(List<BlockMemory> memories, BigDecimal sum, BigDecimal noteTotal) {
        BigDecimal difference = sum.subtract(noteTotal == null ? BigDecimal.ZERO : noteTotal);
        String warning = difference.signum() == 0 ? null : DIFFERENCE_WARNING;
        return memories.stream().map(memory -> new BlockMemory(memory.cfop(), memory.method(), memory.items(),
                memory.accountingValue(), memory.formulaValue(), memory.noteTotal(), difference, warning)).toList();
    }

    private static String firstSupplierCfop(List<ResolvedItem> group) {
        return group.stream().sorted(Comparator.comparingInt(ResolvedItem::itemNumber)).map(item -> item.resolution().supplierCfop())
                .filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    /** One ICMS line per rate (DOM-RN-16); a rate with no base and no amount has no line. */
    private static List<IcmsLine> icmsLines(List<ResolvedItem> group) {
        Map<BigDecimal, BigDecimal[]> byRate = new TreeMap<>();
        for (ResolvedItem item : group) {
            XmlItem xml = item.xml();
            BigDecimal rate = (xml.icmsRate() == null ? BigDecimal.ZERO : xml.icmsRate()).stripTrailingZeros();
            BigDecimal[] sums = byRate.computeIfAbsent(rate, key -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
            sums[0] = sums[0].add(xml.icmsBase() == null ? BigDecimal.ZERO : xml.icmsBase());
            sums[1] = sums[1].add(xml.icmsAmount() == null ? BigDecimal.ZERO : xml.icmsAmount());
        }
        List<IcmsLine> lines = new ArrayList<>();
        byRate.forEach((rate, sums) -> {
            if (sums[0].signum() != 0 || sums[1].signum() != 0) {
                lines.add(new IcmsLine(sums[0], rate, sums[1]));
            }
        });
        return lines;
    }
}
