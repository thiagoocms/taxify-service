package br.com.cshub.taxify.dto.fronteira;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import br.com.cshub.taxify.enumerated.FronteiraAdjustmentAction;
import br.com.cshub.taxify.enumerated.FronteiraAdjustmentLevel;
import br.com.cshub.taxify.enumerated.FronteiraAdjustmentMode;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/** Fronteira PE, "Ajustar ICMS": the ICMS of a note or item set by hand, with the reason (spec 2026-12-30). */
public final class FronteiraAdjustmentDTOs {

    public static final String SEAL_ADJUSTED = "Ajustado manualmente";
    public static final String SEAL_ZEROED = "Zerado manualmente";

    private FronteiraAdjustmentDTOs() {
    }

    /**
     * What the screen sends: {@code numeroItem} null = the whole note; {@code versao} null = create, a number = change the
     * active adjustment of the same target.
     */
    public record AdjustmentInput(String companyId, String periodo, String documentId, Integer numeroItem, FronteiraAdjustmentMode modo,
                                  BigDecimal valor, String motivo, Long versao) {
    }

    /**
     * An active adjustment. {@code valorCalculadoNoAjuste} is Taxify's calculation when it was saved; {@code valorCalculadoAtual}
     * the one of now (null when the target is left without a rule); {@code calculoMudou} when they differ (AJ-RN-14).
     */
    public record Adjustment(UUID id, long versao, FronteiraAdjustmentLevel nivel, Integer numeroItem, FronteiraAdjustmentMode modo,
                             BigDecimal valorAjustado, BigDecimal valorCalculadoNoAjuste, BigDecimal valorCalculadoAtual,
                             boolean calculoMudou, String selo, String motivo,
                             String criadoPor, @StoredIn(StoredZone.UTC) LocalDateTime criadoEm,
                             String ajustadoPor, @StoredIn(StoredZone.UTC) LocalDateTime ajustadoEm) {
    }

    /** One row of the trail (AJ-RN-17). */
    public record AdjustmentEvent(UUID id, UUID ajusteId, FronteiraAdjustmentAction acao, FronteiraAdjustmentLevel nivel,
                                  Integer numeroItem, FronteiraAdjustmentMode modo, BigDecimal valorCalculado, BigDecimal valorAjustado,
                                  BigDecimal valorAjustadoAnterior, String motivo, String usuarioNome,
                                  @StoredIn(StoredZone.UTC) LocalDateTime em) {
    }

    /** AJ-RN-22: the adjusted notes of the month, Taxify's calculation against the adjusted one. */
    public record AdjustmentTotals(int notas, int itens, BigDecimal icmsCalculadoOriginal, BigDecimal icmsAjustado,
                                   BigDecimal diferenca, int calculoMudou) {

        public static final AdjustmentTotals ZERO = new AdjustmentTotals(0, 0, new BigDecimal("0.00"), new BigDecimal("0.00"), new BigDecimal("0.00"), 0);
    }

    /** The lines of the extract and the entries without a charge, apart. */
    public record AdjustmentSummary(AdjustmentTotals linhas, AdjustmentTotals semCobranca) {

        public static final AdjustmentSummary EMPTY = new AdjustmentSummary(AdjustmentTotals.ZERO, AdjustmentTotals.ZERO);
    }
}
