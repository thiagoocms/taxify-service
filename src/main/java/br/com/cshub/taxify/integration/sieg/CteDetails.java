package br.com.cshub.taxify.integration.sieg;

import java.math.BigDecimal;
import java.util.List;

/**
 * The rest of a CT-e the full parser reads (B-NSU-06, CX-RN-32 to 34), as it is in the XML (no rounding): {@code ide}
 * (type, service, modal, CFOP, nature, number, series and the route {@code cMunIni}/{@code UFIni} to
 * {@code cMunFim}/{@code UFFim}), {@code vPrest/vTPrest} and {@code vRec}, {@code infCarga/vCarga}, the ICMS group of
 * {@code imp/ICMS} and the keys of {@code infDoc/infNFe/chave}. Only shown: no fiscal routine reads a CT-e (CX-RN-40).
 */
public record CteDetails(
        String cteType,
        String serviceType,
        String modal,
        String cfop,
        String operationNature,
        String number,
        String series,
        String originCityCode,
        String originUf,
        String destinationCityCode,
        String destinationUf,
        BigDecimal serviceTotal,
        BigDecimal amountReceivable,
        BigDecimal cargoValue,
        Icms icms,
        List<String> carriedKeys
) {

    public CteDetails {
        carriedKeys = carriedKeys == null ? List.of() : List.copyOf(carriedKeys);
    }

    /**
     * The ICMS group tag (ICMS00, ICMS20, ICMS45, ICMS60, ICMS90, ICMSOutraUF, ICMSSN) with its CST and the base, rate and
     * value it carries: {@code vBC}/{@code pICMS}/{@code vICMS}; in ICMS60, the retained ones ({@code vBCSTRet},
     * {@code pICMSSTRet}, {@code vICMSSTRet}); in ICMSOutraUF, the {@code *OutraUF} ones.
     */
    public record Icms(String group, String cst, BigDecimal base, BigDecimal rate, BigDecimal amount) {
    }
}
