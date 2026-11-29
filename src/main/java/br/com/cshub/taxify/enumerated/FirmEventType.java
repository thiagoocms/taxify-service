package br.com.cshub.taxify.enumerated;

/** Eventos da trilha da assinatura do escritório (F1-RN-18). */
public enum FirmEventType {
    SIGNUP,
    EMAIL_VERIFIED,
    TRIAL_STARTED,
    TRIAL_EXTENDED,
    CONVERTED_TO_TRIAL,
    RELEASED,
    REVIEWED,
    SUSPENDED,
    REACTIVATED,
    BLOCKED,
    CANCELED,
    /** CNPJ, e-mail financeiro ou telefone do escritório preenchidos pelo admin da plataforma (F1-RN-13). */
    CONTACT_UPDATED,
    /** Recuperação dos meses bloqueados agendada na reativação. */
    RECOVERY_SCHEDULED,
    /** Recuperação dos meses bloqueados concluída (os meses e as fontes no "depois"). */
    RECOVERY_DONE,
    /** Cadastro não verificado apagado pelo expurgo (F1-RN-03) - sem dado pessoal. */
    UNVERIFIED_PURGED,
    /** O ADMIN pediu a contratação do Taxify com o checkout desligado (spec 2026-11-29, CC-RN-04). */
    CONTACT_REQUESTED,
    /** The first plan assigned to the firm (spec 2026-11-29-vinculo-escritorio-plano, VP-RN-18). */
    PLAN_ASSIGNED,
    /** The firm's plan replaced by another plan, version, tier or cycle (VP-RN-07). */
    PLAN_CHANGED,
    /** The firm's plan ended by the platform, the conversion to trial or the cancellation (VP-RN-08). */
    PLAN_ENDED
}
