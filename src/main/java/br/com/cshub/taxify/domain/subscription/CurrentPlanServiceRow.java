package br.com.cshub.taxify.domain.subscription;

import br.com.cshub.taxify.enumerated.PlanServiceEnum;

import java.time.LocalDate;
import java.util.UUID;

/**
 * One service of the plan of a "vigente" subscription on a day ({@code start_date <= day <= end_date}, not deleted) - a
 * row of {@code SubscriptionRepository#findCurrentPlanServices}. {@code service} is null when the plan lists no service
 * (or the subscription has no plan): the subscription still counts as the company's current one.
 */
public record CurrentPlanServiceRow(UUID companyId, LocalDate startDate, UUID subscriptionId, PlanServiceEnum service) {
}
