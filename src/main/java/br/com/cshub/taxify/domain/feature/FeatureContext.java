package br.com.cshub.taxify.domain.feature;

import java.util.UUID;

/**
 * Who a feature is evaluated for (ROM-RN-06), in the OpenFeature shape: a targeting key (the user's id) plus attributes.
 * A logged-in request has the user, the user's own firm (never another one) and whether they are a platform admin; a
 * routine without a user (system context) has only the firm.
 */
public record FeatureContext(UUID userId, UUID firmId, boolean platformAdmin, boolean system) {

    public static FeatureContext user(UUID userId, UUID firmId, boolean platformAdmin) {
        return new FeatureContext(userId, firmId, platformAdmin, false);
    }

    /** A scheduled routine working for one firm (no user). */
    public static FeatureContext system(UUID firmId) {
        return new FeatureContext(null, firmId, false, true);
    }

    /** No user and no firm: only {@code GENERAL} reaches it. */
    public static FeatureContext anonymous() {
        return new FeatureContext(null, null, false, false);
    }

    /** OpenFeature's {@code targetingKey}: the user's id, {@code null} in system context. */
    public String targetingKey() {
        return userId == null ? null : userId.toString();
    }
}
