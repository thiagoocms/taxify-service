package br.com.cshub.taxify.support;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Fictitious XMLs of the NSU capture tests (CNPJs 11.222.333/0001-81, 12.345.678/0001-95, 11.444.777/0001-61 and
 * 33.444.555/0001-81, CPF 123.456.789-09). Keys of 44 digits built from the issuer's CNPJ, the month and a number.
 */
public final class NsuXmls {

    public static final String E1 = "11222333000181";
    public static final String E2 = "12345678000195";
    public static final String E3 = "33444555000181";
    public static final String OUTSIDER = "11444777000161";
    public static final String OTHER = "98765432000198";

    private NsuXmls() {
    }

    /** A 44-digit key: UF 26, yymm, the issuer, the model, series 001, the number, then padding. */
    public static String key(String issuer, String yymm, String model, int number) {
        String base = "26" + yymm + issuer + model + "001" + String.format("%09d", number) + "1" + "1234567";
        return (base + "0000000000").substring(0, 43) + "0";
    }

    public static byte[] nfe(String model, String issuer, String recipient, String dhEmi, int number, String cfop, String value) {
        String key = key(issuer, "2611", model, number);
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<nfeProc xmlns=\"http://www.portalfiscal.inf.br/nfe\" versao=\"4.00\"><NFe><infNFe Id=\"NFe" + key + "\" versao=\"4.00\">"
                + "<ide><cUF>26</cUF><natOp>VENDA</natOp><mod>" + model + "</mod><serie>1</serie><nNF>" + number + "</nNF>"
                + "<dhEmi>" + dhEmi + "</dhEmi><tpNF>1</tpNF></ide>"
                + "<emit><CNPJ>" + issuer + "</CNPJ><xNome>EMITENTE FICTICIO</xNome><enderEmit><cMun>2611606</cMun><UF>PE</UF></enderEmit>"
                + "<IE>123</IE><CRT>1</CRT></emit>"
                + (recipient == null ? "" : "<dest><CNPJ>" + recipient + "</CNPJ><xNome>DESTINATARIO FICTICIO</xNome>"
                + "<enderDest><cMun>2611606</cMun><UF>PE</UF></enderDest></dest>")
                + "<autXML><CNPJ>" + OTHER + "</CNPJ></autXML>"
                + "<det nItem=\"1\"><prod><cProd>1</cProd><xProd>PRODUTO FICTICIO</xProd><NCM>61091000</NCM><CFOP>" + cfop
                + "</CFOP><uCom>UN</uCom><qCom>1.0000</qCom><vUnCom>" + value + "</vUnCom><vProd>" + value + "</vProd></prod>"
                + "<imposto><ICMS><ICMSSN102><orig>0</orig><CSOSN>102</CSOSN></ICMSSN102></ICMS></imposto></det>"
                + "<total><ICMSTot><vProd>" + value + "</vProd><vNF>" + value + "</vNF></ICMSTot></total>"
                + "</infNFe></NFe><protNFe><infProt><chNFe>" + key + "</chNFe><dhRecbto>" + dhEmi + "</dhRecbto>"
                + "<cStat>100</cStat></infProt></protNFe></nfeProc>";
        return xml.getBytes(StandardCharsets.UTF_8);
    }

    public static byte[] nfe(String issuer, String recipient, String dhEmi, int number) {
        return nfe("55", issuer, recipient, dhEmi, number, "5102", "100.00");
    }

    public static byte[] cancellation(String key, String author, String dhEvento) {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><procEventoNFe xmlns=\"http://www.portalfiscal.inf.br/nfe\" versao=\"1.00\">"
                + "<evento versao=\"1.00\"><infEvento Id=\"ID110111" + key + "01\"><cOrgao>26</cOrgao><tpAmb>1</tpAmb>"
                + "<CNPJ>" + author + "</CNPJ><chNFe>" + key + "</chNFe><dhEvento>" + dhEvento + "</dhEvento>"
                + "<tpEvento>110111</tpEvento><nSeqEvento>1</nSeqEvento><verEvento>1.00</verEvento>"
                + "<detEvento versao=\"1.00\"><descEvento>Cancelamento</descEvento><nProt>126000000000001</nProt>"
                + "<xJust>Cancelamento ficticio de teste</xJust></detEvento></infEvento></evento>"
                + "<retEvento versao=\"1.00\"><infEvento><cStat>135</cStat><nProt>126000000000002</nProt></infEvento></retEvento>"
                + "</procEventoNFe>";
        return xml.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * A 50-digit key of the national NFS-e (Anexo I do leiaute): cMun 2611606, ambGer 2, tpInsc 2 (CNPJ), the issuer's
     * CNPJ, nNFSe in 13 digits, AAMM 2611, a 9-digit code and a check digit - fictitious, the digit is not computed.
     */
    public static String nfseKey(String issuer, int number) {
        return "2611606" + "2" + "2" + issuer + String.format("%013d", number) + "2611" + "123456789" + "0";
    }

    /** A national NFS-e (fictitious values) of {@code provider} to {@code taker}, issued at {@code dhEmi}. */
    public static byte[] nfse(String provider, String taker, String dhEmi, int number) {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><NFSe versao=\"1.00\" xmlns=\"http://www.sped.fazenda.gov.br/nfse\">"
                + "<infNFSe Id=\"NFS" + nfseKey(provider, number) + "\"><xLocEmi>Recife</xLocEmi><nNFSe>" + number + "</nNFSe>"
                + "<cLocIncid>2611606</cLocIncid><cStat>100</cStat><dhProc>" + dhEmi + "</dhProc>"
                + "<emit><CNPJ>" + provider + "</CNPJ><IM>123</IM><xNome>PRESTADORA FICTICIA</xNome></emit>"
                + "<valores><vBC>1000.00</vBC><pAliqAplic>5.00</pAliqAplic><vISSQN>50.00</vISSQN><vLiq>1000.00</vLiq></valores>"
                + "<DPS versao=\"1.00\"><infDPS Id=\"DPS1\"><tpAmb>1</tpAmb><dhEmi>" + dhEmi + "</dhEmi><serie>1</serie>"
                + "<nDPS>" + number + "</nDPS><dCompet>2026-11-01</dCompet><tpEmit>1</tpEmit><cLocEmi>2611606</cLocEmi>"
                + "<prest><CNPJ>" + provider + "</CNPJ></prest><toma><CNPJ>" + taker + "</CNPJ><xNome>TOMADORA FICTICIA</xNome></toma>"
                + "<serv><cServ><cTribNac>010101</cTribNac><xDescServ>Servico ficticio</xDescServ></cServ></serv>"
                + "<valores><vServPrest><vServ>1000.00</vServ></vServPrest><trib><tribMun><tribISSQN>1</tribISSQN>"
                + "<tpRetISSQN>1</tpRetISSQN><pAliq>5.00</pAliq></tribMun></trib></valores></infDPS></DPS>"
                + "</infNFSe></NFSe>";
        return xml.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * An {@code evento} of the national NFS-e (evento_v1.00.xsd / tiposEventos_v1.00.xsd): {@code type} 101101
     * (cancelamento, group {@code e101101}) or 105102 (cancelamento por substituição, {@code e105102} with chSubstituta),
     * any other code with an empty group. Fictitious author, key and text.
     */
    public static byte[] nfseEvent(String type, String key, String author, String dhEvento) {
        String group = switch (type) {
            case "101101" -> "<xDesc>Cancelamento de NFS-e</xDesc><cMotivo>1</cMotivo><xMotivo>Cancelamento ficticio de teste</xMotivo>";
            case "105102" -> "<xDesc>Cancelamento de NFS-e por Substituicao</xDesc><cMotivo>01</cMotivo>"
                    + "<xMotivo>Substituicao ficticia</xMotivo><chSubstituta>" + nfseKey(key.substring(9, 23), 999) + "</chSubstituta>";
            default -> "<xDesc>Evento ficticio</xDesc>";
        };
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><evento versao=\"1.00\" xmlns=\"http://www.sped.fazenda.gov.br/nfse\">"
                + "<infEvento Id=\"EVT" + key + type + "001\"><verAplic>SefinNac_1.0</verAplic><ambGer>2</ambGer>"
                + "<nSeqEvento>1</nSeqEvento><dhProc>" + dhEvento + "</dhProc><nDFe>1</nDFe>"
                + "<pedRegEvento versao=\"1.00\"><infPedReg Id=\"PRE" + key + type + "001\"><tpAmb>1</tpAmb>"
                + "<verAplic>EmissorFicticio_1.0</verAplic><dhEvento>" + dhEvento + "</dhEvento>"
                + (author.length() == 11 ? "<CPFAutor>" + author + "</CPFAutor>" : "<CNPJAutor>" + author + "</CNPJAutor>")
                + "<chNFSe>" + key + "</chNFSe><nPedRegEvento>1</nPedRegEvento>"
                + "<e" + type + ">" + group + "</e" + type + "></infPedReg></pedRegEvento></infEvento></evento>";
        return xml.getBytes(StandardCharsets.UTF_8);
    }

    public static byte[] cfe() {
        return ("<?xml version=\"1.0\"?><CFe><infCFe Id=\"CFe35260111222333000181590001234560000010000010\"><ide>"
                + "<dEmi>20261115</dEmi></ide></infCFe></CFe>").getBytes(StandardCharsets.UTF_8);
    }

    /**
     * A CT-e of model {@code model}: issuer {@code issuer}, sender {@code sender}, recipient {@code recipient}, the taker
     * by {@code toma3} code ({@code null} = toma4 with {@code takerDocument}), two carried NF-e keys.
     */
    public static byte[] cte(String model, String issuer, String sender, String recipient, String toma3, String takerDocument,
                             String dhEmi, int number, List<String> carried) {
        String key = key(issuer, "2611", model, number);
        StringBuilder refs = new StringBuilder();
        for (String ref : carried) {
            refs.append("<infNFe><chave>").append(ref).append("</chave></infNFe>");
        }
        String taker = toma3 != null ? "<toma3><toma>" + toma3 + "</toma></toma3>"
                : "<toma4><toma>4</toma>" + party(takerDocument) + "<xNome>TOMADOR FICTICIO</xNome>"
                + "<enderToma><UF>PE</UF></enderToma></toma4>";
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><cteProc xmlns=\"http://www.portalfiscal.inf.br/cte\" versao=\"4.00\">"
                + "<CTe><infCte Id=\"CTe" + key + "\" versao=\"4.00\"><ide><cUF>26</cUF><CFOP>5353</CFOP>"
                + "<natOp>PRESTACAO DE SERVICO DE TRANSPORTE</natOp><mod>" + model + "</mod><serie>1</serie><nCT>" + number
                + "</nCT><dhEmi>" + dhEmi + "</dhEmi><tpCTe>0</tpCTe><modal>01</modal><tpServ>0</tpServ>"
                + "<cMunIni>2611606</cMunIni><UFIni>PE</UFIni><cMunFim>2507507</cMunFim><UFFim>PB</UFFim>" + taker + "</ide>"
                + "<emit><CNPJ>" + issuer + "</CNPJ><xNome>TRANSPORTADORA FICTICIA</xNome><enderEmit><UF>PE</UF></enderEmit></emit>"
                + "<rem>" + party(sender) + "<xNome>REMETENTE FICTICIO</xNome><enderReme><UF>PE</UF></enderReme></rem>"
                + "<dest>" + party(recipient) + "<xNome>DESTINATARIO FICTICIO</xNome><enderDest><UF>PB</UF></enderDest></dest>"
                + "<vPrest><vTPrest>1250.00</vTPrest><vRec>1250.00</vRec></vPrest>"
                + "<imp><ICMS><ICMS00><CST>00</CST><vBC>1250.00</vBC><pICMS>12.00</pICMS><vICMS>150.00</vICMS></ICMS00></ICMS></imp>"
                + "<infCTeNorm><infCarga><vCarga>50000.00</vCarga></infCarga><infDoc>" + refs + "</infDoc></infCTeNorm>"
                + "</infCte></CTe><protCTe><infProt><chCTe>" + key + "</chCTe><dhRecbto>" + dhEmi + "</dhRecbto>"
                + "<cStat>100</cStat></infProt></protCTe></cteProc>";
        return xml.getBytes(StandardCharsets.UTF_8);
    }

    private static String party(String document) {
        if (document == null) {
            return "";
        }
        return document.length() == 11 ? "<CPF>" + document + "</CPF>" : "<CNPJ>" + document + "</CNPJ>";
    }

    public static byte[] zip(List<byte[]> xmls) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
            int i = 0;
            for (byte[] xml : xmls) {
                zip.putNextEntry(new ZipEntry("doc-" + (i++) + ".xml"));
                zip.write(xml);
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return buffer.toByteArray();
    }
}
