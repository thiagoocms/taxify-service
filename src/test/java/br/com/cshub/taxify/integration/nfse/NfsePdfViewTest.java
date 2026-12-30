package br.com.cshub.taxify.integration.nfse;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/** NP-RN-04 to 10 and CT-NP-01 to 06: the PDF view reads only what the XML carries; fictitious fixtures. */
class NfsePdfViewTest {

    private static final String KEY = "26116062112233300018100000000000012345678901234567";

    /** National NFS-e with the optional groups; the parties carry phone and e-mail that must never show. */
    private static String national(String dhEmi, String tpRetIss, String taker, String extraDps, String valuesOfNfse) {
        return """
                <NFSe versao="1.00" xmlns="http://www.sped.fazenda.gov.br/nfse">
                <infNFSe Id="NFS%s">
                  <xLocEmi>Recife</xLocEmi><nNFSe>123</nNFSe><cLocIncid>2611606</cLocIncid>
                  <emit><CNPJ>11222333000181</CNPJ><IM>4455</IM><xNome>Prestadora Exemplo Ltda</xNome>
                    <enderNac><xLgr>Rua das Flores</xLgr><nro>100</nro><xBairro>Centro</xBairro><cMun>2611606</cMun><UF>PE</UF><CEP>50000000</CEP></enderNac>
                    <fone>81999990000</fone><email>prestadora@exemplo.test</email></emit>
                  <valores>%s</valores>
                  <DPS versao="1.00"><infDPS Id="DPS1">
                    <dhEmi>%s</dhEmi><serie>1</serie><nDPS>99</nDPS><dCompet>2026-12-31</dCompet><cLocEmi>2611606</cLocEmi>
                    <prest><CNPJ>11222333000181</CNPJ></prest>
                    %s
                    <serv><cServ><cTribNac>010101</cTribNac><cTribMun>001</cTribMun><xDescServ>Desenvolvimento de sistemas</xDescServ></cServ></serv>
                    <valores><vServPrest><vServ>1000.5</vServ></vServPrest>
                      <trib><tribMun><tribISSQN>1</tribISSQN><tpRetISSQN>%s</tpRetISSQN><pAliq>5.00</pAliq></tribMun>
                        <tribFed><piscofins><CST>01</CST><vPis>6.50</vPis><vCofins>30.00</vCofins><tpRetPisCofins>2</tpRetPisCofins></piscofins>
                          <vRetCP>110.00</vRetCP><vRetIRRF>15.00</vRetIRRF><vRetCSLL>10.00</vRetCSLL></tribFed></trib></valores>
                    %s
                  </infDPS></DPS>
                </infNFSe></NFSe>
                """.formatted(KEY, valuesOfNfse, dhEmi, taker, tpRetIss, extraDps);
    }

    private static final String VALUES = "<vBC>1000.50</vBC><pAliqAplic>5.00</pAliqAplic><vISSQN>100.00</vISSQN><vLiq>788.50</vLiq>";
    private static final String TAKER_PJ = "<toma><CNPJ>11444777000161</CNPJ><xNome>Tomador Exemplo Ltda</xNome><IM>77</IM>"
            + "<end><endNac><cMun>2611606</cMun><CEP>50010000</CEP></endNac><xLgr>Av. Central</xLgr><nro>5</nro><xBairro>Boa Vista</xBairro></end>"
            + "<fone>81988887777</fone><email>tomador@exemplo.test</email></toma>";

    private static NfsePdfView view(String xml) {
        return NfsePdfView.read(xml.getBytes(StandardCharsets.UTF_8)).orElseThrow();
    }

    private static String value(NfsePdfView view, String label) {
        return view.blocks().stream().flatMap(b -> b.fields().stream()).filter(f -> f.label().equals(label))
                .map(NfsePdfView.Field::value).findFirst().orElse(null);
    }

    private static List<String> labels(NfsePdfView view) {
        return view.blocks().stream().flatMap(b -> b.fields().stream()).map(NfsePdfView.Field::label).toList();
    }

    private static String allText(NfsePdfView view) {
        return view.blocks().stream().flatMap(b -> b.fields().stream()).map(f -> f.label() + "=" + f.value()).reduce("", (a, b) -> a + "|" + b);
    }

    @Test
    void ctNp01NationalShowsTheXmlFieldsWithTheRetentionTextAndNoIntermediary() {
        NfsePdfView view = view(national("2026-12-10T10:00:00-03:00", "2", TAKER_PJ, "", VALUES));

        assertThat(view.layout()).isEqualTo("NACIONAL");
        assertThat(view.title()).isEqualTo("NFS-e — visualização (padrão nacional)");
        assertThat(view.notice()).contains("Não substitui a NFS-e").contains("Portal Nacional da NFS-e");
        assertThat(value(view, "Chave de acesso")).isEqualTo("2611 6062 1122 3330 0018 1000 0000 0000 0123 4567 8901 2345 67");
        assertThat(value(view, "Número da NFS-e")).isEqualTo("123");
        assertThat(value(view, "Número da DPS")).isEqualTo("99");
        assertThat(value(view, "Competência")).isEqualTo("12/2026");
        assertThat(value(view, "Retenção do ISS")).isEqualTo("Retido (2)");
        assertThat(value(view, "ISS")).isEqualTo("100,00"); // the vISSQN of the XML, not base x rate
        assertThat(value(view, "Valor do serviço")).isEqualTo("1.000,50");
        assertThat(value(view, "Alíquota aplicada (%)")).isEqualTo("5,00");
        assertThat(value(view, "IRRF retido")).isEqualTo("15,00");
        assertThat(value(view, "CP/INSS retido")).isEqualTo("110,00");
        assertThat(value(view, "Retenção de PIS/COFINS")).isEqualTo("Não retido (2)");
        assertThat(view.blocks()).extracting(NfsePdfView.Block::title).doesNotContain("Intermediário");
        assertThat(value(view, "CNPJ/CPF")).isEqualTo("11.222.333/0001-81");
        assertThat(allText(view)).contains("Rua das Flores, 100, Centro, município IBGE 2611606/PE, 50000-000");
    }

    @Test
    void doesNotInventFieldsTheXmlLacks() {
        NfsePdfView view = view(national("2026-12-10T10:00:00-03:00", "1", TAKER_PJ, "", VALUES));

        // no deductions, no vDedRed: no row at all, never "0,00"
        assertThat(labels(view)).doesNotContain("Deduções/reduções", "Informações complementares")
                .contains("Valor líquido");
        assertThat(value(view, "Retenção do ISS")).isEqualTo("Não retido (1)");
        assertThat(value(view, "Deduções/reduções")).isNull();
    }

    @Test
    void ctNp06AndCaNp07TheEmissionGoesToRecifeAcrossTheTurnOfTheYear() {
        assertThat(value(view(national("2026-12-31T22:30:00-04:00", "1", TAKER_PJ, "", VALUES)), "Emissão (horário de Recife)"))
                .isEqualTo("31/12/2026 23:30:00");
        assertThat(value(view(national("2027-01-01T00:30:00-02:00", "1", TAKER_PJ, "", VALUES)), "Emissão (horário de Recife)"))
                .isEqualTo("31/12/2026 23:30:00");
    }

    @Test
    void caNp08TheTakerCpfIsMaskedAndNoPhoneOrEmailEverShows() {
        String cpfTaker = "<toma><CPF>11144477735</CPF><xNome>Pessoa Exemplo</xNome><fone>81988887777</fone><email>pf@exemplo.test</email></toma>";
        NfsePdfView view = view(national("2026-12-10T10:00:00-03:00", "1", cpfTaker, "", VALUES));

        String text = allText(view);
        assertThat(text).contains("***.444.777-**").doesNotContain("11144477735", "111.444.777-35");
        assertThat(text).doesNotContain("81988887777", "81999990000", "exemplo.test");
    }

    @Test
    void showsTheIntermediaryAndTheComplementaryInfoWhenTheXmlHasThem() {
        String extra = "<infoCompl><xInfComp>Contrato 55</xInfComp></infoCompl>";
        String interm = "<interm><CNPJ>55666777000188</CNPJ><xNome>Intermediaria Exemplo SA</xNome></interm>";
        NfsePdfView view = view(national("2026-12-10T10:00:00-03:00", "3", TAKER_PJ + interm, extra, VALUES));

        assertThat(view.blocks()).extracting(NfsePdfView.Block::title).contains("Intermediário", "Informações complementares");
        assertThat(allText(view)).contains("Intermediaria Exemplo SA", "55.666.777/0001-88", "Contrato 55");
        assertThat(value(view, "Retenção do ISS")).isEqualTo("Retido (3)");
    }

    @Test
    void ctNp04ALongDescriptionIsCutAt20000WithTheNotice() {
        String xml = national("2026-12-10T10:00:00-03:00", "1", TAKER_PJ, "", VALUES)
                .replace("Desenvolvimento de sistemas", "x".repeat(25_000));
        NfsePdfView view = view(xml);

        NfsePdfView.Field description = view.blocks().stream().flatMap(b -> b.fields().stream())
                .filter(f -> f.label().equals("Descrição do serviço")).findFirst().orElseThrow();
        assertThat(description.longText()).isTrue();
        assertThat(description.value()).hasSize(20_000 + 1 + NfsePdfView.CUT_NOTICE.length()).endsWith(NfsePdfView.CUT_NOTICE);
    }

    private static final String ABRASF_XML = """
            <CompNfse xmlns="http://www.abrasf.org.br/nfse.xsd"><Nfse versao="2.02"><InfNfse Id="n1">
              <Numero>4567</Numero>%s<DataEmissao>2026-10-05T14:00:00</DataEmissao>
              <ValoresNfse><BaseCalculo>2000.00</BaseCalculo><Aliquota>0.05</Aliquota><ValorIss>40.00</ValorIss><ValorLiquidoNfse>1930.00</ValorLiquidoNfse></ValoresNfse>
              <PrestadorServico><IdentificacaoPrestador><CpfCnpj><Cnpj>55444333000122</Cnpj></CpfCnpj><InscricaoMunicipal>998</InscricaoMunicipal></IdentificacaoPrestador>
                <RazaoSocial>Consultoria Exemplo ME</RazaoSocial>
                <Endereco><Endereco>Rua A</Endereco><Numero>10</Numero><Bairro>Centro</Bairro><CodigoMunicipio>2611606</CodigoMunicipio><Uf>PE</Uf><Cep>50000000</Cep></Endereco>
                <Contato><Telefone>81977776666</Telefone><Email>consultoria@exemplo.test</Email></Contato></PrestadorServico>
              <OrgaoGerador><CodigoMunicipio>2611606</CodigoMunicipio><Uf>PE</Uf></OrgaoGerador>
              <DeclaracaoPrestacaoServico><InfDeclaracaoPrestacaoServico>
                <Competencia>2026-10-01</Competencia>
                <Servico><Valores><ValorServicos>2000.00</ValorServicos><ValorIr>30.00</ValorIr><ValorIss>40.00</ValorIss><Aliquota>0.05</Aliquota></Valores>
                  %s<ItemListaServico>17.01</ItemListaServico><Discriminacao>Assessoria contabil</Discriminacao>
                  <CodigoMunicipio>2611606</CodigoMunicipio><MunicipioIncidencia>2611606</MunicipioIncidencia></Servico>
                <TomadorServico><IdentificacaoTomador><CpfCnpj><Cnpj>11222333000181</Cnpj></CpfCnpj></IdentificacaoTomador>
                  <RazaoSocial>Tomador Exemplo Ltda</RazaoSocial>%s</TomadorServico>
              </InfDeclaracaoPrestacaoServico></DeclaracaoPrestacaoServico>
            </InfNfse></Nfse>%s</CompNfse>
            """;

    private static String abrasf(String verificationCode, String issRetido, String takerAddress, String cancellation) {
        return ABRASF_XML.formatted(verificationCode, issRetido, takerAddress, cancellation);
    }

    @Test
    void caNp02AbrasfShowsTheRateAsInTheXmlAndTheIssOfTheXml() {
        NfsePdfView view = view(abrasf("<CodigoVerificacao>ABC-123</CodigoVerificacao>", "<IssRetido>1</IssRetido>", "", ""));

        assertThat(view.layout()).isEqualTo("ABRASF");
        assertThat(view.title()).isEqualTo("NFS-e — documento auxiliar");
        assertThat(view.notice()).isEqualTo("Documento auxiliar gerado pelo Taxify — não substitui a NFS-e.");
        assertThat(value(view, "Alíquota (como no XML)")).isEqualTo("0,05");
        assertThat(value(view, "ISS")).isEqualTo("40,00");
        assertThat(value(view, "ISS retido")).isEqualTo("Sim");
        assertThat(value(view, "Código de verificação")).isEqualTo("ABC-123");
        assertThat(value(view, "Emissão")).isEqualTo("05/10/2026 14:00:00");
        assertThat(value(view, "Competência")).isEqualTo("10/2026");
        assertThat(allText(view)).contains("Rua A, 10, Centro, município IBGE 2611606/PE, 50000-000")
                .doesNotContain("81977776666", "exemplo.test");
        assertThat(view.canceled()).isFalse();
    }

    @Test
    void ctNp02AbrasfWithoutVerificationCodeOrTakerAddressLeavesThoseFieldsOut() {
        NfsePdfView view = view(abrasf("", "", "", ""));

        assertThat(labels(view)).doesNotContain("Código de verificação", "ISS retido");
        // the provider has an address, the taker has none: only one "Endereço" in the whole view
        assertThat(labels(view).stream().filter("Endereço"::equals)).hasSize(1);
        assertThat(view.blocks().stream().filter(b -> b.title().equals("Tomador")).findFirst().orElseThrow().fields())
                .extracting(NfsePdfView.Field::label).doesNotContain("Endereço");
    }

    @Test
    void ctNp03Abrasf1IssRetidoInsideValuesIsRead() {
        String xml = abrasf("", "", "", "").replace("<ValorIss>40.00</ValorIss><Aliquota>0.05</Aliquota></Valores>",
                "<ValorIss>40.00</ValorIss><IssRetido>1</IssRetido><Aliquota>0.05</Aliquota></Valores>");

        assertThat(value(view(xml), "ISS retido")).isEqualTo("Sim");
    }

    @Test
    void abrasfCancellationMarksTheView() {
        assertThat(view(abrasf("", "", "", "<NfseCancelamento/>")).canceled()).isTrue();
    }

    @Test
    void ctNp05CorruptedOrForeignXmlIsNotReadable() {
        assertThat(NfsePdfView.read(new byte[]{1, 2, 3, (byte) 0xff, 0x7f, 0x00, 0x42})).isEqualTo(Optional.empty());
        assertThat(NfsePdfView.read("<xml><outro/></xml>".getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(NfsePdfView.read("<!DOCTYPE a [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><a>&x;</a>".getBytes(StandardCharsets.UTF_8)))
                .isEmpty();
    }
}
