package br.com.cshub.taxify.domain.capture.cte;

import br.com.cshub.taxify.enumerated.FiscalXmlKind;
import br.com.cshub.taxify.enumerated.ReadFailureReason;

import java.util.Set;

/**
 * CTD-RN-10: what to do with one document of the CT-e distribution, by its <b>content</b> (root, model, groups), never
 * by the {@code schema} attribute. Pure: the envelope is read before (no I/O here).
 *
 * <ul>
 *   <li>(a) a full CT-e of model 57 in which the company is in a group ({@code emit}, {@code rem}, {@code exped},
 *       {@code receb}, {@code dest}, {@code toma4} - {@code toma3} only points to one of them) is stored;</li>
 *   <li>(b) an event whose key ({@code chCTe}) is of model 57 (positions 21-22) is stored; another model is discarded;</li>
 *   <li>(c) CT-e OS (67), GTV-e (64), CT-e Simplificado ({@code cteSimpProc}/{@code CTeSimp}) and any other or unknown
 *       root are discarded ({@code unsupported});</li>
 *   <li>(d) a CT-e without the company in any group - only in {@code autXML} - is discarded ({@code notParticipant});</li>
 *   <li>(e) a file that does not open, an event without a 44-digit key: a read failure ({@code parseErrors}).</li>
 * </ul>
 */
public final class CteDistClassifier {

    public enum Decision { STORE_CTE, STORE_EVENT, UNSUPPORTED, NOT_PARTICIPANT, PARSE_ERROR }

    static final String CTE_MODEL = "57";
    /** Roots of the CT-e Simplificado (pacote de liberação CT-e 4.00: procCTeSimp_v4.00.xsd, cteSimp_v4.00.xsd). */
    static final Set<String> SIMPLIFIED_ROOTS = Set.of("cteSimpProc", "CTeSimp");
    private static final int KEY_LENGTH = 44;

    private CteDistClassifier() {
    }

    /**
     * @param kind            what the envelope reader made of the XML
     * @param failure         why it was not read ({@code UNREADABLE} only)
     * @param rootElement     the XML's root element
     * @param accessKey       the CT-e's key, or the event's {@code chCTe}
     * @param participants    the digits of each group's document of the CT-e
     * @param companyDocument the digits of the company's CNPJ
     */
    public static Decision classify(FiscalXmlKind kind, ReadFailureReason failure, String rootElement, String accessKey,
                                    Set<String> participants, String companyDocument) {
        if (kind == null) {
            return Decision.PARSE_ERROR;
        }
        return switch (kind) {
            case CTE -> cte(rootElement, participants, companyDocument);
            case EVENT -> event(accessKey);
            case UNREADABLE -> failure == ReadFailureReason.UNKNOWN_ROOT ? Decision.UNSUPPORTED : Decision.PARSE_ERROR;
            default -> Decision.UNSUPPORTED;
        };
    }

    private static Decision cte(String rootElement, Set<String> participants, String companyDocument) {
        if (rootElement != null && SIMPLIFIED_ROOTS.contains(rootElement)) {
            return Decision.UNSUPPORTED;
        }
        boolean participates = companyDocument != null && !companyDocument.isEmpty() && participants != null
                && participants.contains(companyDocument);
        return participates ? Decision.STORE_CTE : Decision.NOT_PARTICIPANT;
    }

    private static Decision event(String accessKey) {
        if (accessKey == null || accessKey.length() != KEY_LENGTH || !accessKey.chars().allMatch(Character::isDigit)) {
            return Decision.PARSE_ERROR;
        }
        return CTE_MODEL.equals(accessKey.substring(20, 22)) ? Decision.STORE_EVENT : Decision.UNSUPPORTED;
    }
}
