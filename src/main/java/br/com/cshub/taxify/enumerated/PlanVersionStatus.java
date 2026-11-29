package br.com.cshub.taxify.enumerated;

/**
 * Life of a plan version (CC-RN-01): DRAFT (editable, the platform admin only), PUBLISHED (immutable and on sale, at
 * most one per plan) and SUPERSEDED (replaced by a newer published one, immutable).
 */
public enum PlanVersionStatus {
    DRAFT,
    PUBLISHED,
    SUPERSEDED
}
