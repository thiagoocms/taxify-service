package br.com.cshub.taxify.domain.dominioexport;

import br.com.cshub.taxify.domain.dominioexport.DominioTxtWriter.CfopGuardException;
import br.com.cshub.taxify.domain.dominioexport.DominioTxtWriter.Layout;
import br.com.cshub.taxify.domain.dominioexport.DominioTxtWriter.Note;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.Block;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.IcmsLine;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.ResolvedItem;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The TXT of the Domínio layout (DOM-RN-07, 16, 17, 21; CA-DOM-04 and 18; CT-DOM-20). Fictitious data; test codes only. */
class DominioTxtWriterTest {

    private static final Charset WIN = Charset.forName("windows-1252");
    private static final Layout LAYOUT = new Layout("36", "0", "1", "2", "3", false, true, WIN);

    private static BigDecimal d(String value) {
        return new BigDecimal(value);
    }

    private static Block block(String cfop, String accumulator, ItemAmounts amounts, String accounting) {
        return new Block(cfop, accumulator, "6124", d(accounting), amounts, BigDecimal.ZERO,
                List.of(new IcmsLine(d("1000.00"), d("12.00"), d("120.00"))), List.<ResolvedItem>of());
    }

    private static Note note(String series, Block... blocks) {
        return new Note(UUID.randomUUID(), "11444777000161", "123456789", "9001", series, LocalDate.of(2026, 11, 20),
                "26261144477700016155001000009001100000001", List.of(blocks));
    }

    private static List<String[]> lines(DominioTxtWriter.Result result, Charset charset) {
        return new String(result.content(), charset).lines().map(line -> line.split("\\|", -1)).toList();
    }

    @Test
    void writesTheCompanyAndOneRecord1000PerBlockWithTheCfopOfEntryAndTheAccumulator() {
        ItemAmounts amounts = new ItemAmounts(d("1000.00"), null, d("30.00"), null, null, d("50.00"), null, null);
        DominioTxtWriter.Result result = DominioTxtWriter.write("11.222.333/0001-81",
                List.of(note("1", block("2124", "30", amounts, "1050.00"), block("2556", "12", ItemAmounts.ZERO, "500.00"))),
                LAYOUT);
        List<String[]> lines = lines(result, WIN);
        assertThat(lines.get(0)).containsExactly("0000", "11222333000181");
        String[] first = lines.get(1);
        assertThat(first[0]).isEqualTo("1000");
        assertThat(first[1]).isEqualTo("36");
        assertThat(first[2]).isEqualTo("11444777000161");
        assertThat(first[4]).isEqualTo("30");
        assertThat(first[5]).isEqualTo("2124");
        assertThat(first[7]).isEqualTo("9001");
        assertThat(first[8]).isEqualTo("1");
        assertThat(first[10]).isEqualTo("20/11/2026");
        assertThat(first[11]).isEqualTo("20/11/2026");
        assertThat(first[12]).isEqualTo("1050,00");
        assertThat(first[16]).isEqualTo("T");
        assertThat(first[25]).isEqualTo("30,00");
        assertThat(first[38]).isEqualTo("1000,00");
        assertThat(first[40]).isEqualTo("0");
        assertThat(first[43]).isEqualTo("123456789");
        assertThat(first[53]).isEqualTo("26261144477700016155001000009001100000001");
        assertThat(first[56]).isEqualTo("6124");
        assertThat(first[89]).isEqualTo("50,00");
        assertThat(result.records1000()).isEqualTo(2);
        assertThat(lines.stream().filter(line -> line[0].equals("1000")).map(line -> line[5])).containsExactly("2124", "2556");
    }

    @Test
    void everyRecordHasAFixedNumberOfFields() {
        ItemAmounts amounts = new ItemAmounts(d("1000.00"), null, null, null, null, d("50.00"), d("20.00"), null);
        Block withSt = new Block("1556", "12", "5102", d("1070.00"), amounts, d("100.00"),
                List.of(new IcmsLine(d("1000.00"), d("12.00"), d("120.00"))), List.of());
        DominioTxtWriter.Result result = DominioTxtWriter.write("11222333000181",
                List.of(note("1", withSt), note("2", block("1124", null, ItemAmounts.ZERO, "10.00"))), LAYOUT);
        for (String[] fields : lines(result, WIN)) {
            int expected = switch (fields[0]) {
                case "0000" -> DominioTxtWriter.FIELDS_0000;
                case "1000" -> DominioTxtWriter.FIELDS_1000;
                case "1020" -> DominioTxtWriter.FIELDS_1020;
                default -> throw new AssertionError(fields[0]);
            };
            assertThat(fields).as(fields[0]).hasSize(expected);
        }
        assertThat(lines(result, WIN).stream().filter(line -> line[0].equals("1020"))).hasSize(1 + 1 + 1 + 1);
    }

    /** CA-DOM-18 and CT-DOM-20: pipe and line break become a space and the field count does not change. */
    @Test
    void aPipeOrLineBreakInATextBecomesASpace() {
        ItemAmounts amounts = new ItemAmounts(d("10.00"), null, null, null, null, null, null, null);
        DominioTxtWriter.Result result = DominioTxtWriter.write("11222333000181",
                List.of(note("A|B\nC",block("1556", "12", amounts, "10.00"))), LAYOUT);
        String text = new String(result.content(), WIN);
        assertThat(text).contains("|A B C|");
        assertThat(result.adjustedTexts()).isGreaterThanOrEqualTo(1);
        for (String[] fields : lines(result, WIN)) {
            assertThat(fields.length).isIn(DominioTxtWriter.FIELDS_0000, DominioTxtWriter.FIELDS_1000, DominioTxtWriter.FIELDS_1020);
        }
    }

    @Test
    void aCharacterTheCharsetCannotHoldBecomesAQuestionMarkAndIsCounted() {
        ItemAmounts amounts = new ItemAmounts(d("10.00"), null, null, null, null, null, null, null);
        DominioTxtWriter.Result result = DominioTxtWriter.write("11222333000181",
                List.of(note("中", block("1556", "12", amounts, "10.00"))), LAYOUT);
        assertThat(new String(result.content(), WIN)).contains("|?|");
        assertThat(result.adjustedTexts()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void theLinesEndInCrLfAndCanStartAndEndWithAPipe() {
        Layout pipes = new Layout("36", "0", "1", "2", "3", true, false, StandardCharsets.UTF_8);
        DominioTxtWriter.Result result = DominioTxtWriter.write("11222333000181",
                List.of(note("1", block("1556", "12", ItemAmounts.ZERO, "10.00"))), pipes);
        String text = new String(result.content(), StandardCharsets.UTF_8);
        assertThat(text).startsWith("|0000|11222333000181|\r\n");
        text.split("\r\n");
        for (String line : text.split("\r\n")) {
            assertThat(line).startsWith("|").endsWith("|");
        }
    }

    @Test
    void theDocumentCfopFieldStaysEmptyUnlessTheLayoutAsksForIt() {
        Layout without = new Layout("36", "0", "1", "2", "3", false, false, WIN);
        DominioTxtWriter.Result result = DominioTxtWriter.write("11222333000181",
                List.of(note("1", block("1556", "12", ItemAmounts.ZERO, "10.00"))), without);
        assertThat(lines(result, WIN).stream().filter(line -> line[0].equals("1000")).findFirst().orElseThrow()[56]).isEmpty();
    }

    /** CA-DOM-04: no 1000 leaves with a CFOP of exit - the final guard. */
    @Test
    void theFinalGuardRefusesAnyCfopThatIsNotOfEntry() {
        for (String cfop : new String[]{"5102", "6124", "7101", "0102", "155", null}) {
            Note bad = note("1", block(cfop, "12", ItemAmounts.ZERO, "10.00"));
            assertThatThrownBy(() -> DominioTxtWriter.write("11222333000181", List.of(bad), LAYOUT))
                    .as(String.valueOf(cfop)).isInstanceOf(CfopGuardException.class);
        }
    }

    @Test
    void noRecord1000OfAnyEntryCfopStartsWith567() {
        for (String cfop : new String[]{"1102", "2124", "3949", "1556"}) {
            DominioTxtWriter.Result result = DominioTxtWriter.write("11222333000181",
                    List.of(note("1", block(cfop, "12", ItemAmounts.ZERO, "10.00"))), LAYOUT);
            assertThat(lines(result, WIN).stream().filter(line -> line[0].equals("1000")).map(line -> line[5]))
                    .allSatisfy(value -> assertThat(value).matches("[123]\\d{3}"));
        }
    }

    @Test
    void zeroOptionalAmountsAreEmptyAndTheContabilAndProductsAreAlwaysThere() {
        DominioTxtWriter.Result result = DominioTxtWriter.write("11222333000181",
                List.of(note("1", block("1556", "12", new ItemAmounts(d("10.00"), null, null, null, null, null, null, null), "10.00"))),
                LAYOUT);
        String[] record = lines(result, WIN).stream().filter(line -> line[0].equals("1000")).findFirst().orElseThrow();
        assertThat(record[25]).isEmpty();
        assertThat(record[89]).isEmpty();
        assertThat(record[12]).isEqualTo("10,00");
        assertThat(record[38]).isEqualTo("10,00");
    }
}
