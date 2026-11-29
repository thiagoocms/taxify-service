package br.com.cshub.taxify.integration.sefaz;

import br.com.cshub.taxify.domain.capture.cte.CteNsu;

import java.util.List;

/**
 * One answer of CTeDistribuicaoDFe ({@code retDistDFeInt}, PL_CTeDistDFe_100). cStat 137 = no document found, 138 =
 * documents found, 656 = consumo indevido (NT 2015.002 v1.05, 2.5, 2.11 and 3). {@code xMotivo} is never read: no text
 * of SEFAZ goes to the database, the log or the screen (CTD-RN-08, 24).
 *
 * @param cStat  the status code, only digits (null when the answer has none)
 * @param ultNsu the last NSU searched (null when absent or not an NSU)
 * @param maxNsu the largest NSU of the CNPJ in the Ambiente Nacional (null when absent or not an NSU)
 */
public record SefazCteDistResponse(String cStat, CteNsu ultNsu, CteNsu maxNsu, List<Document> documents) {

    public static final String NOTHING_FOUND = "137";
    public static final String FOUND = "138";
    public static final String CONSUMO_INDEVIDO = "656";

    public SefazCteDistResponse {
        documents = documents == null ? List.of() : List.copyOf(documents);
    }

    /**
     * One {@code docZip}, unzipped in memory. {@code xml} null = the content did not decode (bad base64 or gzip): counted
     * as a read failure, never kept.
     */
    public record Document(String nsu, String schema, byte[] xml) {
    }

    /** NT 2015.002 v1.05, 2.5: nothing found, or {@code ultNSU = maxNSU} - wait at least an hour. */
    public boolean caughtUp() {
        return NOTHING_FOUND.equals(cStat) || (ultNsu != null && ultNsu.equals(maxNsu));
    }
}
