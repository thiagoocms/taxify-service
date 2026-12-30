package br.com.cshub.taxify.domain.manualrectification;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * What the assembly of a rectified version needs from the manual side of one note (MR-RN-10, 14, 15): the version of the
 * state, the fingerprint of the last assembled version and the active fields by item. A note that never had a manual
 * correction has no state at all ({@link #none()}): every assembly then behaves as it did before this feature.
 */
public final class ManualRectificationState {

    private static final ManualRectificationState NONE = new ManualRectificationState(false, 0, null, List.of());

    private final boolean exists;
    private final long version;
    private final String fingerprint;
    private final Map<Integer, Map<RectifiableField, ManualFieldValue>> byItem = new TreeMap<>();

    private ManualRectificationState(boolean exists, long version, String fingerprint, Collection<ManualFieldValue> fields) {
        this.exists = exists;
        this.version = version;
        this.fingerprint = fingerprint;
        for (ManualFieldValue field : fields) {
            byItem.computeIfAbsent(field.itemNumber(), item -> new EnumMap<>(RectifiableField.class)).put(field.field(), field);
        }
    }

    public static ManualRectificationState none() {
        return NONE;
    }

    public static ManualRectificationState of(long version, String fingerprint, Collection<ManualFieldValue> fields) {
        return new ManualRectificationState(true, version, fingerprint, fields);
    }

    /** Whether the note ever had a manual correction (its header row exists). */
    public boolean exists() {
        return exists;
    }

    public long version() {
        return version;
    }

    public String fingerprint() {
        return fingerprint;
    }

    public boolean hasActiveFields() {
        return !byItem.isEmpty();
    }

    /** The active fields of the item, in the order of {@link RectifiableField}; empty when none. */
    public Map<RectifiableField, ManualFieldValue> ofItem(int itemNumber) {
        return byItem.getOrDefault(itemNumber, Map.of());
    }

    public List<ManualFieldValue> all() {
        List<ManualFieldValue> all = new ArrayList<>();
        byItem.values().forEach(fields -> all.addAll(fields.values()));
        return all;
    }
}
