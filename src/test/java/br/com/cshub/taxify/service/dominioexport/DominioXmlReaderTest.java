package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.service.dominioexport.DominioXmlReader.NfeValues;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The amounts read from the original XML (DOM-RN-13) and the hardening of the parser. Fictitious NF-e. */
class DominioXmlReaderTest {

    static String nfe(String itemsXml, String totalXml) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><nfeProc xmlns=\"http://www.portalfiscal.inf.br/nfe\" versao=\"4.00\">"
                + "<NFe><infNFe Id=\"NFe26261144477700016155001000009001100000001\" versao=\"4.00\">"
                + "<ide><idDest>2</idDest></ide><emit><CNPJ>11444777000161</CNPJ><IE>123456789</IE></emit>"
                + itemsXml + "<total>" + totalXml + "</total></infNFe></NFe></nfeProc>";
    }

    static final String ITEM_1 = "<det nItem=\"1\"><prod><cProd>KIT-01</cProd><CFOP>6124</CFOP><vProd>1000.00</vProd></prod>"
            + "<imposto><ICMS><ICMS00><orig>0</orig><CST>00</CST><vBC>1000.00</vBC><pICMS>12.0000</pICMS><vICMS>120.00</vICMS></ICMS00></ICMS>"
            + "<IPI><cEnq>999</cEnq><IPITrib><CST>50</CST><vBC>1000.00</vBC><pIPI>5.00</pIPI><vIPI>50.00</vIPI></IPITrib></IPI></imposto></det>";
    static final String ITEM_2 = "<det nItem=\"2\"><prod><cProd>LUVA-01</cProd><CFOP>6102</CFOP><vProd>500.00</vProd><vFrete>30.00</vFrete>"
            + "<vDesc>5.00</vDesc><vOutro>2.00</vOutro></prod><imposto><ICMS><ICMS10><vBC>500.00</vBC><pICMS>12.00</pICMS><vICMS>60.00</vICMS>"
            + "<vBCST>600.00</vBCST><vICMSST>12.00</vICMSST><vFCPST>1.00</vFCPST></ICMS10></ICMS></imposto></det>";
    static final String TOTAL = "<ICMSTot><vProd>1500.00</vProd><vFrete>30.00</vFrete><vSeg>0.00</vSeg><vDesc>5.00</vDesc>"
            + "<vOutro>2.00</vOutro><vIPI>50.00</vIPI><vST>12.00</vST><vFCPST>1.00</vFCPST><vNF>1590.00</vNF></ICMSTot>";

    @Test
    void readsTotalsSupplierRegistrationAndEveryItem() throws Exception {
        NfeValues values = DominioXmlReader.read(nfe(ITEM_1 + ITEM_2, TOTAL).getBytes(StandardCharsets.UTF_8));
        assertThat(values.supplierStateRegistration()).isEqualTo("123456789");
        assertThat(values.totals().noteTotal()).isEqualByComparingTo("1590.00");
        assertThat(values.totals().amounts().ipi()).isEqualByComparingTo("50.00");
        assertThat(values.totals().amounts().icmsSt()).isEqualByComparingTo("12.00");
        assertThat(values.items()).containsOnlyKeys(1, 2);
        var first = values.items().get(1);
        assertThat(first.cfop()).isEqualTo("6124");
        assertThat(first.amounts().products()).isEqualByComparingTo("1000.00");
        assertThat(first.amounts().ipi()).isEqualByComparingTo("50.00");
        assertThat(first.icmsRate()).isEqualByComparingTo("12");
        assertThat(first.icmsAmount()).isEqualByComparingTo("120.00");
        var second = values.items().get(2);
        assertThat(second.amounts().freight()).isEqualByComparingTo("30.00");
        assertThat(second.amounts().discount()).isEqualByComparingTo("5.00");
        assertThat(second.amounts().otherExpenses()).isEqualByComparingTo("2.00");
        assertThat(second.amounts().icmsSt()).isEqualByComparingTo("12.00");
        assertThat(second.amounts().fcpSt()).isEqualByComparingTo("1.00");
        assertThat(second.icmsStBase()).isEqualByComparingTo("600.00");
        // 500 - 5 + 30 + 0 + 2 + 0 + 12 + 1
        assertThat(second.amounts().accountingValue()).isEqualByComparingTo("540.00");
    }

    @Test
    void aDoctypeIsRefusedSoNoExternalEntityIsEverResolved() {
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><nfeProc>&e;</nfeProc>";
        assertThatThrownBy(() -> DominioXmlReader.read(xxe.getBytes(StandardCharsets.UTF_8))).isInstanceOf(Exception.class);
    }

    @Test
    void anXmlWithoutInfNfeOrTotalsIsUnreadable() {
        assertThatThrownBy(() -> DominioXmlReader.read("<a/>".getBytes(StandardCharsets.UTF_8))).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> DominioXmlReader.read(nfe(ITEM_1, "").getBytes(StandardCharsets.UTF_8))).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> DominioXmlReader.read("not xml".getBytes(StandardCharsets.UTF_8))).isInstanceOf(Exception.class);
    }
}
