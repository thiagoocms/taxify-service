package br.com.cshub.taxify.dto.obligation;

import br.com.cshub.taxify.enumerated.HolidayScope;

import java.time.LocalDate;
import java.util.UUID;

/** A holiday of the platform calendar (FM-RN-05). {@code uf} only for scope UF, {@code cityCode} (IBGE) only for scope CITY. */
public record HolidayDTO(UUID id, LocalDate date, HolidayScope scope, String uf, String cityCode, String name,
                         String sourceReference) {
}
