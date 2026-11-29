package br.com.cshub.taxify.support;

import java.nio.charset.StandardCharsets;

/** Fictitious CT-e events (CT-e 4.00 layout: procEventoCTe with eventoCTe and retEventoCTe) for the tests. */
public final class CteXmls {

    private CteXmls() {
    }

    /** A registered cancellation (110111) of the CT-e {@code key}, by {@code author}. */
    public static byte[] cancellation(String key, String author, String dhEvento) {
        return ("<procEventoCTe xmlns=\"http://www.portalfiscal.inf.br/cte\" versao=\"4.00\"><eventoCTe versao=\"4.00\">"
                + "<infEvento Id=\"ID110111" + key + "001\"><cOrgao>26</cOrgao><tpAmb>1</tpAmb><CNPJ>" + author + "</CNPJ>"
                + "<chCTe>" + key + "</chCTe><dhEvento>" + dhEvento + "</dhEvento><tpEvento>110111</tpEvento>"
                + "<nSeqEvento>1</nSeqEvento><detEvento versaoEvento=\"4.00\"><evCancCTe><descEvento>Cancelamento</descEvento>"
                + "<nProt>126000000000001</nProt><xJust>Cancelamento ficticio de teste</xJust></evCancCTe></detEvento>"
                + "</infEvento></eventoCTe><retEventoCTe versao=\"4.00\"><infEvento><cStat>135</cStat>"
                + "<nProt>126000000000002</nProt></infEvento></retEventoCTe></procEventoCTe>").getBytes(StandardCharsets.UTF_8);
    }

    /** {@code xml} (a CT-e) with {@code document} added only in {@code autXML}. */
    public static byte[] withAutXml(byte[] xml, String document) {
        return new String(xml, StandardCharsets.UTF_8).replace("</infCte>", "<autXML><CNPJ>" + document + "</CNPJ></autXML></infCte>")
                .getBytes(StandardCharsets.UTF_8);
    }
}
