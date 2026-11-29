package br.com.cshub.taxify.dto.taxifybilling;

import java.util.List;

/**
 * {@code GET /billing-taxify/plans} and {@code GET /platform/plans/preview} (CC-RN-03): the usage the quotes were made
 * for and the plan cards in the showcase order. An empty list is the "Planos em definição" of CT-01.
 */
public record PlanShowcaseDTO(Usage usage, List<PlanCardDTO> plans) {

    /** @param companiesInUse the count of the quotes (the simulated one with {@code companies}) */
    public record Usage(long companiesInUse, long usersInUse) {
    }
}
