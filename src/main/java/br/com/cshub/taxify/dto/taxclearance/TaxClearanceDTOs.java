package br.com.cshub.taxify.dto.taxclearance;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** Certidão SEFAZ-PE (M5): what the carteira and the company's page show. */
public final class TaxClearanceDTOs {

    private TaxClearanceDTOs() {
    }

    /** One certidão, as read from its PDF. {@code status}: VALIDA, A_VENCER or VENCIDA. */
    public record TaxClearance(UUID id, String uf, String tipo, String tipoLabel, String numero, String situacao,
                           String situacaoLabel, LocalDate emitidaEm, LocalDate validaAte, String status, long diasRestantes,
                           String origem, String fileName, @StoredIn(StoredZone.UTC) LocalDateTime importedAt, String importedBy, boolean hasPdf) {
    }

    /** The carteira's column for one company: {@code status} SEM_CERTIDAO when there is none yet. */
    public record Summary(UUID companyId, String status, String situacao, String situacaoLabel, LocalDate validaAte,
                          UUID certidaoId, boolean hasPdf) {
    }

    /** The last issue attempt (scheduled or by the button). */
    public record LastRun(@StoredIn(StoredZone.UTC) LocalDateTime at, String status, String detail) {
    }

    /**
     * The company's section: whether the certidão applies ({@code motivo} when it doesn't), the newest one, the older
     * ones and the last attempt - with the e-Fisco page where a person issues it.
     */
    public record CompanyTaxClearance(boolean aplicavel, String motivo, TaxClearance atual, List<TaxClearance> historico,
                                  LastRun ultimaTentativa, String paginaEmissao) {
    }

    /** "Emitir agora": {@code status} OK (issued and kept) or ERRO, with why (captcha...). */
    public record IssueResult(String status, String detail, String paginaEmissao, CompanyTaxClearance certidao) {
    }
}
