package br.com.cshub.taxify.domain.dominioexport;

import java.time.LocalDateTime;

/**
 * The outcome of {@link EntryCfopResolver} for one item, with its calculation memory (DOM-RN-10): the CFOP of the
 * supplier's XML, the destination, the rule that decided and the entry CFOP. {@code failure} is null when the item
 * resolved; otherwise {@code entryCfop} is null and the rule fields show what was found (for the preview).
 *
 * @param failure SEM_REGRA, REGRA_INVALIDA or SEM_IDDEST
 */
public record CfopResolution(ExclusionReason failure, String entryCfop, RuleType ruleType, String ruleId, String ruleCfop,
                             LocalDateTime ruleModifiedAt, String supplierCfop, String idDest) {

    public boolean resolved() {
        return failure == null;
    }

    static CfopResolution resolved(String entryCfop, RuleType type, String ruleId, String ruleCfop, LocalDateTime modifiedAt,
                                   String supplierCfop, String idDest) {
        return new CfopResolution(null, entryCfop, type, ruleId, ruleCfop, modifiedAt, supplierCfop, idDest);
    }

    static CfopResolution failed(ExclusionReason reason, RuleType type, String ruleId, String ruleCfop, LocalDateTime modifiedAt,
                                 String supplierCfop, String idDest) {
        return new CfopResolution(reason, null, type, ruleId, ruleCfop, modifiedAt, supplierCfop, idDest);
    }
}
