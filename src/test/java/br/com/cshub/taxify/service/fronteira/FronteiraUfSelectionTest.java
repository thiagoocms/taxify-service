package br.com.cshub.taxify.service.fronteira;

import br.com.cshub.taxify.domain.fiscaldocument.CfopFilter;
import br.com.cshub.taxify.domain.fiscaldocument.UfFilter;
import br.com.cshub.taxify.dto.fronteira.FronteiraDTOs;
import br.com.cshub.taxify.dto.fronteira.FronteiraDTOs.Flag;
import br.com.cshub.taxify.dto.fronteira.FronteiraDTOs.Result;
import br.com.cshub.taxify.dto.fronteira.FronteiraRuleDTOs;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The UF cut of the Fronteira report (spec 2026-12-30, CT-09, CT-10; FR-UF-11 to 13). Fictitious data. */
class FronteiraUfSelectionTest {

    private static final UUID U1 = UUID.fromString("0b6f1c1e-0000-4000-8000-0000000000a1");
    private static final UUID U2 = UUID.fromString("0b6f1c1e-0000-4000-8000-0000000000a2");

    private static FronteiraRuleDTOs.NoteCalc calc(String value) {
        BigDecimal amount = new BigDecimal(value);
        return new FronteiraRuleDTOs.NoteCalc(amount, amount, amount, true, false, List.of());
    }

    /** {@code cfops} null = a line without a note; {@code extractUf} is the extract line's own. */
    private static FronteiraDTOs.Line line(int number, String noteUf, String extractUf, List<String> cfops) {
        FronteiraDTOs.NoteRef ref = cfops == null ? null : new FronteiraDTOs.NoteRef(UUID.randomUUID(), "Fornecedor Exemplo", noteUf,
                null, new BigDecimal("1000.00"), "Venda", cfops, false, List.of(), false, null, null);
        return new FronteiraDTOs.Line(number, "R" + number, "05/11/2026", String.valueOf(number), extractUf, "11222333000181",
                new BigDecimal("1000.00"), new BigDecimal("100.00"), null, null, cfops == null ? List.of(Flag.SEM_XML) : List.of(), ref,
                Result.CONFERE, true, BigDecimal.ZERO, cfops == null ? null : calc("100.00"));
    }

    private static final List<FronteiraDTOs.Line> LINES = List.of(
            line(1, "MG", "MG", List.of("6102")),
            line(2, "RN", "RN", List.of("6102")),
            line(3, "RN", "RN", List.of("6910")),
            line(4, null, "RN", null));

    private static final List<FronteiraDTOs.Uncharged> UNCHARGED = List.of(
            new FronteiraDTOs.Uncharged(U1, "91", "Fornecedor Um", "11222333000181", "RN", null, new BigDecimal("500.00"),
                    List.of("6102"), false, List.of(), calc("45.00")),
            new FronteiraDTOs.Uncharged(U2, "92", "Fornecedor Dois", "11222333000181", "MG", null, new BigDecimal("100.00"),
                    List.of("6102"), false, List.of(), calc("12.00")));

    private static FronteiraDTOs.CfopSelection cut(List<String> cfops, List<String> ufs) {
        return FronteiraService.cfopSelection(CfopFilter.of(cfops), UfFilter.of(ufs), LINES, UNCHARGED);
    }

    /** CT-09: only UF - the line without XML enters by the extract's UF. */
    @Test
    void ct09OnlyUfKeepsTheNotesOfRnAndTheLineWithoutXmlOfRn() {
        FronteiraDTOs.CfopSelection cut = cut(List.of(), List.of("rn"));

        assertThat(cut.ufs()).containsExactly("RN");
        assertThat(cut.cfops()).isEmpty();
        assertThat(cut.matchingLines()).containsExactly(2, 3, 4);
        assertThat(cut.matchingUncharged()).containsExactly(U1);
        assertThat(cut.linesWithoutXml()).isEqualTo(1);
        assertThat(cut.totals().notes()).isEqualTo(3);
        assertThat(cut.totals().unchargedPreview()).isEqualByComparingTo("45.00");
    }

    /** CT-10: "and" with the CFOP - the line without XML never matches a CFOP filter, whatever its UF. */
    @Test
    void ct10UfAndCfopCombineWithAnd() {
        FronteiraDTOs.CfopSelection rn = cut(List.of("6102"), List.of("RN"));
        assertThat(rn.matchingLines()).containsExactly(2);
        assertThat(rn.matchingUncharged()).containsExactly(U1);
        assertThat(rn.linesWithoutXml()).isEqualTo(1);

        FronteiraDTOs.CfopSelection both = cut(List.of("6102"), List.of("MG", "RN", "MG"));
        assertThat(both.ufs()).containsExactly("MG", "RN");
        assertThat(both.matchingLines()).containsExactly(1, 2);
        assertThat(both.matchingUncharged()).containsExactly(U1, U2);
    }

    /** Only CFOP: as before (ufs empty, every line without XML counted). */
    @Test
    void onlyCfopIsAsBefore() {
        FronteiraDTOs.CfopSelection cut = cut(List.of("6102"), List.of());

        assertThat(cut.ufs()).isEmpty();
        assertThat(cut.matchingLines()).containsExactly(1, 2);
        assertThat(cut.linesWithoutXml()).isEqualTo(1);
        assertThat(cut.matchingUncharged()).containsExactly(U1, U2);
    }

    /** FR-UF-02: a note without the issuer's UF never matches a UF filter, even if the extract line has one. */
    @Test
    void aNoteWithoutUfDoesNotMatch() {
        List<FronteiraDTOs.Line> lines = List.of(line(1, null, "RN", List.of("6102")));
        FronteiraDTOs.CfopSelection cut = FronteiraService.cfopSelection(CfopFilter.none(), UfFilter.of(List.of("RN")), lines, List.of());
        assertThat(cut.matchingLines()).isEmpty();
    }

    /** FR-UF-11: no UF in the XML is null, never "". */
    @Test
    void blankIssuerUfBecomesNull() {
        assertThat(FronteiraService.blankToNull(UfFilter.normalize(null))).isNull();
        assertThat(FronteiraService.blankToNull(UfFilter.normalize("  "))).isNull();
        assertThat(FronteiraService.blankToNull(UfFilter.normalize(" mg "))).isEqualTo("MG");
    }
}
