package br.com.cshub.taxify.dto.fiscalxml;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import java.time.LocalDateTime;
import java.util.List;

public record FiscalXmlItemDTO(
        String accessKey,
        String documentType,
        String issuerCnpj,
        String recipientCnpj,
        @StoredIn(StoredZone.SOURCE) LocalDateTime issueDate,
        FiscalXmlIdentificacaoDTO identificacao,
        FiscalXmlEmitenteDTO emitente,
        FiscalXmlDestinatarioDTO destinatario,
        FiscalXmlTotaisDTO totais,
        List<FiscalXmlProdutoDTO> produtos,
        String xmlContent
) {
}
