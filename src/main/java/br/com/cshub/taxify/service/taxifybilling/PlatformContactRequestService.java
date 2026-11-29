package br.com.cshub.taxify.service.taxifybilling;

import br.com.cshub.taxify.common.ChangeStamps;
import br.com.cshub.taxify.common.ChangeStamps.Stamp;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.taxifybilling.BillingContactRequest;
import br.com.cshub.taxify.dto.taxifybilling.PlatformContactRequestDTO;
import br.com.cshub.taxify.enumerated.ContactRequestStatus;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.mapper.PlatformPlanMapper;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.BillingContactRequestRepository;
import org.springframework.transaction.annotation.Isolation;
import br.com.cshub.taxify.repository.ContactRequestRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * The contracting requests in the platform console (CC-RN-04, CC-RN-22): the paged list and "tratado" with a short
 * note. Releasing the firm (F1-RN-14) closes its open request by itself ({@link #closeOnRelease}).
 */
@Service
public class PlatformContactRequestService {

    private static final Logger log = LoggerFactory.getLogger(PlatformContactRequestService.class);
    static final String NOT_FOUND = "error.platform.contact.request.not.found";
    static final String NOTE_INVALID = "error.platform.contact.request.note.invalid";
    static final int PAGE_SIZE = 20;
    static final int MAX_PAGE_SIZE = 100;

    private final BillingContactRequestRepository repository;
    private final AccountingFirmRepository firmRepository;
    private final ChangeStamps changeStamps;
    private final MessageService messageService;

    public PlatformContactRequestService(BillingContactRequestRepository repository, AccountingFirmRepository firmRepository,
                                         ChangeStamps changeStamps, MessageService messageService) {
        this.repository = repository;
        this.firmRepository = firmRepository;
        this.changeStamps = changeStamps;
        this.messageService = messageService;
    }

    @Transactional(readOnly = true)
    public Page<PlatformContactRequestDTO> list(ContactRequestStatus status, int page, int size) {
        int pageSize = size < 1 ? PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        return repository.console(status, PageRequest.of(Math.max(page, 0), pageSize)).map(PlatformContactRequestService::toModel);
    }

    /** OPEN → HANDLED with who, when and the note; handling an already handled request changes nothing. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlatformContactRequestDTO handle(UUID id, String note) {
        String cleanNote = note == null || note.isBlank() ? null : note.strip();
        if (cleanNote != null && cleanNote.length() > BillingContactRequest.NOTE_MAX) {
            throw new BadRequestException(NOTE_INVALID, messageService.getMessage(NOTE_INVALID));
        }
        UUID firmId = repository.findFirmIdOf(id).orElseThrow(this::notFound);
        // the firm's lock first, as the firm's own request does (ContactRequestWriter): handling and the firm asking
        // again never overlap, and the row is read after it (READ COMMITTED)
        firmRepository.lock(firmId);
        BillingContactRequest request = repository.findFirstByIdAndDeletedIsFalse(id).orElseThrow(this::notFound);
        Stamp stamp = changeStamps.now();
        if (request.handle(stamp.login(), stamp.at(), cleanNote)) {
            repository.saveAndFlush(request);
            log.info("billing.contact.handled firm={} request={}", request.getAccountingFirmId(), id);
        }
        return repository.consoleRow(id).map(PlatformContactRequestService::toModel).orElseThrow(this::notFound);
    }

    /** CC-RN-04 / CT-06: the release of the firm (in its transaction) closes the open request. */
    @Transactional
    public void closeOnRelease(UUID firmId, String actor, LocalDateTime at) {
        if (repository.closeOpen(firmId, actor, at, null) > 0) {
            log.info("billing.contact.closed.on.release firm={}", firmId);
        }
    }

    private ResourceNotFoundException notFound() {
        return new ResourceNotFoundException(NOT_FOUND, messageService.getMessage(NOT_FOUND));
    }

    private static PlatformContactRequestDTO toModel(ContactRequestRow row) {
        return new PlatformContactRequestDTO(row.id(), row.firmId(), row.firmName(), row.planName(), row.cycle(), row.firmStatus(),
                row.requestedBy(), PlatformPlanMapper.recife(row.requestedAt()), row.status(), row.handledBy(),
                PlatformPlanMapper.recife(row.handledAt()), row.note(), row.planId(), row.planVersionId(), row.planVersionNumber(),
                row.quotedAmount());
    }
}
