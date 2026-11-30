package br.com.cshub.taxify.dto.obligation;

import br.com.cshub.taxify.enumerated.DueRule;
import br.com.cshub.taxify.enumerated.NonBusinessDayRule;
import br.com.cshub.taxify.enumerated.ObligationKind;
import br.com.cshub.taxify.enumerated.ObligationMode;
import br.com.cshub.taxify.enumerated.ObligationTypeStatus;
import br.com.cshub.taxify.enumerated.Periodicity;
import br.com.cshub.taxify.enumerated.TaxRegime;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * A catalog entry (FM-RN-01), in and out. {@code validFrom}/{@code validTo} are competences ({@code AAAA-MM}) written as the
 * first day of the month. {@code id}, {@code version}, {@code status} and the confirmation fields only come out: the
 * platform never sets them.
 */
public record ObligationTypeDTO(
        UUID id,
        String code,
        Integer version,
        String name,
        ObligationKind kind,
        Periodicity periodicity,
        Integer annualMonth,
        DueRule dueRule,
        Integer dueDay,
        Integer dueMonthOffset,
        NonBusinessDayRule nonBusinessDayRule,
        List<TaxRegime> regimes,
        String uf,
        String cityCode,
        String requiresStateRegistrationUf,
        ObligationMode defaultMode,
        String revenueCode,
        String sourceReference,
        String sourceUrl,
        LocalDate validFrom,
        LocalDate validTo,
        ObligationTypeStatus status,
        String confirmedBy,
        OffsetDateTime confirmedAt) {
}
