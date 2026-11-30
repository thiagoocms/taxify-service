package br.com.cshub.taxify.service.obligation;

import br.com.cshub.taxify.domain.obligation.CalendarHoliday;
import br.com.cshub.taxify.dto.obligation.HolidayDTO;
import br.com.cshub.taxify.repository.CalendarHolidayRepository;
import br.com.cshub.taxify.validation.HolidayValidation;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The platform holiday calendar (FM-RN-05): public data kept once a year, read by the deadline calculation. Born empty
 * (P-FM-02). A holiday is removed for good - the unique key (date, scope, UF, city) would otherwise block registering it again.
 */
@Service
public class HolidayService {

    private final CalendarHolidayRepository repository;
    private final HolidayValidation validation;

    public HolidayService(CalendarHolidayRepository repository, HolidayValidation validation) {
        this.repository = repository;
        this.validation = validation;
    }

    @Transactional(readOnly = true)
    public List<HolidayDTO> ofYear(Integer year) {
        int checked = validation.checkYear(year);
        return repository.findByDateBetweenAndDeletedIsFalseOrderByDateAsc(LocalDate.of(checked, 1, 1), LocalDate.of(checked, 12, 31))
                .stream().map(HolidayService::toDto).toList();
    }

    @Transactional
    public HolidayDTO create(HolidayDTO body) {
        HolidayDTO holiday = validation.check(body);
        String uf = holiday.uf() == null ? "" : holiday.uf();
        String city = holiday.cityCode() == null ? "" : holiday.cityCode();
        if (repository.findByDateAndScopeAndUfAndCityCodeAndDeletedIsFalse(holiday.date(), holiday.scope(), uf, city).isPresent()) {
            throw validation.duplicate();
        }
        try {
            return toDto(repository.saveAndFlush(new CalendarHoliday(holiday.date(), holiday.scope(), uf, city, holiday.name(),
                    holiday.sourceReference())));
        } catch (DataIntegrityViolationException e) {
            throw validation.duplicate();
        }
    }

    @Transactional
    public void delete(UUID id) {
        CalendarHoliday holiday = repository.findFirstByIdAndDeletedIsFalse(id).orElseThrow(validation::notFound);
        repository.delete(holiday);
    }

    private static HolidayDTO toDto(CalendarHoliday holiday) {
        return new HolidayDTO(holiday.getId(), holiday.getDate(), holiday.getScope(),
                holiday.getUf().isEmpty() ? null : holiday.getUf(), holiday.getCityCode().isEmpty() ? null : holiday.getCityCode(),
                holiday.getName(), holiday.getSourceReference());
    }
}
