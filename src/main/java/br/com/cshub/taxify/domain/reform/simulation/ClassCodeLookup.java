package br.com.cshub.taxify.domain.reform.simulation;

import java.util.List;

/**
 * What the official cClassTrib catalog knows about one code (F1a, TO-RN-07), before the date is applied:
 * <ul>
 *   <li>{@link #noTable()} - no version ever activated ({@code activeTable} null);</li>
 *   <li>{@link #unknown} - the code is in no activated version ({@code rows} empty);</li>
 *   <li>{@link #found} - the rows of the first version that has it ({@code sourceTable}, the active one or an older
 *       one), with the implicit end of TO-RN-07 already applied.</li>
 * </ul>
 */
public record ClassCodeLookup(ClassTableVersion activeTable, ClassTableVersion sourceTable, List<ClassCodeRow> rows) {

    public ClassCodeLookup {
        rows = rows == null ? List.of() : List.copyOf(rows);
    }

    public static ClassCodeLookup noTable() {
        return new ClassCodeLookup(null, null, List.of());
    }

    public static ClassCodeLookup unknown(ClassTableVersion activeTable) {
        return new ClassCodeLookup(activeTable, null, List.of());
    }

    public static ClassCodeLookup found(ClassTableVersion activeTable, ClassTableVersion sourceTable, List<ClassCodeRow> rows) {
        return new ClassCodeLookup(activeTable, sourceTable, rows);
    }

    public boolean hasTable() {
        return activeTable != null;
    }
}
