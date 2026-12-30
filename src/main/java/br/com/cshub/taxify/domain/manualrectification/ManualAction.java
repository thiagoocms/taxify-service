package br.com.cshub.taxify.domain.manualrectification;

/** MR-RN-31: what one operation did to one field. */
public enum ManualAction {
    CORRIGIDO, ALTERADO, DESFEITO, CONFLITO_MANTIDO, CONFLITO_REGRA
}
