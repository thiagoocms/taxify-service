package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.obligation.CalendarHoliday;
import br.com.cshub.taxify.enumerated.HolidayScope;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface CalendarHolidayRepository extends AbstractJpaRepository<CalendarHoliday, UUID> {

    List<CalendarHoliday> findByDateBetweenAndDeletedIsFalseOrderByDateAsc(LocalDate from, LocalDate to);

    Optional<CalendarHoliday> findByDateAndScopeAndUfAndCityCodeAndDeletedIsFalse(LocalDate date, HolidayScope scope, String uf,
                                                                                  String cityCode);
}
