package br.com.cshub.taxify.domain.manualrectification;

import br.com.cshub.taxify.domain.fiscaldocument.FiscalDocumentItem;

import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The active manual corrections of a set of notes, looked up by item - what the conference reads in one query (MR-RN-25).
 */
public final class ManualRectificationIndex {

    public static final ManualRectificationIndex EMPTY = new ManualRectificationIndex(Map.of());

    private final Map<UUID, Map<Integer, Map<RectifiableField, ManualFieldValue>>> byDocument;

    private ManualRectificationIndex(Map<UUID, Map<Integer, Map<RectifiableField, ManualFieldValue>>> byDocument) {
        this.byDocument = byDocument;
    }

    public static ManualRectificationIndex of(Collection<ManualFieldValue> fields) {
        if (fields.isEmpty()) {
            return EMPTY;
        }
        Map<UUID, Map<Integer, Map<RectifiableField, ManualFieldValue>>> map = new HashMap<>();
        for (ManualFieldValue field : fields) {
            map.computeIfAbsent(field.documentId(), id -> new HashMap<>())
                    .computeIfAbsent(field.itemNumber(), item -> new EnumMap<>(RectifiableField.class))
                    .put(field.field(), field);
        }
        return new ManualRectificationIndex(map);
    }

    public boolean isEmpty() {
        return byDocument.isEmpty();
    }

    /** The active manual fields of the item; empty when none. */
    public Map<RectifiableField, ManualFieldValue> forItem(FiscalDocumentItem item) {
        if (byDocument.isEmpty() || item.getDocument() == null || item.getItemNumber() == null) {
            return Map.of();
        }
        return byDocument.getOrDefault(item.getDocument().getId(), Map.of()).getOrDefault(item.getItemNumber(), Map.of());
    }
}
