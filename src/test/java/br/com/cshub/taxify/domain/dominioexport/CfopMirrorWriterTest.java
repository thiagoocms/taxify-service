package br.com.cshub.taxify.domain.dominioexport;

import br.com.cshub.taxify.domain.dominioexport.CfopMirrorWriter.InconsistentException;
import br.com.cshub.taxify.domain.dominioexport.CfopMirrorWriter.ItemExpectation;
import br.com.cshub.taxify.domain.dominioexport.CfopMirrorWriter.Kind;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** XES-RN-09 to 11 and CT-XES-01, 02, 09, 10 and 13, with fictitious XML. */
class CfopMirrorWriterTest {

    private static String det(int number, String cfopElement) {
        return "<det nItem=\"" + number + "\">\n    <prod><cProd>P" + number + "</cProd>" + cfopElement + "<vProd>10.00</vProd></prod>\n</det>\n";
    }

    private static byte[] xml(String... dets) {
        return ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!-- retificada: <det nItem=\"9\"><CFOP>1111</CFOP></det> -->\n"
                + "<nfeProc xmlns=\"http://www.portalfiscal.inf.br/nfe\"><NFe><infNFe Id=\"NFe1\">\n" + String.join("", dets)
                + "</infNFe><Signature><SignatureValue>AAAA</SignatureValue></Signature></NFe><protNFe/></nfeProc>\n")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static Map<Integer, ItemExpectation> expected(Object... pairs) {
        Map<Integer, ItemExpectation> map = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 3) {
            map.put((Integer) pairs[index], new ItemExpectation((String) pairs[index + 1], (String) pairs[index + 2]));
        }
        return map;
    }

    private static int differences(byte[] first, byte[] second) {
        int count = 0;
        for (int index = 0; index < first.length; index++) {
            if (first[index] != second[index]) {
                count++;
            }
        }
        return count;
    }

    @Test
    void onlyTheFirstDigitOfTheRectifiedItemChanges() throws Exception {
        byte[] base = xml(det(1, "<CFOP>2124</CFOP>"));
        byte[] result = CfopMirrorWriter.write(base, expected(1, "2124", "6124"));
        assertThat(result).hasSameSizeAs(base);
        assertThat(differences(base, result)).isEqualTo(1);
        assertThat(new String(result, StandardCharsets.UTF_8)).contains("<CFOP>6124</CFOP>").doesNotContain("<CFOP>2124</CFOP>");
    }

    @Test
    void anItemWithoutRectificationStaysAndAnotherChangesItsOperation() throws Exception {
        byte[] base = xml(det(1, "<CFOP>2556</CFOP>"), det(2, "<CFOP>6102</CFOP>"));
        byte[] result = CfopMirrorWriter.write(base, expected(1, "2556", "6556", 2, "6102", null));
        String text = new String(result, StandardCharsets.UTF_8);
        assertThat(text).contains("<CFOP>6556</CFOP>").contains("<CFOP>6102</CFOP>");
        assertThat(differences(base, result)).isEqualTo(1);
    }

    @Test
    void spacesPrefixesCommentsAndSignatureAreUntouched() throws Exception {
        byte[] base = xml(det(1, "<CFOP>\n      1556 \n   </CFOP>"));
        byte[] result = CfopMirrorWriter.write(base, expected(1, "1556", "5556"));
        assertThat(differences(base, result)).isEqualTo(1);
        String text = new String(result, StandardCharsets.UTF_8);
        assertThat(text).contains("<CFOP>\n      5556 \n   </CFOP>").contains("<!-- retificada: <det nItem=\"9\"><CFOP>1111</CFOP></det> -->")
                .contains("<SignatureValue>AAAA</SignatureValue>");
    }

    @Test
    void withoutMirrorTheSameBytesComeBack() throws Exception {
        byte[] base = xml(det(1, "<CFOP>2102</CFOP>"));
        assertThat(CfopMirrorWriter.write(base, expected(1, "2102", null))).isSameAs(base);
    }

    @Test
    void aCfopDifferentFromTheStoredOneIsInconsistent() {
        byte[] base = xml(det(1, "<CFOP>2102</CFOP>"));
        assertThatThrownBy(() -> CfopMirrorWriter.write(base, expected(1, "2124", "6124")))
                .isInstanceOfSatisfying(InconsistentException.class, error -> assertThat(error.kind()).isEqualTo(Kind.CFOP_MISMATCH));
    }

    @Test
    void aDetWithoutStoredItemAndAnItemWithoutDetAreInconsistent() {
        byte[] base = xml(det(1, "<CFOP>2124</CFOP>"), det(2, "<CFOP>2124</CFOP>"));
        assertThatThrownBy(() -> CfopMirrorWriter.write(base, expected(1, "2124", "6124")))
                .isInstanceOfSatisfying(InconsistentException.class, error -> assertThat(error.kind()).isEqualTo(Kind.EXTRA_DET));
        assertThatThrownBy(() -> CfopMirrorWriter.write(xml(det(1, "<CFOP>2124</CFOP>")), expected(1, "2124", "6124", 2, "2124", "6124")))
                .isInstanceOfSatisfying(InconsistentException.class, error -> assertThat(error.kind()).isEqualTo(Kind.MISSING_ITEM));
    }

    @Test
    void noCfopOrManyCfopsInAnItemAreInconsistent() {
        assertThatThrownBy(() -> CfopMirrorWriter.write(xml(det(1, "")), expected(1, "2124", "6124")))
                .isInstanceOfSatisfying(InconsistentException.class, error -> assertThat(error.kind()).isEqualTo(Kind.NO_CFOP));
        assertThatThrownBy(() -> CfopMirrorWriter.write(xml(det(1, "<CFOP>2124</CFOP><CFOP>2124</CFOP>")), expected(1, "2124", "6124")))
                .isInstanceOfSatisfying(InconsistentException.class, error -> assertThat(error.kind()).isEqualTo(Kind.MULTIPLE_CFOP));
    }

    @Test
    void everyCfopWrittenIsAnExitOne() throws Exception {
        byte[] result = CfopMirrorWriter.write(xml(det(1, "<CFOP>1124</CFOP>"), det(2, "<CFOP>3102</CFOP>"), det(3, "<CFOP>2556</CFOP>")),
                expected(1, "1124", "5124", 2, "3102", "7102", 3, "2556", "6556"));
        List<String> written = java.util.regex.Pattern.compile("<CFOP>(\\d{4})</CFOP>").matcher(new String(result, StandardCharsets.UTF_8))
                .results().map(match -> match.group(1)).toList();
        assertThat(written).filteredOn(cfop -> !cfop.equals("1111")).allMatch(cfop -> cfop.matches("^[567]\\d{3}$"));
    }
}
