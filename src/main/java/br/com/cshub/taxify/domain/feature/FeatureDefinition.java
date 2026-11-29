package br.com.cshub.taxify.domain.feature;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/**
 * A feature as the code declares it (ROM-RN-01): the key, the application, the value when the evaluation cannot run
 * ({@code failValue}, ROM-RN-10), the ceiling (the environment variable that still caps it, ROM-RN-05; {@code null} =
 * no variable, ceiling {@code true}) and whether its kill switch is the platform owner's to release (ROM-RN-04). These
 * are engineering decisions: they change with a deploy, never through the console.
 *
 * @param key             {@code <application>.<area>.<name>}, lower case, {@code [a-z0-9.-]}, up to 100 characters
 * @param ceilingVariable the environment variable shown in the console; {@code null} when there is none
 * @param ceiling         the variable's current value (read at each evaluation, so a test or a property change counts)
 */
public record FeatureDefinition(String key, String application, boolean failValue, String ceilingVariable,
                                BooleanSupplier ceiling, boolean requiresOwner) {

    public static final int KEY_MAX = 100;
    private static final Pattern KEY = Pattern.compile("[a-z0-9-]+(\\.[a-z0-9-]+){2,}");

    public FeatureDefinition {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(application, "application");
        if (key.length() > KEY_MAX || !KEY.matcher(key).matches() || !key.startsWith(application + ".")) {
            throw new IllegalArgumentException("invalid feature key: " + key);
        }
        if (ceilingVariable == null) {
            ceiling = () -> true;
        }
        Objects.requireNonNull(ceiling, "ceiling");
    }

    /** A feature with no environment variable (ceiling {@code true}). */
    public static FeatureDefinition withoutCeiling(String key, String application, boolean failValue, boolean requiresOwner) {
        return new FeatureDefinition(key, application, failValue, null, null, requiresOwner);
    }

    public boolean ceilingValue() {
        return ceiling.getAsBoolean();
    }

    public boolean hasCeilingVariable() {
        return ceilingVariable != null;
    }
}
