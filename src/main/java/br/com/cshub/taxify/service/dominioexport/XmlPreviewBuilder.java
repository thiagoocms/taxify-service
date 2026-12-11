package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.domain.dominioexport.ExclusionReason;
import br.com.cshub.taxify.domain.fiscalrule.ProductFiscalRule;
import br.com.cshub.taxify.domain.fiscalrule.ProductRules;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.ExcludedReason;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.MirrorItemLine;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.MirrorItemsPage;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.MirrorSummaryLine;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.XmlPreview;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.XmlWarning;
import br.com.cshub.taxify.service.dominioexport.XmlMirrorSelector.XmlSelection;
import br.com.cshub.taxify.service.dominioexport.XmlNoteEvaluator.MirrorItem;
import br.com.cshub.taxify.service.dominioexport.XmlNoteEvaluator.Version;
import br.com.cshub.taxify.service.dominioexport.XmlNoteEvaluator.XmlNote;
import br.com.cshub.taxify.service.fiscalcheck.OperationCfops;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/** The answer of {@code POST /xml/preview} from an {@link XmlSelection} (spec 2026-12-10, 6.2 and 4.3). Pure: counts only, no money. */
public final class XmlPreviewBuilder {

    static final String WARNING_STALE = "RETIFICACAO_ANTERIOR_A_REGRA";
    static final String WARNING_NOT_RECTIFIED = "NAO_RETIFICADA_COM_REGRA";
    static final String WARNING_DIFFERENT = "ESPELHO_DIFERENTE_DO_FORNECEDOR";

    /** The order of the reasons in the answer (XES-RN-05). */
    static final List<ExclusionReason> REASON_ORDER = List.of(ExclusionReason.CANCELADA, ExclusionReason.EMISSAO_PROPRIA,
            ExclusionReason.RESUMO_SEM_XML_COMPLETO, ExclusionReason.SEM_XML, ExclusionReason.DIVERGENTE,
            ExclusionReason.CFOP_RETIFICADO_SAIDA, ExclusionReason.CFOP_RETIFICADO_INVALIDO, ExclusionReason.XML_ILEGIVEL,
            ExclusionReason.RETIFICADA_INCONSISTENTE);

    private XmlPreviewBuilder() {
    }

    public static XmlPreview build(XmlSelection selection, int page, int size, int limit) {
        List<XmlNote> exportable = selection.notes().stream().filter(XmlNote::exportable).toList();
        Map<String, Long> byVersion = new LinkedHashMap<>();
        for (Version version : Version.values()) {
            byVersion.put(version.name(), exportable.stream().filter(note -> note.version() == version).count());
        }
        long mirrored = exportable.stream().mapToLong(note -> note.mirroredItems().size()).sum();
        return new XmlPreview(selection.company().getId().toString(), selection.periodStart(), selection.periodEnd(),
                selection.notes().size(), exportable.size(), byVersion, mirrored, excluded(selection.notes()),
                warnings(exportable, selection.rules()), summary(exportable), itemsPage(selection.notes(), page, size), limit);
    }

    /** Notes left out per reason, in the order of XES-RN-05 (only those that occur). */
    static List<ExcludedReason> excluded(List<XmlNote> notes) {
        return excludedOf(notes.stream().filter(note -> !note.exportable()).map(XmlNote::reason).toList());
    }

    static List<ExcludedReason> excludedOf(List<ExclusionReason> reasons) {
        Map<ExclusionReason, Long> counts = new EnumMap<>(ExclusionReason.class);
        reasons.forEach(reason -> counts.merge(reason, 1L, Long::sum));
        return REASON_ORDER.stream().filter(counts::containsKey).map(reason -> new ExcludedReason(reason.name(), counts.get(reason))).toList();
    }

    static List<XmlWarning> warnings(List<XmlNote> exportable, ProductRules rules) {
        long stale = 0;
        long notRectified = 0;
        Set<UUID> differentNotes = new HashSet<>();
        long differentItems = 0;
        for (XmlNote note : exportable) {
            if (note.note().isRectified() && staleUnderRules(note, rules)) {
                stale++;
            }
            if (!note.note().isRectified() && hasUnappliedRule(note, rules)) {
                notRectified++;
            }
            long different = note.mirroredItems().stream().filter(MirrorItem::operationChanged).count();
            if (different > 0) {
                differentNotes.add(note.note().id());
                differentItems += different;
            }
        }
        List<XmlWarning> warnings = new ArrayList<>();
        if (stale > 0) {
            warnings.add(new XmlWarning(WARNING_STALE, stale, 0));
        }
        if (notRectified > 0) {
            warnings.add(new XmlWarning(WARNING_NOT_RECTIFIED, notRectified, 0));
        }
        if (differentItems > 0) {
            warnings.add(new XmlWarning(WARNING_DIFFERENT, differentNotes.size(), differentItems));
        }
        return warnings;
    }

    /** ProductRuleCheck.rectifiedUnder, on the stored values: a rule changed after the last rectification check. */
    private static boolean staleUnderRules(XmlNote note, ProductRules rules) {
        LocalDateTime checkedAt = note.note().lastRectificationCheckedAt();
        return note.items().stream().map(item -> ruleOf(item, note, rules)).flatMap(Optional::stream).anyMatch(rule -> {
            LocalDateTime changedAt = rule.getLastModifiedDate() != null ? rule.getLastModifiedDate() : rule.getCreatedDate();
            return checkedAt == null || (changedAt != null && changedAt.isAfter(checkedAt));
        });
    }

    private static boolean hasUnappliedRule(XmlNote note, ProductRules rules) {
        return note.items().stream().anyMatch(item -> ruleOf(item, note, rules).map(rule -> {
            String expected = OperationCfops.forOperation(rule.getCorrectCfop(), note.note().idDest());
            return !XmlNoteEvaluator.strip(expected).equals(asEntry(XmlNoteEvaluator.strip(item.supplierCfop())));
        }).orElse(false));
    }

    /** The supplier's exit CFOP as the entry one the Domínio would post (5 to 1, 6 to 2, 7 to 3), to compare with the rule's. */
    private static String asEntry(String cfop) {
        return cfop.length() == 4 && cfop.charAt(0) >= '5' && cfop.charAt(0) <= '7' ? (char) (cfop.charAt(0) - 4) + cfop.substring(1) : cfop;
    }

    private static Optional<ProductFiscalRule> ruleOf(ItemRow item, XmlNote note, ProductRules rules) {
        return rules.find(item.productCode(), note.note().supplierDocument()).filter(rule -> rule.getCorrectCfop() != null
                && !rule.getCorrectCfop().isBlank());
    }

    /** P-XES-02: the last three digits of the mirror differ from the supplier's CFOP. */
    private static boolean operationChanged(String supplier, String mirror) {
        return supplier.length() == 4 && !mirror.substring(1).equals(supplier.substring(1));
    }

    /** One line per (supplier CFOP, rectified CFOP, mirror) of the notes that go, by rectified then supplier CFOP. */
    static List<MirrorSummaryLine> summary(List<XmlNote> exportable) {
        record Key(String rectified, String supplier, String mirror) {
        }
        record Tally(Set<UUID> notes, long[] items) {
        }
        Map<Key, Tally> tallies = new TreeMap<>(Comparator.comparing(Key::rectified).thenComparing(Key::supplier).thenComparing(Key::mirror));
        for (XmlNote note : exportable) {
            for (MirrorItem item : note.mirroredItems()) {
                Tally tally = tallies.computeIfAbsent(new Key(item.rectifiedCfop(), item.supplierCfop(), item.result().mirror()),
                        key -> new Tally(new HashSet<>(), new long[1]));
                tally.notes().add(note.note().id());
                tally.items()[0]++;
            }
        }
        List<MirrorSummaryLine> lines = new ArrayList<>();
        tallies.forEach((key, tally) -> lines.add(new MirrorSummaryLine(key.supplier(), key.rectified(), key.mirror(),
                key.mirror().equals(key.supplier()), operationChanged(key.supplier(), key.mirror()), tally.notes().size(), tally.items()[0])));
        return lines;
    }

    /** The rectified items of the notes not left out before the CFOP (CANCELADA to DIVERGENTE), in the order of 6.2. */
    private static MirrorItemsPage itemsPage(List<XmlNote> notes, int page, int size) {
        List<MirrorItemLine> all = new ArrayList<>();
        notes.stream().filter(note -> note.exportable() || note.reason() == ExclusionReason.CFOP_RETIFICADO_SAIDA
                        || note.reason() == ExclusionReason.CFOP_RETIFICADO_INVALIDO)
                .sorted(Comparator.comparing((XmlNote note) -> note.note().issueDate())
                        .thenComparing(note -> nullToEmpty(note.note().number()))
                        .thenComparing(note -> nullToEmpty(note.note().series())))
                .forEach(note -> note.mirrorItems().stream()
                        .sorted(Comparator.comparing(item -> item.item().itemNumber() == null ? 0 : item.item().itemNumber()))
                        .forEach(item -> all.add(line(note, item))));
        int from = (int) Math.min((long) page * size, all.size());
        List<MirrorItemLine> content = all.subList(from, Math.min(all.size(), from + size));
        return new MirrorItemsPage(content, page, size, all.size());
    }

    private static MirrorItemLine line(XmlNote note, MirrorItem item) {
        NoteRow row = note.note();
        return new MirrorItemLine(row.id().toString(), row.number(), row.series(), row.issueDate().toLocalDate(), row.accessKey(),
                row.supplierDocument(), row.supplierName(), item.item().itemNumber(), item.item().productCode(),
                item.item().description(), item.supplierCfop(), item.rectifiedCfop(), item.result().mirror(),
                item.sameAsSupplier(), item.operationChanged(), item.status());
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
