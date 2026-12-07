package br.com.cshub.taxify.domain.dominioexport;

import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.Block;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.IcmsLine;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * The "Leiaute Domínio Sistemas com Separador" file of the entries (spec 2026-12-07, section 2.2): {@code 0000} (the
 * company), then per note one {@code 1000} per entry CFOP and its {@code 1020} tax lines. Pure: bytes out, no I/O.
 *
 * <p>Every record has a <b>fixed</b> number of fields (an empty field is empty text between two pipes). Text fields have
 * the pipe and the line breaks replaced by a space and are cut at their size; a character the charset cannot hold becomes
 * {@code ?} - both count in {@link Result#adjustedTexts()} (DOM-RN-21). Decimals use a comma, 2 places and no thousands
 * separator; dates are {@code dd/MM/yyyy}. The codes of species, situation and taxes come from the {@link Layout}: they
 * are the homologation's (D-DOM-01).
 *
 * <p>Final guard (DOM-RN-07): no {@code 1000} leaves with a CFOP outside {@code [123]\d{3}} - a {@link CfopGuardException}.
 */
public final class DominioTxtWriter {

    static final int FIELDS_0000 = 2;
    static final int FIELDS_1000 = 91;
    static final int FIELDS_1020 = 11;
    private static final String CRLF = "\r\n";
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    /** The codes and switches of the layout that the homologation settles. */
    public record Layout(String speciesCode, String situationCode, String icmsTaxCode, String ipiTaxCode, String icmsStTaxCode,
                         boolean leadingPipe, boolean fillDocumentCfop, Charset charset) {
    }

    /** One note of the file: the supplier and the blocks (one {@code 1000} each). */
    public record Note(UUID documentId, String supplierDocument, String supplierStateRegistration, String number, String series,
                       LocalDate issueDate, String accessKey, List<Block> blocks) {
    }

    /** The file and how many texts had to be adjusted. */
    public record Result(byte[] content, int adjustedTexts, int records1000) {
    }

    /** A {@code 1000} was about to leave with a CFOP that is not of entry - a programming error (DOM-RN-07). */
    public static final class CfopGuardException extends IllegalStateException {

        private final transient UUID documentId;

        CfopGuardException(UUID documentId) {
            super("CFOP outside the entry range in a 1000 record");
            this.documentId = documentId;
        }

        public UUID documentId() {
            return documentId;
        }
    }

    private final Layout layout;
    private int adjusted;

    private DominioTxtWriter(Layout layout) {
        this.layout = layout;
    }

    public static Result write(String companyDocument, List<Note> notes, Layout layout) {
        return new DominioTxtWriter(layout).build(companyDocument, notes);
    }

    private Result build(String companyDocument, List<Note> notes) {
        StringBuilder out = new StringBuilder();
        String[] header = new String[FIELDS_0000];
        header[0] = "0000";
        header[1] = digits(companyDocument);
        line(out, header);
        int records = 0;
        for (Note note : notes) {
            for (Block block : note.blocks()) {
                record1000(out, note, block);
                records++;
                record1020(out, block);
            }
        }
        return new Result(encode(out.toString()), adjusted, records);
    }

    private void record1000(StringBuilder out, Note note, Block block) {
        if (!EntryCfopResolver.isEntryCfop(block.cfop())) {
            throw new CfopGuardException(note.documentId());
        }
        String[] f = empty(FIELDS_1000);
        f[0] = "1000";
        f[1] = text(layout.speciesCode(), 10);
        f[2] = digits(note.supplierDocument());
        f[4] = text(block.accumulatorCode(), 10);
        f[5] = block.cfop();
        f[7] = text(note.number(), 20);
        f[8] = text(note.series(), 5);
        f[10] = date(note.issueDate());
        f[11] = date(note.issueDate());
        f[12] = money(block.accountingValue());
        f[16] = "T";
        f[25] = optionalMoney(block.amounts().freight());
        f[26] = optionalMoney(block.amounts().insurance());
        f[27] = optionalMoney(block.amounts().otherExpenses());
        f[38] = money(block.amounts().products());
        f[40] = text(layout.situationCode(), 10);
        f[43] = text(note.supplierStateRegistration(), 20);
        f[53] = digits(note.accessKey());
        f[56] = layout.fillDocumentCfop() ? text(block.supplierCfop(), 4) : "";
        f[89] = optionalMoney(block.amounts().ipi());
        f[90] = optionalMoney(block.amounts().icmsSt());
        line(out, f);
    }

    private void record1020(StringBuilder out, Block block) {
        for (IcmsLine icms : block.icms()) {
            String[] f = empty(FIELDS_1020);
            f[0] = "1020";
            f[1] = text(layout.icmsTaxCode(), 10);
            f[3] = money(icms.base());
            f[4] = money(icms.rate());
            f[5] = money(icms.amount());
            f[10] = money(block.accountingValue());
            line(out, f);
        }
        if (block.amounts().ipi().signum() > 0) {
            String[] f = empty(FIELDS_1020);
            f[0] = "1020";
            f[1] = text(layout.ipiTaxCode(), 10);
            f[5] = money(block.amounts().ipi());
            f[8] = money(block.amounts().ipi());
            f[10] = money(block.accountingValue());
            line(out, f);
        }
        if (block.amounts().icmsSt().signum() > 0) {
            String[] f = empty(FIELDS_1020);
            f[0] = "1020";
            f[1] = text(layout.icmsStTaxCode(), 10);
            f[3] = block.icmsStBase().signum() > 0 ? money(block.icmsStBase()) : "";
            f[5] = money(block.amounts().icmsSt());
            f[9] = money(block.amounts().icmsSt());
            f[10] = money(block.accountingValue());
            line(out, f);
        }
    }

    private void line(StringBuilder out, String[] fields) {
        String joined = String.join("|", fields);
        out.append(layout.leadingPipe() ? "|" + joined + "|" : joined).append(CRLF);
    }

    private static String[] empty(int size) {
        String[] fields = new String[size];
        Arrays.fill(fields, "");
        return fields;
    }

    /** A text field: no pipe nor line break, cut at {@code max}; the change is counted. */
    private String text(String value, int max) {
        if (value == null) {
            return "";
        }
        String clean = value.replace('|', ' ').replace('\r', ' ').replace('\n', ' ').strip();
        if (clean.length() > max) {
            clean = clean.substring(0, max);
        }
        if (!clean.equals(value)) {
            adjusted++;
        }
        return clean;
    }

    private static String digits(String value) {
        return value == null ? "" : value.replaceAll("\\D", "");
    }

    private static String date(LocalDate day) {
        return day == null ? "" : DATE.format(day);
    }

    static String money(BigDecimal value) {
        return value == null ? "" : value.setScale(2, RoundingMode.HALF_UP).toPlainString().replace('.', ',');
    }

    /** Zero is left empty (DOM-RN-16: only what the document has). */
    private static String optionalMoney(BigDecimal value) {
        return value == null || value.signum() == 0 ? "" : money(value);
    }

    /** The file in the charset; a character it cannot hold becomes {@code ?} and counts as an adjusted text. */
    private byte[] encode(String content) {
        try {
            ByteBuffer strict = layout.charset().newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(content));
            return toBytes(strict);
        } catch (CharacterCodingException unmappable) {
            adjusted += countUnmappable(content);
            try {
                return toBytes(layout.charset().newEncoder().onMalformedInput(CodingErrorAction.REPLACE)
                        .onUnmappableCharacter(CodingErrorAction.REPLACE).replaceWith(new byte[]{'?'})
                        .encode(CharBuffer.wrap(content)));
            } catch (CharacterCodingException impossible) {
                throw new IllegalStateException("charset cannot encode the replacement", impossible);
            }
        }
    }

    private int countUnmappable(String content) {
        var encoder = layout.charset().newEncoder();
        List<Integer> bad = new ArrayList<>();
        content.codePoints().forEach(cp -> {
            if (!encoder.canEncode(new String(Character.toChars(cp)))) {
                bad.add(cp);
            }
        });
        return bad.size();
    }

    private static byte[] toBytes(ByteBuffer buffer) {
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        return bytes;
    }
}
