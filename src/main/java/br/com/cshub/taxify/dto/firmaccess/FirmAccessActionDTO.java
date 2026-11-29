package br.com.cshub.taxify.dto.firmaccess;

import br.com.cshub.taxify.dto.platformplan.PlanAssignmentRequestDTO;

import java.time.LocalDate;

/**
 * Corpo das ações {@code POST /platform/firms/{id}/access/{acao}}.
 *
 * @param trialEndsOn extend-trial (obrigatória, >= hoje) e convert-to-trial (opcional; padrão hoje + TAXIFY_TRIAL_DAYS − 1)
 * @param accessUntil release (opcional; nulo = sem fim; >= hoje)
 * @param reason      motivo (obrigatório no suspend; opcional nas demais), gravado no evento
 * @param plan        release (opcional, VP-RN-02): libera e vincula o plano na mesma transação; inválido = nada gravado
 */
public record FirmAccessActionDTO(LocalDate trialEndsOn, LocalDate accessUntil, String reason, PlanAssignmentRequestDTO plan) {
}
