package br.com.cshub.taxify.dto.feature;

import java.util.List;

/**
 * {@code GET /platform/features}: the page envelope of the other console lists ({@code content}, {@code totalElements},
 * {@code totalPages}, {@code number}, {@code size}...) plus, at the top, who is looking ({@code viewer.platformOwner})
 * and whether the module is on in this environment ({@code moduleEnabled}; off = the console is read-only).
 */
public record PlatformFeaturePageDTO(List<PlatformFeatureDTO> content, long totalElements, int totalPages, int number,
                                     int size, int numberOfElements, boolean first, boolean last, boolean empty,
                                     Viewer viewer, boolean moduleEnabled) {

    public record Viewer(boolean platformOwner) {
    }
}
