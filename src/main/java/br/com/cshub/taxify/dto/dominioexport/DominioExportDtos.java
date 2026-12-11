package br.com.cshub.taxify.dto.dominioexport;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import br.com.cshub.taxify.domain.dominioexport.AccumulatorScope;
import br.com.cshub.taxify.dto.fiscalxml.XmlSearchFilterDTO;
import br.com.cshub.taxify.enumerated.FiscalDirection;
import br.com.cshub.taxify.enumerated.ReviewStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** The bodies and answers of {@code /dominio-exports} (spec 2026-12-07, section 6). */
public final class DominioExportDtos {

    private DominioExportDtos() {
    }

    /**
     * The body of the preview and of the export: the filter of the NF-e list plus {@code includeDivergent} (DOM-RN-02).
     * The list's {@code direction}, {@code documentTypes} and {@code pagination} are not read - the export forces the
     * entries of NF-e and takes the whole list.
     */
    public record Filter(
            @NotBlank String companyId,
            LocalDate dataEmissaoInicio,
            LocalDate dataEmissaoFim,
            String numero,
            String participant,
            ReviewStatus reviewStatus,
            String origem,
            String fonte,
            Boolean divergencia,
            List<String> cfops,
            Boolean includeDivergent
    ) {

        public boolean includesDivergent() {
            return Boolean.TRUE.equals(includeDivergent);
        }

        /** The list's own body, forcing {@code direction = ENTRY} and {@code documentTypes = [NFE]} (DOM-RN-02). */
        public XmlSearchFilterDTO toListFilter() {
            return new XmlSearchFilterDTO(companyId, dataEmissaoInicio, dataEmissaoFim, numero, FiscalDirection.INBOUND,
                    participant, reviewStatus, null, origem, fonte, null, divergencia, cfops, List.of("NFE"));
        }
    }

    /** {@code GET /settings}: with the key off only {@code enabled = false} is sent. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Settings(boolean enabled, Integer maxDocuments, Boolean accumulatorRequired, List<String> formats,
                           String defaultFormat, Boolean txtAvailable, Boolean xmlMirrorAvailable) {

        public static Settings off() {
            return new Settings(false, null, null, null, null, null, null);
        }
    }

    public record ExcludedReason(String reason, long notes) {
    }

    public record CfopLine(String cfop, long notes, long items, String productsAmount, String accumulatorCode,
                           AccumulatorScope accumulatorScope) {
    }

    public record ProductWithoutRule(String productCode, String description, String supplierDocument, String supplierCfop,
                                     long occurrences) {
    }

    public record ProductWithInvalidRule(String productCode, String ruleId, String ruleCfop, long occurrences) {
    }

    public record Warning(String code, long notes) {
    }

    /** {@code POST /preview} (DOM-RN-19). */
    public record Preview(String companyId, LocalDate periodStart, LocalDate periodEnd, long notesInFilter, long exportableNotes,
                          long exportableItems, List<ExcludedReason> excludedByReason, List<CfopLine> cfops,
                          List<ProductWithoutRule> productsWithoutRule, long productsWithoutRuleTotal,
                          List<ProductWithInvalidRule> productsWithInvalidRule, List<Warning> warnings, int limit) {
    }

    /** One line of {@code GET /dominio-exports}. */
    public record History(String id, @StoredIn(StoredZone.UTC) LocalDateTime createdDate, String userName,
                          LocalDate periodStart, LocalDate periodEnd, int exportedNotes, int exportedItems, int excludedNotes,
                          String fileSha256, String format, Integer mirroredNotes, Integer mirroredItems) {
    }

    /** One mapping of {@code /accumulators}; {@code effective} is the one that applies to the asked company. */
    public record Accumulator(String id, String companyId, AccumulatorScope scope, String entryCfop, String accumulatorCode,
                              boolean effective) {
    }

    /** {@code POST /accumulators}: {@code companyId} null = the firm's mapping. */
    public record AccumulatorCreate(String companyId, String entryCfop, String accumulatorCode) {
    }

    /** {@code PUT /accumulators/{id}}. */
    public record AccumulatorUpdate(String accumulatorCode) {
    }

    /**
     * The body of {@code POST /xml/preview} and {@code POST /xml} (spec 2026-12-10, 6.2/6.3): the filter of {@link Filter}
     * plus the page of the items list (the export ignores {@code page} and {@code size}).
     */
    public record XmlRequest(
            @NotBlank String companyId,
            LocalDate dataEmissaoInicio,
            LocalDate dataEmissaoFim,
            String numero,
            String participant,
            ReviewStatus reviewStatus,
            String origem,
            String fonte,
            Boolean divergencia,
            List<String> cfops,
            Boolean includeDivergent,
            Integer page,
            Integer size
    ) {

        public Filter toFilter() {
            return new Filter(companyId, dataEmissaoInicio, dataEmissaoFim, numero, participant, reviewStatus, origem, fonte,
                    divergencia, cfops, includeDivergent);
        }
    }

    public record XmlWarning(String code, long notes, long items) {
    }

    public record MirrorSummaryLine(String supplierCfop, String rectifiedCfop, String mirrorCfop, boolean sameAsSupplier, boolean operationChanged,
                                    long notes, long items) {
    }

    /** One rectified item; {@code status} is ESPELHO, CFOP_RETIFICADO_SAIDA or CFOP_RETIFICADO_INVALIDO (then no mirror). */
    public record MirrorItemLine(String documentId, String number, String series, LocalDate issueDate, String accessKey,
                                 String supplierDocument, String supplierName, Integer itemNumber, String productCode,
                                 String description, String supplierCfop, String rectifiedCfop, String mirrorCfop,
                                 boolean sameAsSupplier, boolean operationChanged, String status) {
    }

    public record MirrorItemsPage(List<MirrorItemLine> content, int page, int size, long totalElements) {
    }

    /** {@code POST /xml/preview}. */
    public record XmlPreview(String companyId, LocalDate periodStart, LocalDate periodEnd, long notesInFilter, long exportableNotes,
                             Map<String, Long> byVersion, long mirroredItems, List<ExcludedReason> excludedByReason,
                             List<XmlWarning> warnings, List<MirrorSummaryLine> mirrorSummary, MirrorItemsPage items, int limit) {
    }
}
