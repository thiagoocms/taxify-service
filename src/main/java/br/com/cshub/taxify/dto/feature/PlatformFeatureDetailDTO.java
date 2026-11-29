package br.com.cshub.taxify.dto.feature;

import br.com.cshub.taxify.enumerated.FeatureEffectiveSummary;
import br.com.cshub.taxify.enumerated.FeatureStage;
import br.com.cshub.taxify.enumerated.FirmSubscriptionStatus;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * {@code GET /platform/features/{key}} and the answer of every change: the item of the list plus the firms of the
 * pilot, by name (the firm is a client of the CS Hub; never data of a client company, ROM-RN-14), and - as the list -
 * who is looking ({@code viewer.platformOwner}) and whether the module is on ({@code moduleEnabled}).
 */
public record PlatformFeatureDetailDTO(String key, String application, String name, String description, String specRef,
                                       FeatureStage stage, boolean killSwitch, boolean requiresOwner,
                                       PlatformFeatureDTO.Ceiling ceiling, boolean failValue, boolean inCode, int firmCount,
                                       FeatureEffectiveSummary effectiveSummary, long version, OffsetDateTime updatedAt,
                                       String updatedBy, List<Firm> firms, PlatformFeaturePageDTO.Viewer viewer,
                                       boolean moduleEnabled) {

    public record Firm(String firmId, String name, FirmSubscriptionStatus status, OffsetDateTime addedAt, String addedBy) {
    }

    public static PlatformFeatureDetailDTO of(PlatformFeatureDTO item, List<Firm> firms, PlatformFeaturePageDTO.Viewer viewer,
                                              boolean moduleEnabled) {
        return new PlatformFeatureDetailDTO(item.key(), item.application(), item.name(), item.description(), item.specRef(),
                item.stage(), item.killSwitch(), item.requiresOwner(), item.ceiling(), item.failValue(), item.inCode(),
                item.firmCount(), item.effectiveSummary(), item.version(), item.updatedAt(), item.updatedBy(), firms, viewer,
                moduleEnabled);
    }
}
