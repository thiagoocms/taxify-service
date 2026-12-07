package br.com.cshub.taxify.dto.contaazul;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import java.time.LocalDateTime;

/**
 * @param configured the Taxify app credentials (conta-azul.*) are set on the server
 * @param connected  this firm has authorized Taxify in its Conta Azul account
 */
public record ContaAzulConnectionStatusDTO(boolean configured, boolean connected, @StoredIn(StoredZone.UTC) LocalDateTime connectedAt) {
}
