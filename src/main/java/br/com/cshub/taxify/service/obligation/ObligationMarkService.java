package br.com.cshub.taxify.service.obligation;

import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.obligation.CompanyObligation;
import br.com.cshub.taxify.dto.obligation.MonthClosingDTOs;
import br.com.cshub.taxify.enumerated.ObligationStatus;
import br.com.cshub.taxify.mapper.MonthClosingMapper;
import br.com.cshub.taxify.repository.CompanyObligationRepository;
import br.com.cshub.taxify.validation.CompanyValidation;
import br.com.cshub.taxify.validation.MonthClosingValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Marking an obligation (FM-RN-06, FM-RN-08): the only thing the board stores. {@code DONE} and {@code NOT_APPLICABLE} write the
 * marking with the catalog version and the deadline seen now; {@code PENDING} removes it, so the line goes back to being
 * calculated. The version read by the client has to be the stored one (409 with {@code currentVersion} otherwise), and the unique
 * key keeps one marking per company, obligation and month with two instances writing at once: the one that loses the insert
 * answers 409 too and the client rereads. A competence after the current month is refused. The log carries ids and codes,
 * never an amount.
 */
@Service
public class ObligationMarkService {

    private static final Logger log = LoggerFactory.getLogger(ObligationMarkService.class);

    private final MonthClosingAccess access;
    private final MonthClosingValidation validation;
    private final CompanyValidation companyValidation;
    private final ObligationLineService lineService;
    private final CompanyObligationRepository repository;
    private final MonthClosingMapper mapper;

    public ObligationMarkService(MonthClosingAccess access, MonthClosingValidation validation, CompanyValidation companyValidation,
                                 ObligationLineService lineService, CompanyObligationRepository repository, MonthClosingMapper mapper) {
        this.access = access;
        this.validation = validation;
        this.companyValidation = companyValidation;
        this.lineService = lineService;
        this.repository = repository;
        this.mapper = mapper;
    }

    @Transactional
    public MonthClosingDTOs.SheetObligation mark(UUID companyId, String obligationCode, String competenceText,
                                                 MonthClosingDTOs.MarkRequest body) {
        access.requireEnabled();
        YearMonth competence = validation.competenceOrPrevious(competenceText);
        validation.checkNotFuture(competence);
        MonthClosingValidation.Marking marking = validation.checkMarking(body);
        Company company = companyValidation.checkExist(companyId);
        ObligationLineService.Line line = lineOf(company, obligationCode, competence);

        Optional<CompanyObligation> stored = repository.findByCompanyIdAndObligationCodeAndCompetenceAndDeletedIsFalse(companyId,
                obligationCode, competence.atDay(1));
        if (marking.status() == ObligationStatus.PENDING) {
            stored.ifPresent(existing -> remove(existing, marking));
        } else {
            save(company, line, stored, marking);
        }
        log.info("month-closing.mark firm={} company={} obligation={} competence={} status={}", company.getAccountingFirm().getId(),
                companyId, obligationCode, competence, marking.status());
        return mapper.toSheetObligation(lineOf(company, obligationCode, competence));
    }

    // ------------------------------------------------------------------ internals

    private ObligationLineService.Line lineOf(Company company, String obligationCode, YearMonth competence) {
        ObligationLineService.Result result = lineService.linesOf(List.of(company), competence);
        if (!result.typesInForce().containsKey(obligationCode)) {
            throw validation.typeNotFound();
        }
        return result.lines().getOrDefault(company.getId(), List.of()).stream()
                .filter(line -> line.type().getCode().equals(obligationCode)).findFirst().orElseThrow(validation::notApplicable);
    }

    private void remove(CompanyObligation existing, MonthClosingValidation.Marking marking) {
        checkVersion(existing, marking.version());
        try {
            repository.delete(existing);
            repository.flush();
        } catch (ObjectOptimisticLockingFailureException e) {
            throw validation.conflict(null);
        }
    }

    private void save(Company company, ObligationLineService.Line line, Optional<CompanyObligation> stored,
                      MonthClosingValidation.Marking marking) {
        CompanyObligation target;
        if (stored.isPresent()) {
            target = stored.get();
            checkVersion(target, marking.version());
        } else {
            if (marking.version() != null) {
                throw validation.conflict(null);
            }
            target = new CompanyObligation(company.getAccountingFirm().getId(), company.getId(), line.type().getCode(), line.competence());
        }
        target.mark(marking.status(), marking.amount(), marking.doneAt(), marking.notes(), line.type().getId(),
                line.type().getVersion(), line.ruleDueDate());
        try {
            repository.saveAndFlush(target);
        } catch (DataIntegrityViolationException | ObjectOptimisticLockingFailureException e) {
            throw validation.conflict(null);
        }
    }

    private void checkVersion(CompanyObligation existing, Long sent) {
        if (sent == null || sent != existing.getVersion()) {
            throw validation.conflict(existing.getVersion());
        }
    }
}
