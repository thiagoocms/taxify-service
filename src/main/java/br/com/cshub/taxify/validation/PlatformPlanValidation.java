package br.com.cshub.taxify.validation;

import br.com.cshub.taxify.common.AbstractCrudValidation;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.platformplan.PlatformPlan;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.mapper.PlatformPlanMapper;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.PlatformPlanRepository;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The plan's own fields in the console (CC-RN-01): a unique, immutable code (upper case, letters, digits, {@code _} and
 * {@code -}, up to 40), a name of up to 150, a description of up to 1000 and a visibility; the private firms must exist.
 * Each refusal has its code; the field at fault goes in {@code invalidField} at the top of the body.
 */
@Component
public class PlatformPlanValidation extends AbstractCrudValidation<PlatformPlan, UUID> {

    public static final String NOT_FOUND = "error.platform.plan.not.found";
    static final String INVALID = "error.platform.plan.invalid";
    static final String CODE_EXISTS = "error.platform.plan.code.exists";
    static final String FIRM_INVALID = "error.platform.plan.firm.invalid";
    static final String IN_USE = "error.platform.plan.in.use";
    private static final Pattern CODE = Pattern.compile("[A-Z0-9][A-Z0-9_-]{0," + (PlatformPlan.CODE_MAX - 1) + "}");

    private final PlatformPlanRepository planRepository;
    private final AccountingFirmRepository firmRepository;
    private final PlatformPlanMapper mapper;

    public PlatformPlanValidation(PlatformPlanRepository repository, AccountingFirmRepository firmRepository,
                                  PlatformPlanMapper mapper, MessageService messageService) {
        super(repository, messageService);
        setMessageNotFound(NOT_FOUND);
        this.planRepository = repository;
        this.firmRepository = firmRepository;
        this.mapper = mapper;
    }

    /** Creation: the code normalized to upper case, valid and never used (deleted plans included). */
    @Override
    protected void checkOwnerFieldsToCreate(PlatformPlan entity) {
        String code = entity.getCode() == null ? null : entity.getCode().strip().toUpperCase(Locale.ROOT);
        if (code == null || !CODE.matcher(code).matches()) {
            throw invalid("code");
        }
        entity.setCode(code);
        entity.setDeleted(false);
        if (planRepository.existsByCode(code)) {
            throw codeExists();
        }
    }

    /** Update: the stored plan (the service locked it) takes the editable fields of the body; the code is kept. */
    @Override
    protected PlatformPlan checkUpdateConsistence(UUID id, PlatformPlan toUpdateEntity) {
        PlatformPlan persisted = planRepository.findFirstByIdAndDeletedIsFalse(id).orElseThrow(this::notFound);
        mapper.merge(toUpdateEntity, persisted);
        return persisted;
    }

    @Override
    protected void checkMandatoryFields(PlatformPlan entity) {
        if (entity.getName() == null || entity.getName().isBlank() || entity.getName().length() > PlatformPlan.NAME_MAX) {
            throw invalid("name");
        }
        if (entity.getDescription() != null && entity.getDescription().length() > PlatformPlan.DESCRIPTION_MAX) {
            throw invalid("description");
        }
        if (entity.getVisibility() == null) {
            throw invalid("visibility");
        }
    }

    /** {@code PUT /firms}: every id is a firm in use; the first unknown one goes in {@code firmId}. */
    public Set<UUID> checkFirms(List<UUID> firmIds) {
        if (firmIds == null) {
            throw invalid("firmIds");
        }
        if (firmIds.stream().anyMatch(Objects::isNull)) {
            throw firmInvalid(null);
        }
        Set<UUID> wanted = new LinkedHashSet<>(firmIds);
        if (wanted.isEmpty()) {
            return wanted;
        }
        Set<UUID> existing = firmRepository.findAllById(wanted).stream()
                .filter(firm -> !firm.isDeleted())
                .map(AccountingFirm::getId)
                .collect(Collectors.toSet());
        for (UUID id : wanted) {
            if (!existing.contains(id)) {
                throw firmInvalid(id);
            }
        }
        return wanted;
    }

    public ResourceNotFoundException notFound() {
        return new ResourceNotFoundException(NOT_FOUND, messageService.getMessage(NOT_FOUND));
    }

    public ConflictException codeExists() {
        return new ConflictException(CODE_EXISTS, messageService.getMessage(CODE_EXISTS));
    }

    public ConflictException inUse(long subscriptions) {
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("subscriptionsCount", subscriptions);
        return new ConflictException(IN_USE, messageService.getMessage(IN_USE), extras);
    }

    public BadRequestException invalid(String field) {
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("invalidField", field);
        return new BadRequestException(INVALID, messageService.getMessage(INVALID), extras);
    }

    private BadRequestException firmInvalid(UUID firmId) {
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("firmId", firmId);
        return new BadRequestException(FIRM_INVALID, messageService.getMessage(FIRM_INVALID), extras);
    }
}
