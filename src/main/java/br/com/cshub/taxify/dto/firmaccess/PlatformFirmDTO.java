package br.com.cshub.taxify.dto.firmaccess;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import br.com.cshub.taxify.dto.platformplan.FirmPlanDTO;
import br.com.cshub.taxify.enumerated.PlanCycle;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Uma linha do console. Nunca traz nome, CNPJ ou dado fiscal das empresas clientes, nem colaboradores que não sejam
 * ADMIN (F1-RN-15).
 *
 * @param currentPlan o plano vinculado agora (VP-RN-16, coluna "Plano"); nulo = "Sem plano"
 * @param plan        só na resposta do {@code release} com plano: o {@code GET …/plan} do escritório
 */
public record PlatformFirmDTO(String id, String name, String documentNumber, @StoredIn(StoredZone.UTC) LocalDateTime createdDate, String status,
                      boolean exempt, boolean readOnly, String reason, LocalDate trialEndsOn, LocalDate accessUntil,
                      LocalDate blockedSince, boolean migrated, boolean reviewed, @StoredIn(StoredZone.RECIFE) LocalDateTime reviewedAt,
                      String reviewedBy, long companiesInUse, long companiesInactive, long usersInUse,
                      String contactPhone, String billingEmail, List<FirmAdminContactDTO> admins,
                      CurrentPlan currentPlan, @JsonInclude(JsonInclude.Include.NON_NULL) FirmPlanDTO plan) {

    /** @param overLimit the usage is strictly above one of the plan's limits (VP-RN-10, "Acima do limite") */
    public record CurrentPlan(String planName, int versionNumber, PlanCycle cycle, boolean overLimit) {
    }

    /** The same row with the firm's plan (the release with a plan). */
    public PlatformFirmDTO withPlan(FirmPlanDTO firmPlan) {
        return new PlatformFirmDTO(id, name, documentNumber, createdDate, status, exempt, readOnly, reason, trialEndsOn,
                accessUntil, blockedSince, migrated, reviewed, reviewedAt, reviewedBy, companiesInUse, companiesInactive,
                usersInUse, contactPhone, billingEmail, admins, currentPlan, firmPlan);
    }
}
