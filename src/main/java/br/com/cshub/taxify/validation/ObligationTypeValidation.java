package br.com.cshub.taxify.validation;

import br.com.cshub.taxify.common.AbstractCrudValidation;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.obligation.ObligationType;
import br.com.cshub.taxify.dto.obligation.ObligationTypeDTO;
import br.com.cshub.taxify.enumerated.DueRule;
import br.com.cshub.taxify.enumerated.NonBusinessDayRule;
import br.com.cshub.taxify.enumerated.ObligationMode;
import br.com.cshub.taxify.enumerated.ObligationTypeStatus;
import br.com.cshub.taxify.enumerated.Periodicity;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.repository.ObligationTypeRepository;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Entry rules of the obligation catalog (FM-RN-01), kept by the platform: the code, the deadline rule the kind of rule
 * needs, the filters, the mandatory source and the validity (competences, always stored as the first day of the month).
 * Existence uses the CRUD base ({@code error.obligation.type.not.found}).
 */
@Component
public class ObligationTypeValidation extends AbstractCrudValidation<ObligationType, UUID> {

    static final String INVALID = "error.obligation.type.invalid";
    static final String SOURCE_REQUIRED = "error.obligation.type.source.required";
    static final String CODE_EXISTS = "error.obligation.type.code.exists";
    static final String NOT_DRAFT = "error.obligation.type.not.draft";
    static final String OVERLAP = "error.obligation.type.overlap";
    static final String NEWER_VERSION_EXISTS = "error.obligation.type.newer.exists";

    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,39}");
    private static final Pattern UF = Pattern.compile("[A-Za-z]{2}");
    private static final Pattern CITY = Pattern.compile("\\d{7}");
    private static final int NAME_MAX = 120;
    private static final int SOURCE_MAX = 500;
    private static final int REVENUE_CODE_MAX = 20;
    private static final int MAX_OFFSET = 12;

    private final ObligationTypeRepository obligationTypeRepository;

    public ObligationTypeValidation(ObligationTypeRepository repository, MessageService messageService) {
        super(repository, messageService);
        this.obligationTypeRepository = repository;
        setMessageNotFound("error.obligation.type.not.found");
    }

    @Override
    protected void checkOwnerFieldsToCreate(ObligationType entity) {
        entity.setDeleted(false);
    }

    @Override
    protected ObligationType checkUpdateConsistence(UUID id, ObligationType toUpdateEntity) {
        return checkExist(id);
    }

    /** The definition checked and normalized (trimmed, defaults filled, competences on day 1). */
    public ObligationTypeDTO checkDefinition(ObligationTypeDTO body) {
        if (body == null) {
            throw invalid();
        }
        String code = text(body.code()) == null ? null : text(body.code()).toUpperCase(Locale.ROOT);
        if (code == null || !CODE.matcher(code).matches()) {
            throw invalid();
        }
        String name = text(body.name());
        if (name == null || name.length() > NAME_MAX || body.kind() == null || body.periodicity() == null || body.dueRule() == null) {
            throw invalid();
        }
        String source = text(body.sourceReference());
        if (source == null) {
            throw new BadRequestException(SOURCE_REQUIRED, messageService.getMessage(SOURCE_REQUIRED));
        }
        if (source.length() > SOURCE_MAX || tooLong(body.sourceUrl(), SOURCE_MAX) || tooLong(body.revenueCode(), REVENUE_CODE_MAX)) {
            throw invalid();
        }
        // the deadline rule is the Fiscal's choice, with its source: the code never fills it in
        if (body.dueMonthOffset() == null) {
            throw invalid();
        }
        int offset = body.dueMonthOffset();
        if (offset < 0 || offset > MAX_OFFSET) {
            throw invalid();
        }
        checkRuleFields(body);
        String uf = upperOrNull(body.uf());
        String registrationUf = upperOrNull(body.requiresStateRegistrationUf());
        String city = text(body.cityCode());
        if ((uf != null && !UF.matcher(uf).matches()) || (registrationUf != null && !UF.matcher(registrationUf).matches())
                || (city != null && !CITY.matcher(city).matches())) {
            throw invalid();
        }
        LocalDate validFrom = firstDay(body.validFrom());
        LocalDate validTo = body.validTo() == null ? null : firstDay(body.validTo());
        if (validFrom == null || (validTo != null && validTo.isBefore(validFrom))) {
            throw invalid();
        }
        return new ObligationTypeDTO(body.id(), code, body.version(), name, body.kind(), body.periodicity(),
                body.periodicity() == Periodicity.ANNUAL ? body.annualMonth() : null, body.dueRule(),
                body.dueRule() == DueRule.FIXED_DAY ? body.dueDay() : null, offset,
                body.dueRule() == DueRule.FIXED_DAY ? body.nonBusinessDayRule() : NonBusinessDayRule.NONE,
                body.regimes() == null ? List.of() : body.regimes().stream().distinct().toList(), uf, city, registrationUf,
                body.defaultMode() == null ? ObligationMode.AUTO : body.defaultMode(), text(body.revenueCode()), source,
                text(body.sourceUrl()), validFrom, validTo, null, null, null);
    }

    /** The code never changes by an edit: a different code is a different obligation. */
    public void checkSameCode(ObligationType current, ObligationTypeDTO definition) {
        if (!current.getCode().equals(definition.code())) {
            throw invalid();
        }
    }

    /** The next version starts after the one it replaces (FM-RN-01). */
    public void checkStartsAfter(ObligationType previous, ObligationTypeDTO definition) {
        if (!definition.validFrom().isAfter(previous.getValidFrom())) {
            throw invalid();
        }
    }

    /** Only a draft is edited in place; a confirmed entry gets a new version instead (FM-RN-01). */
    public void checkDraft(ObligationType type) {
        if (type.getStatus() != ObligationTypeStatus.DRAFT) {
            throw new ConflictException(NOT_DRAFT, messageService.getMessage(NOT_DRAFT));
        }
    }

    /** The code is new: a second {@code POST} for it is a conflict (to change it, edit it and a new version is made). */
    public void checkCodeIsNew(String code) {
        if (obligationTypeRepository.findFirstByCodeAndDeletedIsFalseOrderByVersionDesc(code).isPresent()) {
            throw new ConflictException(CODE_EXISTS, messageService.getMessage(CODE_EXISTS));
        }
    }

    /** A new version is made from the newest one of the code, never from an older one. */
    public void checkIsNewest(ObligationType type) {
        ObligationType newest = obligationTypeRepository.findFirstByCodeAndDeletedIsFalseOrderByVersionDesc(type.getCode()).orElse(type);
        if (newest.getVersion() != type.getVersion()) {
            throw new ConflictException(NEWER_VERSION_EXISTS, messageService.getMessage(NEWER_VERSION_EXISTS));
        }
    }

    /**
     * FM-RN-01: the entry to confirm may not overlap another confirmed version of the code, except the one it replaces - which
     * ends the month before this one starts.
     *
     * @return the confirmed predecessors whose validity has to be cut to {@code YearMonth} before this entry starts
     */
    public List<ObligationType> checkConfirmable(ObligationType draft) {
        YearMonth from = YearMonth.from(draft.getValidFrom());
        YearMonth to = draft.getValidTo() == null ? null : YearMonth.from(draft.getValidTo());
        List<ObligationType> overlapping = obligationTypeRepository.findByCodeAndDeletedIsFalseOrderByVersionDesc(draft.getCode()).stream()
                .filter(other -> other.isConfirmed() && !other.getId().equals(draft.getId()))
                .filter(other -> overlaps(other, from, to))
                .toList();
        boolean conflict = overlapping.stream().anyMatch(other -> !YearMonth.from(other.getValidFrom()).isBefore(from));
        if (conflict) {
            throw new ConflictException(OVERLAP, messageService.getMessage(OVERLAP));
        }
        return overlapping;
    }

    private static boolean overlaps(ObligationType other, YearMonth from, YearMonth to) {
        YearMonth otherFrom = YearMonth.from(other.getValidFrom());
        YearMonth otherTo = other.getValidTo() == null ? null : YearMonth.from(other.getValidTo());
        boolean otherStartsBeforeEnd = to == null || !otherFrom.isAfter(to);
        boolean otherEndsAfterStart = otherTo == null || !otherTo.isBefore(from);
        return otherStartsBeforeEnd && otherEndsAfterStart;
    }

    private void checkRuleFields(ObligationTypeDTO body) {
        if (body.dueRule() == DueRule.FIXED_DAY && body.nonBusinessDayRule() == null) {
            throw invalid();
        }
        if (body.dueRule() == DueRule.FIXED_DAY && (body.dueDay() == null || body.dueDay() < 1 || body.dueDay() > 31)) {
            throw invalid();
        }
        if (body.periodicity() == Periodicity.ANNUAL && (body.annualMonth() == null || body.annualMonth() < 1 || body.annualMonth() > 12)) {
            throw invalid();
        }
    }

    private BadRequestException invalid() {
        return new BadRequestException(INVALID, messageService.getMessage(INVALID));
    }

    private static LocalDate firstDay(LocalDate date) {
        return date == null ? null : date.withDayOfMonth(1);
    }

    private static String text(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String upperOrNull(String value) {
        return text(value) == null ? null : text(value).toUpperCase(Locale.ROOT);
    }

    private static boolean tooLong(String value, int max) {
        return value != null && value.strip().length() > max;
    }
}
