package br.com.cshub.taxify.service.obligation;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.domain.obligation.ObligationType;
import br.com.cshub.taxify.dto.obligation.ObligationTypeDTO;
import br.com.cshub.taxify.enumerated.ObligationTypeStatus;
import br.com.cshub.taxify.mapper.ObligationTypeMapper;
import br.com.cshub.taxify.repository.ObligationTypeRepository;
import br.com.cshub.taxify.validation.ObligationTypeValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.AuditorAware;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

/**
 * The obligation catalog (FM-RN-01, spec 2026-11-30-fechamento-mes-etapas-4-a-6): the platform registers entries as
 * {@code DRAFT} with their source, edits them, and confirms them; changing a confirmed entry makes a new draft version, and
 * confirming it ends the older one the month before. The firms only read the confirmed entries in force. Not on the CRUD
 * base: the contract has the version and the confirmation instead of a generic update and delete - the validation is the
 * base's.
 */
@Service
public class ObligationTypeService {

    private static final Logger log = LoggerFactory.getLogger(ObligationTypeService.class);

    private final ObligationTypeRepository repository;
    private final ObligationTypeMapper mapper;
    private final ObligationTypeValidation validation;
    private final MonthClosingAccess access;
    private final AuditorAware<String> auditorAware;
    private final CurrentUserService currentUserService;
    private final Clock clock;

    public ObligationTypeService(ObligationTypeRepository repository, ObligationTypeMapper mapper,
                                 ObligationTypeValidation validation,
                                 MonthClosingAccess access, AuditorAware<String> auditorAware,
                                 CurrentUserService currentUserService, Clock clock) {
        this.currentUserService = currentUserService;
        this.repository = repository;
        this.mapper = mapper;
        this.validation = validation;
        this.access = access;
        this.auditorAware = auditorAware;
        this.clock = clock;
    }

    /** Console: every version of every code, whatever its status. */
    @Transactional(readOnly = true)
    public List<ObligationTypeDTO> listAll() {
        return repository.findByDeletedIsFalseOrderByCodeAscVersionDesc().stream().map(mapper::toModel).toList();
    }

    @Transactional(readOnly = true)
    public ObligationTypeDTO get(UUID id) {
        return mapper.toModel(validation.checkExist(id));
    }

    /** What a logged-in firm user reads: the confirmed entries in force, while the month closing is on (404 otherwise). */
    public List<ObligationTypeDTO> catalogForFirms() {
        access.requireEnabled();
        return confirmedInForce();
    }

    /** The confirmed entries in force this month. */
    @Transactional(readOnly = true)
    public List<ObligationTypeDTO> confirmedInForce() {
        YearMonth now = YearMonth.now(clock);
        return repository.findByStatusAndDeletedIsFalseOrderByCodeAscVersionDesc(ObligationTypeStatus.CONFIRMED).stream()
                .filter(type -> type.isInForceIn(now)).map(mapper::toModel).toList();
    }

    /** A new code: version 1, draft. */
    @Transactional
    public ObligationTypeDTO create(ObligationTypeDTO body) {
        ObligationTypeDTO definition = validation.checkDefinition(body);
        validation.checkCodeIsNew(definition.code());
        return mapper.toModel(repository.save(mapper.toEntity(definition)));
    }

    /**
     * A draft is changed in place; a confirmed entry (the newest of its code) yields the next version as a draft - which
     * has to start after the one it replaces - and the old one keeps valid until the new one is confirmed.
     */
    @Transactional
    public ObligationTypeDTO update(UUID id, ObligationTypeDTO body) {
        ObligationType current = validation.checkExist(id);
        ObligationTypeDTO definition = validation.checkDefinition(body);
        validation.checkSameCode(current, definition);
        if (current.getStatus() == ObligationTypeStatus.DRAFT) {
            mapper.merge(mapper.toTransient(definition), current);
            return mapper.toModel(repository.save(current));
        }
        validation.checkIsNewest(current);
        validation.checkStartsAfter(current, definition);
        return mapper.toModel(repository.save(mapper.newVersion(current, definition)));
    }

    /** DRAFT to CONFIRMED; the confirmed versions it replaces end the month before it starts (FM-RN-01). */
    @Transactional
    public ObligationTypeDTO confirm(UUID id) {
        ObligationType draft = validation.checkExist(id);
        validation.checkDraft(draft);
        String by = auditorAware.getCurrentAuditor().orElse("system");
        String byUserId = currentUserService.getCurrentUser().map(user -> user.getId().toString()).orElse(null);
        YearMonth lastOfPredecessor = YearMonth.from(draft.getValidFrom()).minusMonths(1);
        validation.checkConfirmable(draft).forEach(previous -> previous.endAt(lastOfPredecessor));
        draft.confirm(by, LocalDateTime.now(clock));
        repository.save(draft);
        log.info("obligation-type.confirm id={} code={} version={} byUserId={}", draft.getId(), draft.getCode(),
                draft.getVersion(), byUserId);
        return mapper.toModel(draft);
    }
}
