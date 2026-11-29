package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.fiscaldocument.ProviderKey;
import br.com.cshub.taxify.dto.capture.NsuDTOs;
import br.com.cshub.taxify.enumerated.ReadFailureReason;
import br.com.cshub.taxify.enumerated.ReadFailureStatus;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.CaptureReadFailureRepository;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The platform's view of the documents the NSU could not read (N2-RN-29 to 33, spec 6.3): the list, the summary by reason
 * and root element, and the request to try them again (only a mark - the firm's cycle does the work). Names of firms,
 * never of companies; the rows carry no content (N2-RN-30).
 */
@Service
public class NsuReadFailureService {

    static final int MAX_SIZE = 200;
    static final int MAX_IDS = 1000;

    private final CaptureReadFailureRepository repository;
    private final CaptureStreamRepository streamRepository;
    private final AccountingFirmRepository firmRepository;
    private final MessageService messageService;
    private final Clock clock;

    public NsuReadFailureService(CaptureReadFailureRepository repository, CaptureStreamRepository streamRepository,
                                 AccountingFirmRepository firmRepository, MessageService messageService, Clock clock) {
        this.repository = repository;
        this.streamRepository = streamRepository;
        this.firmRepository = firmRepository;
        this.messageService = messageService;
        this.clock = clock;
    }

    /** {@code firmId}, {@code statuses} and {@code reason} are optional filters; newest first. 400 on a bad filter. */
    @Transactional(readOnly = true)
    public Page<NsuDTOs.ReadFailureView> page(UUID firmId, List<String> statuses, String reason, int page, int size) {
        List<String> statusFilter = statuses(statuses);
        String reasonFilter = reason(reason);
        if (page < 0) {
            throw invalid("page");
        }
        if (size < 1 || size > MAX_SIZE) {
            throw invalid("size");
        }
        long total = repository.count(firmId, statusFilter, reasonFilter);
        List<CaptureReadFailureRepository.Row> rows = repository.page(firmId, statusFilter, reasonFilter, size, (long) page * size);
        Map<UUID, String> names = firmNames(rows.stream().map(CaptureReadFailureRepository.Row::firmId).collect(Collectors.toSet()));
        List<NsuDTOs.ReadFailureView> views = rows.stream().map(row -> new NsuDTOs.ReadFailureView(row.id(), row.firmId(),
                names.get(row.firmId()), row.lotFrom(), row.lotTo(), row.nsu(), row.reason(), row.rootElement(), row.rootNamespace(),
                row.status(), row.attempts(), offset(row.detectedAt()), offset(row.lastAttemptAt()), row.readerVersion())).toList();
        return new PageImpl<>(views, PageRequest.of(page, size), total);
    }

    @Transactional(readOnly = true)
    public List<NsuDTOs.ReadFailureSummaryRow> summary(UUID firmId) {
        return repository.summary(firmId).stream()
                .map(row -> new NsuDTOs.ReadFailureSummaryRow(row.reason(), row.rootElement(), row.rootNamespace(), row.status(), row.count())).toList();
    }

    /**
     * Marks the open failures of the firm (all of them, or {@code ids}) for the next cycle of its stream. 404 for a firm
     * that does not exist; a firm without a stream has nothing to try again ({@code queued = 0}).
     */
    public NsuDTOs.ReadFailureReprocessQueued reprocess(NsuDTOs.ReadFailureReprocessRequest request) {
        if (request == null || request.firmId() == null) {
            throw invalid("firmId");
        }
        if (request.ids() != null && request.ids().size() > MAX_IDS) {
            throw invalid("ids");
        }
        if (!firmRepository.existsById(request.firmId())) {
            throw new ResourceNotFoundException("error.generic.not.found", messageService.getMessage("error.generic.not.found"));
        }
        Optional<CaptureStreamRepository.Stream> stream = streamRepository.findFirmStream(request.firmId(),
                ProviderKey.SIEG.value(), RetrievalMode.NSU.name());
        if (stream.isEmpty()) {
            return new NsuDTOs.ReadFailureReprocessQueued(0);
        }
        return new NsuDTOs.ReadFailureReprocessQueued(repository.requestReprocess(stream.get().id(), request.ids(), clock.instant()));
    }

    private List<String> statuses(List<String> statuses) {
        if (statuses == null || statuses.isEmpty()) {
            return null;
        }
        Set<String> valid = Set.of(ReadFailureStatus.values()).stream().map(Enum::name).collect(Collectors.toSet());
        for (String status : statuses) {
            if (status == null || !valid.contains(status)) {
                throw invalid("status");
            }
        }
        return statuses;
    }

    private String reason(String reason) {
        if (reason == null || reason.isBlank()) {
            return null;
        }
        try {
            return ReadFailureReason.valueOf(reason.strip()).name();
        } catch (IllegalArgumentException e) {
            throw invalid("reason");
        }
    }

    private Map<UUID, String> firmNames(Set<UUID> ids) {
        Map<UUID, String> names = new HashMap<>();
        if (!ids.isEmpty()) {
            for (AccountingFirm firm : firmRepository.findAllById(ids)) {
                names.put(firm.getId(), firm.getName());
            }
        }
        return names;
    }

    private static java.time.OffsetDateTime offset(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private BadRequestException invalid(String field) {
        return new BadRequestException("error.capture.filter.invalid", messageService.getMessage("error.capture.filter.invalid"),
                Map.of("invalidField", field));
    }
}
