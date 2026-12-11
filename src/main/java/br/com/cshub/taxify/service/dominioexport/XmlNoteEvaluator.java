package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.domain.dominioexport.CfopMirror;
import br.com.cshub.taxify.domain.dominioexport.ExclusionReason;

import java.util.ArrayList;
import java.util.List;

/**
 * Decides, for one NF-e of the filter, what goes to the XML for the Domínio (spec 2026-12-10, XES-RN-02 to 08): the version
 * of the file and, when the note is rectified, the items whose CFOP was rectified with their mirror. Pure: only what the
 * database says; no file is read. A note goes whole or not at all (XES-RN-06).
 */
public final class XmlNoteEvaluator {

    /** Which file the note takes (XES-RN-02/04). */
    public enum Version {
        ORIGINAL, RETIFICADA, RETIFICADA_COM_ESPELHO
    }

    /** An item whose CFOP was rectified: the supplier's, the rectified one and what the mirror made of it. */
    public record MirrorItem(ItemRow item, String supplierCfop, String rectifiedCfop, CfopMirror.Result result) {

        public boolean sameAsSupplier() {
            return result.mirrored() && result.mirror().equals(supplierCfop);
        }

        /** P-XES-02: the mirror is not the direct one of the supplier's CFOP when the last three digits change. */
        public boolean operationChanged() {
            return result.mirrored() && supplierCfop.length() == 4 && !result.mirror().substring(1).equals(supplierCfop.substring(1));
        }

        public String status() {
            return switch (result.status()) {
                case MIRRORED -> "ESPELHO";
                case EXIT_CFOP -> ExclusionReason.CFOP_RETIFICADO_SAIDA.name();
                case INVALID -> ExclusionReason.CFOP_RETIFICADO_INVALIDO.name();
            };
        }
    }

    /** @param reason null = the note goes; @param mirrorItems the rectified items (empty unless the note is rectified) */
    public record XmlNote(NoteRow note, List<ItemRow> items, ExclusionReason reason, Version version, List<MirrorItem> mirrorItems) {

        public boolean exportable() {
            return reason == null;
        }

        public List<MirrorItem> mirroredItems() {
            return mirrorItems.stream().filter(item -> item.result().mirrored()).toList();
        }
    }

    private XmlNoteEvaluator() {
    }

    public static XmlNote evaluate(NoteRow note, List<ItemRow> items, boolean includeDivergent) {
        ExclusionReason early = NoteEvaluator.early(note, items, includeDivergent);
        List<MirrorItem> rectified = note.isRectified() && early == null ? rectifiedItems(items) : List.of();
        ExclusionReason reason = early != null ? early : cfopReason(rectified);
        Version version = !note.isRectified() ? Version.ORIGINAL
                : rectified.isEmpty() ? Version.RETIFICADA : Version.RETIFICADA_COM_ESPELHO;
        return new XmlNote(note, items, reason, version, rectified);
    }

    /** XES-RN-07: the CFOP in effect differs from the supplier's (blanks stripped); an equal one never changes. */
    private static List<MirrorItem> rectifiedItems(List<ItemRow> items) {
        List<MirrorItem> found = new ArrayList<>();
        for (ItemRow item : items) {
            String supplier = strip(item.supplierCfop());
            String effective = item.effectiveCfop() == null ? supplier : strip(item.effectiveCfop());
            if (!effective.equals(supplier)) {
                found.add(new MirrorItem(item, supplier, effective, CfopMirror.mirror(effective)));
            }
        }
        return found;
    }

    private static ExclusionReason cfopReason(List<MirrorItem> rectified) {
        if (rectified.stream().anyMatch(item -> item.result().status() == CfopMirror.Status.EXIT_CFOP)) {
            return ExclusionReason.CFOP_RETIFICADO_SAIDA;
        }
        if (rectified.stream().anyMatch(item -> item.result().status() == CfopMirror.Status.INVALID)) {
            return ExclusionReason.CFOP_RETIFICADO_INVALIDO;
        }
        return null;
    }

    static String strip(String cfop) {
        return cfop == null ? "" : cfop.replaceAll("\\s+", "");
    }
}
