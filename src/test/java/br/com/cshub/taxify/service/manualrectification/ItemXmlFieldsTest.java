package br.com.cshub.taxify.service.manualrectification;

import br.com.cshub.taxify.domain.manualrectification.RectifiableField;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlDomParser;
import br.com.cshub.taxify.service.ItemXmlFields;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static br.com.cshub.taxify.integration.fiscalxml.FiscalXmlDom.first;
import static org.assertj.core.api.Assertions.assertThat;

/** MR-RN-03 and CT-01/CT-04: what each item of the note lets the analyst write (the groups of the XML), on the note of the spec. */
class ItemXmlFieldsTest {

    private static final String XML = """
            <infNFe xmlns="http://www.portalfiscal.inf.br/nfe">
              <det nItem="1">
                <prod><cProd>TEC-001</cProd><NCM>52081200</NCM><CFOP>6101</CFOP></prod>
                <imposto>
                  <ICMS><ICMS00><orig>0</orig><CST>00</CST><pICMS>12.00</pICMS></ICMS00></ICMS>
                  <PIS><PISAliq><CST>01</CST><pPIS>1.65</pPIS></PISAliq></PIS>
                  <IBSCBS><CST>000</CST><cClassTrib>000001</cClassTrib></IBSCBS>
                </imposto>
              </det>
              <det nItem="2">
                <prod><cProd>TEC-002</cProd><NCM>52082100</NCM><CFOP>6102</CFOP></prod>
                <imposto>
                  <ICMS><ICMSSN102><orig>0</orig><CSOSN>102</CSOSN></ICMSSN102></ICMS>
                  <ICMS-unused/>
                  <PIS><PISNT><CST>04</CST></PISNT></PIS>
                </imposto>
              </det>
            </infNFe>
            """;

    private Element det(int item) throws Exception {
        Element root = FiscalXmlDomParser.parse(XML.getBytes(StandardCharsets.UTF_8)).getDocumentElement();
        return (Element) root.getElementsByTagNameNS("*", "det").item(item - 1);
    }

    @Test
    void aGroupWithOnlyItsOwnCodeIsNotWritableAndShowsTheCode() throws Exception {
        ItemXmlFields.Writability icms00 = ItemXmlFields.writability(det(1), RectifiableField.CST_ICMS);

        assertThat(icms00.writable()).isFalse();
        assertThat(icms00.options()).containsExactly("00");
        assertThat(icms00.reason().messageKey()).isEqualTo("manualRectification.field.group.single");
        assertThat(icms00.reason().args()).containsExactly("ICMS00", "00");
        assertThat(ItemXmlFields.acceptsValue(det(1), RectifiableField.CST_ICMS, "60")).isFalse();
    }

    @Test
    void theCodesOfTheGroupOfTheItemAreTheOptions() throws Exception {
        assertThat(ItemXmlFields.writability(det(2), RectifiableField.CST_PIS).options()).containsExactly("04", "05", "06", "07", "08", "09");
        assertThat(ItemXmlFields.writability(det(2), RectifiableField.CSOSN).options()).containsExactly("102", "103", "300", "400");
        assertThat(ItemXmlFields.acceptsValue(det(2), RectifiableField.CST_PIS, "06")).isTrue();
        assertThat(ItemXmlFields.acceptsValue(det(2), RectifiableField.CST_PIS, "01")).isFalse();
        assertThat(ItemXmlFields.writability(det(1), RectifiableField.CST_PIS).options()).containsExactly("01", "02");
    }

    @Test
    void freeFieldsAreWritableWhenTheTagExistsAndNotInventedWhenItDoesNot() throws Exception {
        assertThat(ItemXmlFields.writability(det(1), RectifiableField.CFOP).writable()).isTrue();
        assertThat(ItemXmlFields.writability(det(1), RectifiableField.CFOP).options()).isEmpty();
        ItemXmlFields.Writability cest = ItemXmlFields.writability(det(1), RectifiableField.CEST);
        assertThat(cest.writable()).isFalse();
        assertThat(cest.reason().messageKey()).isEqualTo("manualRectification.field.tag.missing");
        assertThat(ItemXmlFields.locate(det(1), RectifiableField.CEST)).isNull();
        // a CSOSN note has no CST of ICMS, and the other way round
        assertThat(ItemXmlFields.locate(det(2), RectifiableField.CST_ICMS)).isNull();
        assertThat(ItemXmlFields.locate(det(1), RectifiableField.CSOSN)).isNull();
    }

    @Test
    void theClassificationMustStartWithTheCstOfIbsCbsOfTheItem() throws Exception {
        assertThat(ItemXmlFields.writability(det(1), RectifiableField.CLASS_TRIB).writable()).isTrue();
        assertThat(ItemXmlFields.acceptsValue(det(1), RectifiableField.CLASS_TRIB, "000002")).isTrue();
        assertThat(ItemXmlFields.acceptsValue(det(1), RectifiableField.CLASS_TRIB, "200001")).isFalse();
        assertThat(ItemXmlFields.writability(det(2), RectifiableField.CLASS_TRIB).writable()).isFalse();
    }

    @Test
    void theValueOfAFieldIsReadTrimmedFromTheItem() throws Exception {
        assertThat(ItemXmlFields.valueOf(det(1), RectifiableField.CFOP)).isEqualTo("6101");
        assertThat(ItemXmlFields.valueOf(det(1), RectifiableField.ALIQUOTA_ICMS)).isEqualTo("12.00");
        assertThat(ItemXmlFields.valueOf(det(1), RectifiableField.CST_IBSCBS)).isEqualTo("000");
        assertThat(first(det(2), "CSOSN")).isNotNull();
        assertThat(List.of(RectifiableField.values())).hasSize(15);
    }
}
