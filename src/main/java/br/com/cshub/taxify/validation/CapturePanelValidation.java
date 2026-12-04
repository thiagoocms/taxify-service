package br.com.cshub.taxify.validation;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.config.CapturePanelProperties;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules;
import br.com.cshub.taxify.enumerated.CaptureChannel;
import br.com.cshub.taxify.enumerated.CaptureSituation;
import br.com.cshub.taxify.exception.BadRequestException;
import org.springframework.stereotype.Component;

import br.com.cshub.taxify.enumerated.StatePortalChannelStatus;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Validações de entrada do painel da captura (CP-RN-13, CP-RN-14): filtros, ordem e página. Valor desconhecido,
 * página negativa ou tamanho fora de 1..{@code TAXIFY_CAPTURE_PANEL_MAX_PAGE_SIZE}: 400 {@code error.generic.bad.request}.
 * O filtro "sem certificado" (spec 2026-11-28, CNC-RN-08) exclui {@code situacao} e o canal SIEG: os dois também 400.
 */
@Component
public class CapturePanelValidation {

    /** O filtro "tipo" (CP-RN-13). */
    public enum ItemType {
        NFE_RECEBIDAS, NFE_EMITIDAS, EVENTOS, NFSE
    }

    /** A ordem (CP-RN-14): situação (pior primeiro, padrão), nome, próxima tentativa. */
    public enum Sort {
        STATUS, NAME, NEXT_ATTEMPT
    }

    /**
     * Os filtros já validados.
     *
     * @param missingCertificate SEFAZ ou ADN {@code NOT_CONFIGURED} (só o {@code channel}, quando informado) - CNC-RN-08
     * @param completeness       os estados da completude pedidos ({@code ?completude=}, spec 2026-11-30); vazio = todos
     */
    public record Filter(Set<CaptureSituation> situations, CaptureChannel channel, ItemType type, String search,
                         boolean includeInactive, Sort sort, int page, int size, boolean missingCertificate,
                         Set<CaptureCompletenessRules.Status> completeness, Set<StatePortalChannelStatus> statePortalStatuses) {

        public Filter(Set<CaptureSituation> situations, CaptureChannel channel, ItemType type, String search,
                      boolean includeInactive, Sort sort, int page, int size, boolean missingCertificate,
                      Set<CaptureCompletenessRules.Status> completeness) {
            this(situations, channel, type, search, includeInactive, sort, page, size, missingCertificate, completeness,
                    EnumSet.noneOf(StatePortalChannelStatus.class));
        }
    }

    /** Bigger than any real scope (thousands of companies): a nonsense page is a 400, never a 500. */
    static final int MAX_PAGE = 100_000;

    private final MessageService messageService;
    private final CapturePanelProperties properties;

    public CapturePanelValidation(MessageService messageService, CapturePanelProperties properties) {
        this.messageService = messageService;
        this.properties = properties;
    }

    public Filter check(List<String> situations, String channel, String type, String search, boolean includeInactive,
                        String sort, int page, int size, boolean missingCertificate) {
        return check(situations, channel, type, search, includeInactive, sort, page, size, missingCertificate, null);
    }

    public Filter check(List<String> situations, String channel, String type, String search, boolean includeInactive,
                        String sort, int page, int size, boolean missingCertificate, List<String> completeness) {
        return check(situations, channel, type, search, includeInactive, sort, page, size, missingCertificate, completeness, null);
    }

    /**
     * @param statePortalStatus spec 2026-12-04 (6.4): the state portal channel's statuses ({@code ?statePortalStatus=});
     *                          with {@code canal=STATE_PORTAL}, {@code situacao} and {@code missingCertificate} are 400
     */
    public Filter check(List<String> situations, String channel, String type, String search, boolean includeInactive,
                        String sort, int page, int size, boolean missingCertificate, List<String> completeness,
                        List<String> statePortalStatus) {
        if (page < 0 || page > MAX_PAGE || size < 1 || size > properties.getMaxPageSize()) {
            throw badRequest();
        }
        Set<CaptureSituation> parsed = parseAll(CaptureSituation.class, situations);
        String term = search == null || search.isBlank() ? null : search.strip();
        if (term != null && term.length() > 150) {
            throw badRequest();
        }
        CaptureChannel parsedChannel = blank(channel) ? null : parse(CaptureChannel.class, channel);
        // CNC-RN-08: the certificate card and the situation cards are exclusive; SIEG is never "not configured"
        if (missingCertificate && (!parsed.isEmpty() || parsedChannel == CaptureChannel.SIEG)) {
            throw badRequest();
        }
        // spec 2026-12-04: the state portal channel has its own statuses and needs no certificate
        if (parsedChannel == CaptureChannel.STATE_PORTAL && (!parsed.isEmpty() || missingCertificate)) {
            throw badRequest();
        }
        return new Filter(parsed, parsedChannel, blank(type) ? null : parse(ItemType.class, type), term, includeInactive,
                blank(sort) ? Sort.STATUS : parseSort(sort), page, size, missingCertificate,
                // spec 2026-11-30: with the key off the parameter is ignored, whatever it holds
                properties.isCompletenessEnabled() ? parseAll(CaptureCompletenessRules.Status.class, completeness)
                        : EnumSet.noneOf(CaptureCompletenessRules.Status.class),
                parseAll(StatePortalChannelStatus.class, statePortalStatus));
    }

    /** ?x=A,B or ?x=A&x=B: every value must be of the enum, else 400. */
    private <E extends Enum<E>> Set<E> parseAll(Class<E> type, List<String> values) {
        Set<E> parsed = EnumSet.noneOf(type);
        if (values != null) {
            for (String value : values) {
                if (value == null) {
                    continue;
                }
                for (String part : value.split(",")) {
                    if (!part.isBlank()) {
                        parsed.add(parse(type, part));
                    }
                }
            }
        }
        return parsed;
    }

    private Sort parseSort(String value) {
        String normalized = value.strip().replace("-", "_").replaceAll("([a-z])([A-Z])", "$1_$2").toUpperCase(Locale.ROOT);
        return parse(Sort.class, normalized);
    }

    private <E extends Enum<E>> E parse(Class<E> type, String value) {
        try {
            return Enum.valueOf(type, value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw badRequest();
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private BadRequestException badRequest() {
        return new BadRequestException("error.generic.bad.request", messageService.getMessage("error.generic.bad.request"));
    }
}
