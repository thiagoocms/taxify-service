package br.com.cshub.taxify.dto.platformplan;

import br.com.cshub.taxify.enumerated.PlanFeatureKind;

/** An item of the closed list of limits and modules (CC-RN-01a), with its label in the request's language. */
public record PlanFeatureDTO(String code, String label, PlanFeatureKind kind) {
}
