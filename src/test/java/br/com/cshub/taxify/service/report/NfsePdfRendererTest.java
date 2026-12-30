package br.com.cshub.taxify.service.report;

import br.com.cshub.taxify.integration.nfse.NfsePdfView;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** The drawn PDF of one NFS-e: notice on every page, CANCELADA on every page, long text over several pages, no "DANFSe". */
class NfsePdfRendererTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 30, 9, 5);

    private static final String NATIONAL = """
            <NFSe xmlns="http://www.sped.fazenda.gov.br/nfse"><infNFSe Id="NFS26116062112233300018100000000000012345678901234567">
              <nNFSe>123</nNFSe><cLocIncid>2611606</cLocIncid>
              <emit><CNPJ>11222333000181</CNPJ><xNome>Prestadora Exemplo Ltda</xNome></emit>
              <valores><vBC>1000.00</vBC><vISSQN>100.00</vISSQN><vLiq>900.00</vLiq></valores>
              <DPS><infDPS Id="D1"><dhEmi>2026-12-31T22:30:00-04:00</dhEmi><dCompet>2026-12-01</dCompet><cLocEmi>2611606</cLocEmi>
                <toma><CPF>11144477735</CPF><xNome>Pessoa Exemplo</xNome></toma>
                <serv><cServ><cTribNac>010101</cTribNac><xDescServ>%s</xDescServ></cServ></serv>
                <valores><vServPrest><vServ>1000.00</vServ></vServPrest><trib><tribMun><tpRetISSQN>2</tpRetISSQN></tribMun></trib></valores>
              </infDPS></DPS></infNFSe></NFSe>
            """;

    private static NfsePdfView view(String description) {
        return NfsePdfView.read(NATIONAL.formatted(description).getBytes(StandardCharsets.UTF_8)).orElseThrow();
    }

    private static String page(byte[] pdf, int number) throws IOException {
        return new PdfTextExtractor(new PdfReader(pdf)).getTextFromPage(number);
    }

    @Test
    void theNationalPdfCarriesTheNoticeTheFieldsAndNeverTheWordDanfse() throws IOException {
        byte[] pdf = NfsePdfRenderer.render(view("Servico de teste"), NOW);

        String text = page(pdf, 1);
        assertThat(text).contains("NFS-e — visualização (padrão nacional)", "Não substitui a NFS-e", "Retido (2)", "***.444.777-**",
                "31/12/2026 23:30:00", "1.000,00", "Gerado em 30/12/2026 09:05 (horário de Recife)", "Página 1");
        assertThat(text).doesNotContainIgnoringCase("danfse").doesNotContain("CANCELADA");
    }

    @Test
    void aCanceledNoteHasTheMarkOnEveryPageAndALongTextRunsOverPagesWithTheNoticeOnEach() throws IOException {
        byte[] pdf = NfsePdfRenderer.render(view("palavra ".repeat(6_000)).withCanceled(true), NOW);

        int pages = NfsePdfRenderer.pageCount(pdf);
        assertThat(pages).isGreaterThan(2);
        for (int p = 1; p <= pages; p++) {
            assertThat(page(pdf, p)).as("page " + p).contains("CANCELADA").contains("Não substitui a NFS-e").contains("Página " + p);
        }
    }
}
