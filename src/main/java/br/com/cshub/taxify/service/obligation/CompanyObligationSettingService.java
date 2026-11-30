package br.com.cshub.taxify.service.obligation;

import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.obligation.CompanyObligationSetting;
import br.com.cshub.taxify.dto.obligation.ObligationSettingDTO;
import br.com.cshub.taxify.enumerated.ObligationTypeStatus;
import br.com.cshub.taxify.repository.CompanyObligationSettingRepository;
import br.com.cshub.taxify.repository.ObligationTypeRepository;
import br.com.cshub.taxify.validation.CompanyValidation;
import br.com.cshub.taxify.validation.MonthClosingValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

/**
 * The firm exceptions per company (FM-RN-03): {@code ALWAYS} makes an obligation enter, {@code NEVER} keeps it out, from a
 * competence on; no setting follows the catalog filters. Written by the firm ADMIN only (the route says so); a setting never
 * touches a marking already made. A {@code null} mode on the PUT removes the setting that starts at that competence.
 */
@Service
public class CompanyObligationSettingService {

    private static final Logger log = LoggerFactory.getLogger(CompanyObligationSettingService.class);

    private final MonthClosingAccess access;
    private final MonthClosingValidation validation;
    private final CompanyValidation companyValidation;
    private final CompanyObligationSettingRepository repository;
    private final ObligationTypeRepository typeRepository;

    public CompanyObligationSettingService(MonthClosingAccess access, MonthClosingValidation validation,
                                           CompanyValidation companyValidation, CompanyObligationSettingRepository repository,
                                           ObligationTypeRepository typeRepository) {
        this.access = access;
        this.validation = validation;
        this.companyValidation = companyValidation;
        this.repository = repository;
        this.typeRepository = typeRepository;
    }

    @Transactional(readOnly = true)
    public List<ObligationSettingDTO> list(UUID companyId) {
        access.requireEnabled();
        companyValidation.checkExist(companyId);
        return settingsOf(companyId);
    }

    @Transactional
    public List<ObligationSettingDTO> put(UUID companyId, ObligationSettingDTO body) {
        access.requireEnabled();
        Company company = companyValidation.checkExist(companyId);
        if (body == null || body.obligationCode() == null || body.obligationCode().isBlank()) {
            throw validation.typeNotFound();
        }
        String code = body.obligationCode().strip();
        boolean known = typeRepository.findByCodeAndDeletedIsFalseOrderByVersionDesc(code).stream()
                .anyMatch(type -> type.getStatus() == ObligationTypeStatus.CONFIRMED);
        if (!known) {
            throw validation.typeNotFound();
        }
        YearMonth from = validation.competenceOr(body.fromCompetence(), validation.currentMonth());
        var existing = repository.findByCompanyIdAndObligationCodeAndFromCompetenceAndDeletedIsFalse(companyId, code, from.atDay(1));
        if (body.mode() == null) {
            existing.ifPresent(repository::delete);
        } else if (existing.isPresent()) {
            existing.get().changeMode(body.mode());
        } else {
            save(new CompanyObligationSetting(company.getAccountingFirm().getId(), companyId, code, body.mode(), from));
        }
        repository.flush();
        log.info("month-closing.setting firm={} company={} obligation={} from={} mode={}", company.getAccountingFirm().getId(), companyId,
                code, from, body.mode());
        return settingsOf(companyId);
    }

    private void save(CompanyObligationSetting setting) {
        try {
            repository.saveAndFlush(setting);
        } catch (DataIntegrityViolationException e) {
            // two writers of the same (company, obligation, competence), e.g. a double click: the transaction is lost, the client rereads
            log.info("month-closing.setting.concurrent company={}", setting.getCompanyId());
            throw validation.settingConflict();
        }
    }

    private List<ObligationSettingDTO> settingsOf(UUID companyId) {
        return repository.findByCompanyIdAndDeletedIsFalseOrderByObligationCodeAscFromCompetenceAsc(companyId).stream()
                .map(setting -> new ObligationSettingDTO(setting.getObligationCode(), setting.getMode(),
                        setting.getFromCompetence().toString())).toList();
    }
}
