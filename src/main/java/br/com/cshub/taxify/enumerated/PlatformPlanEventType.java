package br.com.cshub.taxify.enumerated;

/** The trail of the Taxify plan catalog (CC-RN-01e), in platform_plan_events. */
public enum PlatformPlanEventType {
    PLAN_CREATED,
    PLAN_UPDATED,
    VISIBILITY_CHANGED,
    PRIVATE_FIRMS_CHANGED,
    VERSION_CREATED,
    VERSION_UPDATED,
    VERSION_PUBLISHED,
    VERSION_SUPERSEDED,
    ACTIVATED,
    DEACTIVATED,
    /** Plan removed from the console (soft delete) - only without subscriptions. */
    PLAN_DELETED,
    /** Delivery 3 (P-CC-16): subscribers moved to another version. */
    SUBSCRIBERS_MIGRATED
}
