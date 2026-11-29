package br.com.cshub.taxify.domain.feature;

import br.com.cshub.taxify.enumerated.FeatureStage;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The in-memory photo of the catalog an instance evaluates with (ROM-RN-08): every feature's stage, kill switch and
 * visible firms at one {@code revision}. Immutable: a reload replaces the whole photo at once.
 */
public record FeatureFlagSnapshot(long revision, Map<String, State> flags) {

    /** One feature of the photo; {@code stage} null = a text the code doesn't know (always off). */
    public record State(String key, FeatureStage stage, boolean killSwitch, Set<UUID> firmIds) {

        public State {
            firmIds = firmIds == null ? Set.of() : Set.copyOf(firmIds);
        }
    }

    public FeatureFlagSnapshot {
        flags = Map.copyOf(flags);
    }

    public Optional<State> find(String key) {
        return Optional.ofNullable(flags.get(key));
    }

    public int firmCount() {
        return flags.values().stream().mapToInt(state -> state.firmIds().size()).sum();
    }
}
