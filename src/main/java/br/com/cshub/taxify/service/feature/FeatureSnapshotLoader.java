package br.com.cshub.taxify.service.feature;

import br.com.cshub.taxify.domain.feature.FeatureFlag;
import br.com.cshub.taxify.domain.feature.FeatureFlagSnapshot;
import br.com.cshub.taxify.domain.feature.FeatureFlagSnapshot.State;
import br.com.cshub.taxify.repository.FeatureFlagFirmRepository;
import br.com.cshub.taxify.repository.FeatureFlagRepository;
import br.com.cshub.taxify.repository.FeatureFlagRevisionRepository;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Reads the catalog for the in-memory photo (ROM-RN-08, section 7 of the spec): the revision (one query, every
 * refresh) and, when it moved, the features and the lists grouped by feature (two queries, whatever the size).
 */
@Component
public class FeatureSnapshotLoader {

    private final FeatureFlagRepository flagRepository;
    private final FeatureFlagFirmRepository firmRepository;
    private final FeatureFlagRevisionRepository revisionRepository;

    public FeatureSnapshotLoader(FeatureFlagRepository flagRepository, FeatureFlagFirmRepository firmRepository,
                                 FeatureFlagRevisionRepository revisionRepository) {
        this.flagRepository = flagRepository;
        this.firmRepository = firmRepository;
        this.revisionRepository = revisionRepository;
    }

    public long revision() {
        return revisionRepository.current();
    }

    /** The photo at {@code revision} (read before the rows: a change meanwhile moves it again and the next refresh reloads). */
    public FeatureFlagSnapshot load(long revision) {
        Map<UUID, Set<UUID>> firms = firmRepository.firmsByFlag();
        Map<String, State> states = new HashMap<>();
        for (FeatureFlag flag : flagRepository.findCatalog()) {
            states.put(flag.getKey(), new State(flag.getKey(), flag.getStage(), flag.isKillSwitch(),
                    firms.getOrDefault(flag.getId(), Set.of())));
        }
        return new FeatureFlagSnapshot(revision, states);
    }
}
