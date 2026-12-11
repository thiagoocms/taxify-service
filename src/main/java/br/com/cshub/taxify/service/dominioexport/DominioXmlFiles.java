package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.service.dominioexport.XmlNoteEvaluator.MirrorItem;
import br.com.cshub.taxify.service.dominioexport.XmlNoteEvaluator.Version;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** The CSVs of the ZIP of the XML export (spec 2026-12-10, XES-RN-17 to 19, 21): same conventions as {@link DominioFiles}. Pure. */
final class DominioXmlFiles {

    private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    /** A note written to the ZIP: its entry, version, the items swapped and the SHA-256 of the entry. */
    record WrittenNote(NoteRow note, String entryName, Version version, List<MirrorItem> mirrored, String sha256) {
    }

    /** A note left out with the items that caused it ({@code nItem:CFOP}, comma separated). */
    record LeftOutNote(NoteRow note, String reason, String items) {
    }

    private DominioXmlFiles() {
    }

    static byte[] files(List<WrittenNote> notes) {
        StringBuilder csv = new StringBuilder();
        DominioFiles.row(csv, "numero", "serie", "emissao", "chave", "arquivo_no_zip", "versao", "itens_espelhados", "sha256");
        for (WrittenNote written : notes) {
            NoteRow note = written.note();
            DominioFiles.row(csv, note.number(), note.series(), DominioFiles.day(note.issueDate()), note.accessKey(),
                    written.entryName(), written.version().name(), String.valueOf(written.mirrored().size()), written.sha256());
        }
        return DominioFiles.withBom(csv);
    }

    static byte[] mirrorMemory(List<WrittenNote> notes) {
        StringBuilder csv = new StringBuilder();
        DominioFiles.row(csv, "numero", "serie", "emissao", "chave", "fornecedor_cnpj", "item", "codigo_produto", "descricao",
                "cfop_fornecedor", "cfop_retificado", "cfop_espelho", "espelho_igual_fornecedor", "retificada_em");
        for (WrittenNote written : notes) {
            NoteRow note = written.note();
            for (MirrorItem item : written.mirrored()) {
                DominioFiles.row(csv, note.number(), note.series(), DominioFiles.day(note.issueDate()), note.accessKey(),
                        note.supplierDocument(), String.valueOf(item.item().itemNumber()), item.item().productCode(),
                        item.item().description(), item.supplierCfop(), item.rectifiedCfop(), item.result().mirror(),
                        item.sameAsSupplier() ? "S" : "N", moment(note.lastRectificationCheckedAt()));
            }
        }
        return DominioFiles.withBom(csv);
    }

    static byte[] leftOut(List<LeftOutNote> notes) {
        StringBuilder csv = new StringBuilder();
        DominioFiles.row(csv, "numero", "serie", "emissao", "chave", "motivo", "itens");
        for (LeftOutNote left : notes) {
            NoteRow note = left.note();
            DominioFiles.row(csv, note.number(), note.series(), DominioFiles.day(note.issueDate()), note.accessKey(), left.reason(),
                    left.items());
        }
        return DominioFiles.withBom(csv);
    }

    /** Stored with the Recife clock by the rectification: shown as it is. */
    private static String moment(LocalDateTime recife) {
        return recife == null ? "" : MOMENT.format(recife);
    }
}
