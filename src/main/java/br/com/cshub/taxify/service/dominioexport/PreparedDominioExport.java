package br.com.cshub.taxify.service.dominioexport;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * An export ready to send (DOM-RN-20/24): the ZIP is a temporary file that {@link #close()} always deletes - after the
 * stream, on an error and when the client leaves. Nothing goes to the storage.
 */
public final class PreparedDominioExport implements AutoCloseable {

    private final Path file;
    private final String fileName;
    private final UUID exportId;
    private final int notes;
    private final int items;
    private final int excluded;
    private final int mirroredNotes;

    PreparedDominioExport(Path file, String fileName, UUID exportId, int notes, int items, int excluded) {
        this(file, fileName, exportId, notes, items, excluded, 0);
    }

    /** The XML export: {@code items} are the items with a mirror CFOP, {@code mirroredNotes} the notes that have some. */
    PreparedDominioExport(Path file, String fileName, UUID exportId, int notes, int items, int excluded, int mirroredNotes) {
        this.mirroredNotes = mirroredNotes;
        this.file = file;
        this.fileName = fileName;
        this.exportId = exportId;
        this.notes = notes;
        this.items = items;
        this.excluded = excluded;
    }

    public String fileName() {
        return fileName;
    }

    /** Null when the history line could not be written (it never stops the export). */
    public UUID exportId() {
        return exportId;
    }

    public int notes() {
        return notes;
    }

    public int items() {
        return items;
    }

    public int mirroredNotes() {
        return mirroredNotes;
    }

    public int excluded() {
        return excluded;
    }

    public long size() throws IOException {
        return Files.size(file);
    }

    public void writeTo(OutputStream out) throws IOException {
        Files.copy(file, out);
    }

    @Override
    public void close() {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // the temp directory is cleaned by the system; the next export does not depend on it
        }
    }
}
