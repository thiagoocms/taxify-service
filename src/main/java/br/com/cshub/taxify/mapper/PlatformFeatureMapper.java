package br.com.cshub.taxify.mapper;

import br.com.cshub.taxify.config.ClockConfig;
import br.com.cshub.taxify.domain.feature.FeatureDefinition;
import br.com.cshub.taxify.domain.feature.FeatureEvaluator;
import br.com.cshub.taxify.domain.feature.FeatureFlag;
import br.com.cshub.taxify.domain.feature.FeatureFlagEvent;
import br.com.cshub.taxify.dto.feature.FeatureEventDTO;
import br.com.cshub.taxify.dto.feature.PlatformFeatureDTO;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.Map;

/**
 * The console's view of the catalog (section 6.2 of the spec): the row from the database plus what only the code knows
 * (the ceiling, the fail value, whether it is still declared). Dates with the Recife offset (CT-22).
 */
@Component
public class PlatformFeatureMapper {

    private final ObjectMapper objectMapper;

    public PlatformFeatureMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /** @param definition the code's definition; {@code null} = a row the code no longer declares */
    public PlatformFeatureDTO toItem(FeatureFlag flag, FeatureDefinition definition, int firmCount, boolean moduleEnabled) {
        boolean inCode = definition != null;
        PlatformFeatureDTO.Ceiling ceiling = inCode && definition.hasCeilingVariable()
                ? new PlatformFeatureDTO.Ceiling(definition.ceilingVariable(), ceilingValue(definition)) : null;
        boolean ceilingOn = !inCode || ceilingValue(definition);
        boolean requiresOwner = flag.isRequiresOwner() || (inCode && definition.requiresOwner());
        return new PlatformFeatureDTO(flag.getKey(), flag.getApplication(), flag.getName(), flag.getDescription(),
                flag.getSpecRef(), flag.getStage(), flag.isKillSwitch(), requiresOwner, ceiling, inCode && definition.failValue(),
                inCode, firmCount, FeatureEvaluator.summary(moduleEnabled, inCode, ceilingOn, flag.getStage(), flag.isKillSwitch()),
                flag.getVersion(), recife(flag.getUpdatedAt()), flag.getUpdatedBy());
    }

    public FeatureEventDTO toEvent(FeatureFlagEvent event) {
        return new FeatureEventDTO(event.getId() == null ? null : event.getId().toString(), event.getType(),
                read(event.getBeforeJson()), read(event.getAfterJson()), event.getReason(), event.getActorLogin(),
                event.isActorOwner(), recife(event.getCreatedDate()));
    }

    public String json(Map<String, Object> fields) {
        return fields == null ? null : objectMapper.writeValueAsString(fields);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> read(String json) {
        return json == null || json.isBlank() ? null : objectMapper.readValue(json, Map.class);
    }

    public static OffsetDateTime recife(LocalDateTime at) {
        return at == null ? null : at.atZone(ClockConfig.RECIFE).toOffsetDateTime();
    }

    private static boolean ceilingValue(FeatureDefinition definition) {
        try {
            return definition.ceilingValue();
        } catch (RuntimeException e) {
            return false;
        }
    }
}
