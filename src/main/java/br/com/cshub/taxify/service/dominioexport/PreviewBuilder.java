package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.domain.dominioexport.AccumulatorTable;
import br.com.cshub.taxify.domain.dominioexport.ExclusionReason;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.CfopLine;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.ExcludedReason;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.Preview;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.ProductWithInvalidRule;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.ProductWithoutRule;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.Warning;
import br.com.cshub.taxify.service.dominioexport.DominioExportSelector.Selection;
import br.com.cshub.taxify.service.dominioexport.NoteEvaluator.EvaluatedItem;
import br.com.cshub.taxify.service.dominioexport.NoteEvaluator.EvaluatedNote;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Objects;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/** The answer of the preview from a {@link Selection} (DOM-RN-19, section 6.2): counts, CFOPs, missing rules. Pure. */
public final class PreviewBuilder {

    static final int PRODUCT_LINES = 200;
    static final String SPLIT_WARNING = "NOTA_DIVIDIDA_EM_CFOPS";
    static final String SUM_WARNING = "SOMA_DIFERENTE_VNF";

    private PreviewBuilder() {
    }

    public static Preview build(Selection selection, int limit) {
        List<EvaluatedNote> exportable = selection.notes().stream().filter(EvaluatedNote::exportable).toList();
        long exportableItems = exportable.stream().mapToLong(note -> note.items().size()).sum();
        List<ProductWithoutRule> withoutRule = withoutRule(selection.notes());
        return new Preview(selection.company().getId().toString(), selection.periodStart(), selection.periodEnd(),
                selection.notesInFilter(), exportable.size(), exportableItems, excluded(selection.notes()),
                cfops(selection.notes(), selection.accumulators()),
                withoutRule.stream().limit(PRODUCT_LINES).toList(), withoutRule.size(), invalidRules(selection.notes()),
                warnings(exportable), limit);
    }

    /** Split notes (more than one CFOP) and, among them, those whose stored item values do not add up to the vNF. */
    static List<Warning> warnings(List<EvaluatedNote> exportable) {
        List<Warning> warnings = new ArrayList<>();
        long split = exportable.stream().filter(note -> note.cfops().size() > 1).count();
        if (split > 0) {
            warnings.add(new Warning(SPLIT_WARNING, split));
        }
        long sumDiffers = exportable.stream().filter(note -> note.cfops().size() > 1 && sumDiffersFromTotal(note)).count();
        if (sumDiffers > 0) {
            warnings.add(new Warning(SUM_WARNING, sumDiffers));
        }
        return warnings;
    }

    private static boolean sumDiffersFromTotal(EvaluatedNote note) {
        if (note.note().totalAmount() == null) {
            return false;
        }
        BigDecimal sum = note.items().stream().map(entry -> entry.item().totalAmount())
                .filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
        return sum.compareTo(note.note().totalAmount()) != 0;
    }

    /** Notes left out, per reason, in the order of DOM-RN-04 (only the reasons that occur). */
    static List<ExcludedReason> excluded(List<EvaluatedNote> notes) {
        Map<ExclusionReason, Long> counts = new EnumMap<>(ExclusionReason.class);
        notes.stream().filter(note -> !note.exportable()).forEach(note -> counts.merge(note.reason(), 1L, Long::sum));
        return counts.entrySet().stream().map(entry -> new ExcludedReason(entry.getKey().name(), entry.getValue())).toList();
    }

    /** Counts of every reason as a name → notes map, in order (the 422 body and the history). */
    public static Map<String, Long> excludedCounts(List<EvaluatedNote> notes) {
        Map<String, Long> counts = new LinkedHashMap<>();
        excluded(notes).forEach(line -> counts.put(line.reason(), line.notes()));
        return counts;
    }

    /**
     * The CFOPs that go or would go: notes that are exportable or only miss the accumulator (so the screen can show the
     * CFOP in red), by CFOP ascending, with the accumulator that applies.
     */
    private static List<CfopLine> cfops(List<EvaluatedNote> notes, AccumulatorTable accumulators) {
        record Tally(Set<UUID> notes, long[] items, BigDecimal[] amount) {
        }
        Map<String, Tally> byCfop = new TreeMap<>();
        for (EvaluatedNote note : notes) {
            if (!note.exportable() && note.reason() != ExclusionReason.SEM_ACUMULADOR) {
                continue;
            }
            for (EvaluatedItem entry : note.items()) {
                Tally tally = byCfop.computeIfAbsent(entry.resolution().entryCfop(),
                        key -> new Tally(new HashSet<>(), new long[1], new BigDecimal[]{BigDecimal.ZERO}));
                tally.notes().add(note.note().id());
                tally.items()[0]++;
                tally.amount()[0] = tally.amount()[0].add(entry.item().totalAmount() == null ? BigDecimal.ZERO : entry.item().totalAmount());
            }
        }
        List<CfopLine> lines = new ArrayList<>();
        byCfop.forEach((cfop, tally) -> {
            var accumulator = accumulators.find(cfop);
            lines.add(new CfopLine(cfop, tally.notes().size(), tally.items()[0], tally.amount()[0].setScale(2, RoundingMode.HALF_UP).toPlainString(),
                    accumulator.map(AccumulatorTable.Accumulator::code).orElse(null),
                    accumulator.map(AccumulatorTable.Accumulator::scope).orElse(null)));
        });
        return lines;
    }

    private static List<ProductWithoutRule> withoutRule(List<EvaluatedNote> notes) {
        record Key(String code, String supplier) {
        }
        Map<Key, ProductWithoutRule> found = new LinkedHashMap<>();
        for (EvaluatedNote note : notes) {
            for (EvaluatedItem entry : note.items()) {
                if (entry.resolution().failure() != ExclusionReason.SEM_REGRA || !listsProducts(note)) {
                    continue;
                }
                Key key = new Key(entry.item().productCode(), note.note().supplierDocument());
                found.merge(key, new ProductWithoutRule(entry.item().productCode(), entry.item().description(),
                        note.note().supplierDocument(), entry.item().supplierCfop(), 1),
                        (old, added) -> new ProductWithoutRule(old.productCode(), old.description(), old.supplierDocument(),
                                old.supplierCfop(), old.occurrences() + 1));
            }
        }
        return found.values().stream().sorted(Comparator.comparingLong(ProductWithoutRule::occurrences).reversed()
                .thenComparing(line -> line.productCode() == null ? "" : line.productCode())).toList();
    }

    private static List<ProductWithInvalidRule> invalidRules(List<EvaluatedNote> notes) {
        record Key(String code, String ruleId) {
        }
        Map<Key, ProductWithInvalidRule> found = new LinkedHashMap<>();
        for (EvaluatedNote note : notes) {
            for (EvaluatedItem entry : note.items()) {
                if (entry.resolution().failure() != ExclusionReason.REGRA_INVALIDA || !listsProducts(note)) {
                    continue;
                }
                Key key = new Key(entry.item().productCode(), entry.resolution().ruleId());
                found.merge(key, new ProductWithInvalidRule(entry.item().productCode(), entry.resolution().ruleId(),
                        entry.resolution().ruleCfop(), 1),
                        (old, added) -> new ProductWithInvalidRule(old.productCode(), old.ruleId(), old.ruleCfop(), old.occurrences() + 1));
            }
        }
        return found.values().stream().sorted(Comparator.comparingLong(ProductWithInvalidRule::occurrences).reversed()
                .thenComparing(line -> line.productCode() == null ? "" : line.productCode())).toList();
    }

    /** Only notes left out for the rules list their products (a note out for another reason is not "waiting for a rule"). */
    private static boolean listsProducts(EvaluatedNote note) {
        return note.reason() == ExclusionReason.SEM_REGRA || note.reason() == ExclusionReason.REGRA_INVALIDA
                || note.reason() == ExclusionReason.SEM_IDDEST;
    }
}
