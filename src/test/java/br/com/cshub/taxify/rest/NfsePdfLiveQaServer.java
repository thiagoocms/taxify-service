package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.integration.sieg.FiscalXmlFileStorage;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * QA helper (not a regression test): seeds fictitious NFS-e (national, ABRASF, canceled, taken) in a LOCAL MySQL and keeps the
 * real HTTP server up on port 5077 (schedulers off) so the front can be exercised in a browser; stops when the file named by
 * -Dqa.stopFile appears. Runs only with -Dqa.live=true. Writes the login into -Dqa.infoFile.
 */
@TaxifySpringBootTest(webEnvironment = WebEnvironment.DEFINED_PORT)
@TestPropertySource(properties = {"server.port=5077"})
class NfsePdfLiveQaServer {

    private static final String KEY = "26116062112233300018100000000000012345678901234567";
    private static final String COMPANY_CNPJ = "11222333000181";

    private static final String NATIONAL_FULL = """
            <NFSe xmlns="http://www.sped.fazenda.gov.br/nfse"><infNFSe Id="NFS%s">
              <nNFSe>101</nNFSe><cLocIncid>2611606</cLocIncid>
              <emit><CNPJ>11222333000181</CNPJ><xNome>Empresa Exemplo Servicos Ltda</xNome><IM>SENTINELAIM</IM></emit>
              <valores><vBC>10000.00</vBC><pAliqAplic>5.00</pAliqAplic><vISSQN>500.00</vISSQN><vLiq>9000.00</vLiq></valores>
              <DPS><infDPS Id="D1"><nDPS>7777</nDPS><serie>SENTINELASERIE</serie><dhEmi>2027-01-01T00:30:00-02:00</dhEmi><dCompet>2026-12-01</dCompet><cLocEmi>2611606</cLocEmi>
                <toma><CPF>11144477735</CPF><xNome>Pessoa Exemplo</xNome><fone>81988887777</fone><email>pf@exemplo.test</email></toma>
                <interm><CNPJ>55444333000122</CNPJ><xNome>SENTINELAINTERM</xNome></interm>
                <serv><cServ><cTribNac>010101</cTribNac><cTribMun>001</cTribMun><xDescServ>Servico de teste</xDescServ></cServ><infoCompl><xInfComp>SENTINELACOMPL</xInfComp></infoCompl></serv>
                <valores><vServPrest><vServ>10000.00</vServ></vServPrest><vDedRed><vDR>0.50</vDR></vDedRed>
                  <trib><tribMun><tpRetISSQN>2</tpRetISSQN></tribMun>
                  <tribFed><vRetIRRF>150.00</vRetIRRF><vRetCSLL>100.00</vRetCSLL><vRetCP>330.00</vRetCP>
                    <piscofins><vPis>65.00</vPis><vCofins>300.00</vCofins><tpRetPisCofins>1</tpRetPisCofins></piscofins></tribFed></trib></valores>
              </infDPS></DPS></infNFSe></NFSe>
            """.formatted(KEY);
    private static final String NATIONAL_MIN = """
            <NFSe xmlns="http://www.sped.fazenda.gov.br/nfse"><infNFSe Id="NFS%s"><nNFSe>55</nNFSe>
              <emit><CNPJ>11222333000181</CNPJ><xNome>Empresa Exemplo Servicos Ltda</xNome></emit>
              <DPS><infDPS Id="D1"><cLocEmi>2611606</cLocEmi></infDPS></DPS></infNFSe></NFSe>
            """.formatted(KEY);
    private static final String ABRASF_V1 = """
            <?xml version="1.0" encoding="ISO-8859-1"?>
            <CompNfse xmlns="http://www.abrasf.org.br/nfse.xsd"><Nfse><InfNfse>
              <Numero>4567</Numero><CodigoVerificacao>ABC123</CodigoVerificacao><DataEmissao>2026-10-05T14:00:00</DataEmissao>
              <Servico><Valores><ValorServicos>2000.00</ValorServicos><IssRetido>1</IssRetido><ValorIssRetido>40.00</ValorIssRetido>
                <ValorIss>40.00</ValorIss><Aliquota>0.05</Aliquota><BaseCalculo>2000.00</BaseCalculo></Valores>
                <Discriminacao>Assessoria técnica à ação</Discriminacao></Servico>
              <PrestadorServico><RazaoSocial>Consultoria Exemplo ME</RazaoSocial><IdentificacaoPrestador><Cnpj>55444333000122</Cnpj></IdentificacaoPrestador></PrestadorServico>
              <TomadorServico><RazaoSocial>Tomador Exemplo PF</RazaoSocial><IdentificacaoTomador><CpfCnpj><Cpf>11144477735</Cpf></CpfCnpj></IdentificacaoTomador>
                <Contato><Telefone>81977776666</Telefone><Email>tomador@exemplo.test</Email></Contato></TomadorServico>
            </InfNfse></Nfse></CompNfse>
            """;
    private static final String ABRASF_V2 = """
            <CompNfse xmlns="http://www.abrasf.org.br/nfse.xsd"><Nfse versao="2.02"><InfNfse Id="n1">
              <Numero>88</Numero><DataEmissao>2026-12-02T10:00:00</DataEmissao>
              <ValoresNfse><BaseCalculo>100.00</BaseCalculo><Aliquota>5.00</Aliquota><ValorIss>5.00</ValorIss></ValoresNfse>
              <PrestadorServico><RazaoSocial>Consultoria Exemplo ME</RazaoSocial><Cnpj>55444333000122</Cnpj></PrestadorServico>
              <Servico><Valores><ValorServicos>100.00</ValorServicos></Valores><Discriminacao>Servico simples</Discriminacao></Servico>
              <TomadorServico><RazaoSocial>Tomador Exemplo Ltda</RazaoSocial></TomadorServico>
            </InfNfse></Nfse></CompNfse>
            """;

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 30, 9, 0);

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private FiscalXmlFileStorage storage;
    private int serial;

    @Test
    void serve() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Boolean.getBoolean("qa.live"));
        ReformItSupport it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "qanl");
        it.assumeLocalDatabase();
        String firm = it.firm("Escritorio Live Exemplo", "ACTIVE");
        String planId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO plans (id, deleted, created_date, created_by, name, accounting_firm_id) VALUES (?, 0, ?, 'it', 'Plano QA', ?)",
                planId, Timestamp.valueOf(NOW), firm);
        jdbc.update("INSERT INTO plan_services (plan_id, service) VALUES (?, 'FISCAL_XML_IMPORT')", planId);
        it.user(firm, "admin", "ADMIN", null);
        String company = it.company(firm, "Empresa Exemplo Servicos Ltda", COMPANY_CNPJ, null);
        jdbc.update("INSERT INTO subscriptions (id, deleted, created_date, created_by, start_date, end_date, company_id, plan_id)"
                + " VALUES (?, 0, ?, 'it', ?, ?, ?, ?)", UUID.randomUUID().toString(), Timestamp.valueOf(NOW),
                LocalDate.now().minusDays(30), LocalDate.now().plusDays(30), company, planId);
        LocalDate base = LocalDate.now();
        LocalDateTime d = base.minusDays(3).atTime(10, 0);
        note(company, "101", "ISSUER", "AUTHORIZED", d, "10000.00", "500.00", false, "150.00", "65.00", "300.00", true, "100.00", null, "NATIONAL", NATIONAL_FULL);
        note(company, "4567", "ISSUER", "AUTHORIZED", d.plusDays(1), "2000.00", "40.00", true, null, null, null, false, null, null, "ABRASF", ABRASF_V1);
        note(company, "103", "ISSUER", "CANCELED", d.plusDays(2), "5000.00", "250.00", false, null, null, null, false, null, null, "NATIONAL", NATIONAL_FULL);
        note(company, "9001", "TAKER", "AUTHORIZED", d.plusDays(1), "3000.00", "90.00", true, null, "19.50", "90.00", false, null, "330.00", "NATIONAL", NATIONAL_FULL);
        Files.writeString(Path.of(System.getProperty("qa.infoFile")), "login=" + it.login("admin") + "\npassword=" + ReformItSupport.PASSWORD
                + "\ncompany=" + company + "\n");
        Path stop = Path.of(System.getProperty("qa.stopFile"));
        for (int i = 0; i < 7200 && !Files.exists(stop); i++) {
            Thread.sleep(500);
        }
        jdbc.update("DELETE FROM fiscal_documents WHERE company_id = ?", company);
        jdbc.update("DELETE FROM subscriptions WHERE plan_id = ?", planId);
        jdbc.update("DELETE FROM plan_services WHERE plan_id = ?", planId);
        jdbc.update("DELETE FROM plans WHERE id = ?", planId);
        it.removeAll();
    }

    private String note(String company, String number, String role, String status, LocalDateTime issuedAt, String service, String iss,
                        boolean issWithheld, String irrf, String pis, String cofins, boolean pisCofinsWithheld, String csll,
                        String inss, String layout, String xml) {
        String id = UUID.randomUUID().toString();
        Charset charset = xml.contains("ISO-8859-1") ? StandardCharsets.ISO_8859_1 : StandardCharsets.UTF_8;
        String path = storage.store(UUID.fromString(company), "nfse-" + (serial++) + "-qa", xml.getBytes(charset));
        boolean taker = "TAKER".equals(role);
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                        + " access_key, number, xml_file_path, direction, status, issue_date, company_role, metadata_version, issuer_document,"
                        + " issuer_document_type, issuer_name, recipient_document, recipient_document_type, recipient_name, total_amount,"
                        + " nfse_competence, nfse_layout, nfse_incidence_city_code, iss_amount, iss_withheld, withheld_iss_amount,"
                        + " withheld_irrf_amount, pis_amount, cofins_amount, nfse_pis_cofins_withheld, withheld_csll_amount, withheld_inss_amount)"
                        + " VALUES (?, 0, ?, 'qa', 'NFSE', 'SIEG', ?, ?, ?, ?, ?, ?, ?, ?, 6, ?, 'CNPJ', ?, ?, ?, ?, ?, ?, ?, '2611606', ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, Timestamp.valueOf(NOW), company, "QANFSE-" + id, number, path,
                taker ? "INBOUND" : ("ISSUER".equals(role) ? "OUTBOUND" : null), status, Timestamp.valueOf(issuedAt), role,
                taker ? "33444555000181" : COMPANY_CNPJ, taker ? "Prestador Exemplo Ltda" : "Empresa Exemplo Servicos Ltda",
                taker ? COMPANY_CNPJ : "11144477735", taker ? "CNPJ" : "CPF", taker ? "Empresa Exemplo Servicos Ltda" : "Tomador Exemplo",
                new BigDecimal(service), Date.valueOf(issuedAt.toLocalDate()), layout, new BigDecimal(iss), issWithheld,
                issWithheld ? new BigDecimal(iss) : null, irrf == null ? null : new BigDecimal(irrf), pis == null ? null : new BigDecimal(pis),
                cofins == null ? null : new BigDecimal(cofins), pisCofinsWithheld, csll == null ? null : new BigDecimal(csll),
                inss == null ? null : new BigDecimal(inss));
        return id;
    }
}
