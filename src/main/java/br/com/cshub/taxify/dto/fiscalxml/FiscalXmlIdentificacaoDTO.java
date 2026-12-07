package br.com.cshub.taxify.dto.fiscalxml;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import java.time.LocalDateTime;

public record FiscalXmlIdentificacaoDTO(
        String codigoUf,
        String naturezaOperacao,
        String modelo,
        String serie,
        String numero,
        @StoredIn(StoredZone.SOURCE) LocalDateTime dataEmissao,
        @StoredIn(StoredZone.SOURCE) LocalDateTime dataSaidaEntrada,
        String tipoOperacao,
        String destinoOperacao,
        String codigoMunicipioFatoGerador,
        String tipoImpressao,
        String tipoEmissao,
        String digitoVerificador,
        String ambiente,
        String finalidadeEmissao,
        String consumidorFinal,
        String indicadorPresenca,
        String processoEmissao,
        String versaoProcessoEmissao
) {
}
