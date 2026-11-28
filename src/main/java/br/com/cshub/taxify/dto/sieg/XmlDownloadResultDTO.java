package br.com.cshub.taxify.dto.sieg;

import br.com.cshub.taxify.dto.fiscalxml.FiscalXmlItemDTO;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code rejections} (NSU-RN-33 b, additive): the files of an upload refused without stopping the package - each one
 * also counts in {@code totalParseErrors}. {@code fileName} is the name inside the package the user sent;
 * {@code reason} is {@code COMPANY_NOT_IN_DOCUMENT}, {@code UNSUPPORTED_TYPE} or {@code MISSING_ACCESS_KEY}. Empty for
 * the captures.
 */
public record XmlDownloadResultDTO(
        int totalItemsFromSieg,
        int totalXmlsCounted,
        int totalPersistedNew,
        int totalDuplicatedSkipped,
        int totalParseErrors,
        List<String> persistedAccessKeys,
        List<FiscalXmlItemDTO> xmls,
        /** New SEFAZ events stored (cancelamentos, cartas de correção...) - they come mixed with the notes. */
        int totalEventsRecorded,
        List<Rejection> rejections
) {

    public XmlDownloadResultDTO {
        rejections = rejections == null ? List.of() : List.copyOf(rejections);
    }

    public XmlDownloadResultDTO(int totalItemsFromSieg, int totalXmlsCounted, int totalPersistedNew, int totalDuplicatedSkipped,
                                int totalParseErrors, List<String> persistedAccessKeys, List<FiscalXmlItemDTO> xmls,
                                int totalEventsRecorded) {
        this(totalItemsFromSieg, totalXmlsCounted, totalPersistedNew, totalDuplicatedSkipped, totalParseErrors, persistedAccessKeys,
                xmls, totalEventsRecorded, List.of());
    }

    /** One refused file of an upload. */
    public record Rejection(String fileName, String reason) {
    }

    /** The rejections of both results, in order. */
    public static List<Rejection> both(XmlDownloadResultDTO a, XmlDownloadResultDTO b) {
        List<Rejection> all = new ArrayList<>(a.rejections());
        all.addAll(b.rejections());
        return all;
    }
}
