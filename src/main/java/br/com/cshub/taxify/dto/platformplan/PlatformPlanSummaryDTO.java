package br.com.cshub.taxify.dto.platformplan;

import br.com.cshub.taxify.enumerated.PlanPriceStatus;
import br.com.cshub.taxify.enumerated.PlanVisibility;

import java.time.OffsetDateTime;
import java.util.UUID;

/** A row of {@code GET /platform/plans}: the plan, its published and draft versions and how many use it. */
public record PlatformPlanSummaryDTO(UUID id,
                                     String code,
                                     String name,
                                     PlanVisibility visibility,
                                     boolean active,
                                     int privateFirmsCount,
                                     PublishedVersion publishedVersion,
                                     DraftVersion draftVersion,
                                     long subscriptionsCount) {

    public record PublishedVersion(UUID id, int number, PlanPriceStatus priceStatus, OffsetDateTime publishedAt) {
    }

    public record DraftVersion(UUID id, int number) {
    }
}
