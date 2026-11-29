package br.com.cshub.taxify.dto.taxifybilling;

import br.com.cshub.taxify.enumerated.PlanCycle;

import java.time.OffsetDateTime;
import java.util.UUID;

/** {@code POST /billing-taxify/contact-request} (CC-RN-04): the body and the answer. */
public final class ContactRequestDTO {

    private ContactRequestDTO() {
    }

    /** Both optional: no plan = "quero conversar"; without a cycle, MONTHLY. */
    public record Request(UUID planId, PlanCycle cycle) {
    }

    /** @param alreadyOpen the firm already had an open request: it now carries this choice, and no new e-mail left */
    public record Response(UUID id, OffsetDateTime createdAt, boolean alreadyOpen) {
    }
}
