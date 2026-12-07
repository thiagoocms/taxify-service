package br.com.cshub.taxify.dto.company;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import java.time.LocalDateTime;

/**
 * How the company's NFS-e capture from the Ambiente Nacional is going.
 *
 * @param inPlan today's plan has the fiscal XML import with the national NFS-e integration
 */
public record NfseAdnStatusDTO(
        boolean inPlan,
        @StoredIn(StoredZone.UTC) LocalDateTime lastRunAt,
        String lastStatus,
        String lastDetail,
        Integer lastNewNotes,
        @StoredIn(StoredZone.UTC) LocalDateTime nextQueryAt,
        Long ultNsu
) {
}
