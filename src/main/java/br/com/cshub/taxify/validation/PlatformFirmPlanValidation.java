package br.com.cshub.taxify.validation;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.platformplan.FirmPlanAssignment;
import br.com.cshub.taxify.domain.platformplan.PlanAssignmentQuote;
import br.com.cshub.taxify.domain.platformplan.PlanAssignmentRefusal;
import br.com.cshub.taxify.domain.platformplan.PlatformPlanVersion;
import br.com.cshub.taxify.enumerated.BlockedReason;
import br.com.cshub.taxify.enumerated.FirmSubscriptionStatus;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.BusinessException;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.service.firmaccess.FirmAccess;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The entry and access checks of the firm's plan in the platform console (VP-RN-02, 03, 06, 07, 10, 17, 19) and the
 * translation of the calculator's refusals into the error body ({@code error.platform.plan.assignment.*}).
 */
@Component
public class PlatformFirmPlanValidation {

    public static final String PREFIX = "error.platform.plan.assignment.";
    public static final String STATUS = PREFIX + "status";
    public static final String EXEMPT = PREFIX + "exempt";
    public static final String PLAN_UNAVAILABLE = PREFIX + "plan.unavailable";
    public static final String VERSION_CHANGED = PREFIX + "version.changed";
    public static final String OVER_LIMIT = PREFIX + "over.limit";
    public static final String STALE = PREFIX + "stale";
    public static final String NONE = PREFIX + "none";
    public static final String REQUEST_INVALID = PREFIX + "request.invalid";
    public static final String TEXT_INVALID = PREFIX + "text.invalid";
    public static final String REASON_REQUIRED = "error.platform.reason.required";

    private final MessageService messageService;

    public PlatformFirmPlanValidation(MessageService messageService) {
        this.messageService = messageService;
    }

    /**
     * VP-RN-02: the code {@code PUT …/plan} answers for this situation - exempt, or not ACTIVE/PAST_DUE - or empty
     * when it may assign.
     */
    public Optional<String> notAssignableReason(FirmAccess access) {
        if (access.exempt()) {
            return Optional.of(EXEMPT);
        }
        return assignable(access.status()) ? Optional.empty() : Optional.of(STATUS);
    }

    /** VP-RN-02: {@code PUT …/plan} - ACTIVE or PAST_DUE only (409 status + firmStatus), never the exempt firm. */
    public void checkAssignable(FirmAccess access) {
        checkNotExempt(access);
        if (!assignable(access.status())) {
            throw statusConflict(access.status());
        }
    }

    /**
     * VP-RN-02: the release with a plan (and its quote) also takes TRIAL and BLOCKED for a reason other than MANUAL;
     * SUSPENDED, CANCELED and PENDING_VERIFICATION never.
     */
    public void checkReleasable(FirmAccess access) {
        checkNotExempt(access);
        FirmSubscriptionStatus status = access.status();
        boolean releasable = assignable(status) || status == FirmSubscriptionStatus.TRIAL
                || (status == FirmSubscriptionStatus.BLOCKED && access.reason() != BlockedReason.MANUAL);
        if (!releasable) {
            throw statusConflict(status);
        }
    }

    private void checkNotExempt(FirmAccess access) {
        if (access.exempt()) {
            throw conflict(EXEMPT);
        }
    }

    private static boolean assignable(FirmSubscriptionStatus status) {
        return status == FirmSubscriptionStatus.ACTIVE || status == FirmSubscriptionStatus.PAST_DUE;
    }

    private ConflictException statusConflict(FirmSubscriptionStatus status) {
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("firmStatus", status == null ? null : status.name());
        return new ConflictException(STATUS, messageService.getMessage(STATUS), extras);
    }

    /** VP-RN-07 / VP-RN-19: the current one read under the lock is not the one the screen showed - 409 stale. */
    public void checkExpected(UUID expected, FirmPlanAssignment current) {
        UUID currentId = current == null ? null : current.getId();
        if (!Objects.equals(expected, currentId)) {
            throw stale(currentId);
        }
    }

    public ConflictException stale(UUID currentId) {
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("currentAssignmentId", currentId == null ? null : currentId.toString());
        return new ConflictException(STALE, messageService.getMessage(STALE), extras);
    }

    /** VP-RN-06: the reason, required on a change and on the end (400 {@code error.platform.reason.required}). */
    public String checkReason(String reason, boolean required) {
        String value = blankToNull(reason);
        if (required && value == null) {
            throw new BadRequestException(REASON_REQUIRED, messageService.getMessage(REASON_REQUIRED));
        }
        return checkLength(value, FirmPlanAssignment.REASON_MAX);
    }

    /** VP-RN-06: the internal note, optional, up to 500. */
    public String checkNote(String note) {
        return checkLength(blankToNull(note), FirmPlanAssignment.NOTE_MAX);
    }

    private String checkLength(String value, int max) {
        if (value != null && value.length() > max) {
            throw new BadRequestException(TEXT_INVALID, messageService.getMessage(TEXT_INVALID));
        }
        return value;
    }

    /** VP-RN-03: the plan is not on sale for this firm (inactive, deleted, another firm's private, no published version). */
    public BadRequestException planUnavailable() {
        return new BadRequestException(PLAN_UNAVAILABLE, messageService.getMessage(PLAN_UNAVAILABLE));
    }

    /** VP-RN-03: the body's version is no longer the published one - 409 with the current one. */
    public void checkVersion(UUID requested, PlatformPlanVersion published) {
        if (!published.getId().equals(requested)) {
            Map<String, Object> extras = new LinkedHashMap<>();
            extras.put("currentVersionId", published.getId().toString());
            extras.put("currentVersionNumber", published.getNumber());
            throw new ConflictException(VERSION_CHANGED, messageService.getMessage(VERSION_CHANGED), extras);
        }
    }

    /** VP-RN-17: a contracting request of another firm (or none) - 400 request.invalid. */
    public void checkContactRequest(UUID requestId, Optional<UUID> requestFirm, UUID firmId) {
        if (requestId != null && requestFirm.filter(firmId::equals).isEmpty()) {
            throw new BadRequestException(REQUEST_INVALID, messageService.getMessage(REQUEST_INVALID));
        }
    }

    /** VP-RN-10: above the limits without the acknowledgement - 409 with the numbers. */
    public void checkOverLimit(PlanAssignmentQuote quote, boolean acknowledged) {
        if (quote.overLimit() && !acknowledged) {
            Map<String, Object> extras = new LinkedHashMap<>();
            extras.put("companiesInUse", quote.companiesCounted());
            extras.put("maxCompanies", quote.maxCompanies());
            extras.put("usersInUse", quote.usersCounted());
            extras.put("maxUsers", quote.maxUsers());
            throw new ConflictException(OVER_LIMIT, messageService.getMessage(OVER_LIMIT), extras);
        }
    }

    public ConflictException none() {
        return conflict(NONE);
    }

    /** A refusal of the calculator as the error body: 400 or 409, its extras at the top and its message's arguments. */
    public BusinessException refused(PlanAssignmentRefusal refusal) {
        String message = messageService.getMessage(refusal.code(), refusal.args().toArray(String[]::new));
        Map<String, Object> extras = refusal.extras().isEmpty() ? null : new LinkedHashMap<>(refusal.extras());
        return refusal.isBadRequest()
                ? new BadRequestException(refusal.code(), message, extras)
                : new ConflictException(refusal.code(), message, extras);
    }

    private ConflictException conflict(String code) {
        return new ConflictException(code, messageService.getMessage(code));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
