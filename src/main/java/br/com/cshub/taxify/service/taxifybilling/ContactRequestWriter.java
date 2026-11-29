package br.com.cshub.taxify.service.taxifybilling;

import br.com.cshub.taxify.domain.taxifybilling.BillingContactRequest;
import br.com.cshub.taxify.domain.taxifybilling.BillingContactRequest.Choice;
import br.com.cshub.taxify.enumerated.FirmEventType;
import br.com.cshub.taxify.enumerated.FirmSubscriptionStatus;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.BillingContactRequestRepository;
import br.com.cshub.taxify.service.firmaccess.FirmEventService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The write of a contracting request (CC-RN-04), in a transaction of its own that begins with the firm's lock: two
 * requests of the same firm at the same time (two clicks, two instances) are served one after the other, and the
 * second, reading under READ COMMITTED, finds the first one's request and updates it. The unique key of
 * {@code open_firm_id} holds even without the lock (the caller retries once on a duplicate).
 */
@Component
public class ContactRequestWriter {

    /** The request and whether it was created now (false = an open one was updated). */
    public record Opened(BillingContactRequest request, boolean created) {
    }

    private final AccountingFirmRepository firmRepository;
    private final BillingContactRequestRepository repository;
    private final FirmEventService firmEvents;

    public ContactRequestWriter(AccountingFirmRepository firmRepository, BillingContactRequestRepository repository,
                                FirmEventService firmEvents) {
        this.firmRepository = firmRepository;
        this.repository = repository;
        this.firmEvents = firmEvents;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Opened open(UUID firmId, UUID userId, Choice choice, FirmSubscriptionStatus firmStatus, LocalDateTime at,
                       String actor) {
        firmRepository.lock(firmId);
        Optional<BillingContactRequest> open = repository.findByOpenFirmId(firmId);
        if (open.isPresent()) {
            open.get().choose(userId, choice, firmStatus);
            repository.saveAndFlush(open.get());
            return new Opened(open.get(), false);
        }
        BillingContactRequest request = repository.saveAndFlush(BillingContactRequest.open(firmId, userId, choice, firmStatus, at));
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("requestId", request.getId().toString());
        after.put("planId", choice.planId() == null ? null : choice.planId().toString());
        after.put("planVersionId", choice.planVersionId() == null ? null : choice.planVersionId().toString());
        after.put("cycle", choice.cycle() == null ? null : choice.cycle().name());
        after.put("firmStatus", firmStatus.name());
        firmEvents.recordFields(firmId, FirmEventType.CONTACT_REQUESTED, null, after, null, actor);
        return new Opened(request, true);
    }
}
