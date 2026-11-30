package br.com.cshub.taxify.mapper;

import br.com.cshub.taxify.common.AbstractMapper;
import br.com.cshub.taxify.domain.obligation.ObligationType;
import br.com.cshub.taxify.dto.obligation.ObligationTypeDTO;
import br.com.cshub.taxify.enumerated.TaxRegime;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.List;

import static br.com.cshub.taxify.mapper.PlatformFeatureMapper.recife;

/** Catalog entry <-> DTO (FM-RN-01). {@code toEntity} makes version 1; a new version is made by {@link #newVersion}. */
@Component
public class ObligationTypeMapper extends AbstractMapper<ObligationType, ObligationTypeDTO> {

    @Override
    public ObligationType toEntity(ObligationTypeDTO source) {
        ObligationType entity = new ObligationType(source.code(), 1);
        merge(toTransient(source), entity);
        return entity;
    }

    /** A copy of the entry as the next version, still a draft, with the new values of the body (FM-RN-01). */
    public ObligationType newVersion(ObligationType previous, ObligationTypeDTO values) {
        ObligationType entity = new ObligationType(previous.getCode(), previous.getVersion() + 1);
        merge(toTransient(values), entity);
        return entity;
    }

    @Override
    public ObligationTypeDTO toModel(ObligationType source) {
        return new ObligationTypeDTO(source.getId(), source.getCode(), source.getVersion(), source.getName(), source.getKind(),
                source.getPeriodicity(), source.getAnnualMonth(), source.getDueRule(), source.getDueDay(),
                source.getDueMonthOffset(), source.getNonBusinessDayRule(),
                List.copyOf(source.regimeSet().stream().sorted().toList()), source.getUf(), source.getCityCode(),
                source.getRequiresStateRegistrationUf(), source.getDefaultMode(), source.getRevenueCode(),
                source.getSourceReference(), source.getSourceUrl(), source.getValidFrom(), source.getValidTo(), source.getStatus(),
                source.getConfirmedBy(), recife(source.getConfirmedAt()));
    }

    /** Copies the editable fields: never the code, the version, the status or the confirmation. */
    @Override
    public void merge(ObligationType source, ObligationType target) {
        target.setName(source.getName());
        target.setKind(source.getKind());
        target.setPeriodicity(source.getPeriodicity());
        target.setAnnualMonth(source.getAnnualMonth());
        target.setDueRule(source.getDueRule());
        target.setDueDay(source.getDueDay());
        target.setDueMonthOffset(source.getDueMonthOffset());
        target.setNonBusinessDayRule(source.getNonBusinessDayRule());
        target.setRegimeSet(source.regimeSet());
        target.setUf(source.getUf());
        target.setCityCode(source.getCityCode());
        target.setRequiresStateRegistrationUf(source.getRequiresStateRegistrationUf());
        target.setDefaultMode(source.getDefaultMode());
        target.setRevenueCode(source.getRevenueCode());
        target.setSourceReference(source.getSourceReference());
        target.setSourceUrl(source.getSourceUrl());
        target.setValidFrom(source.getValidFrom());
        target.setValidTo(source.getValidTo());
    }

    /** The checked body as an unsaved entity, the shape {@link #merge} reads. */
    public ObligationType toTransient(ObligationTypeDTO dto) {
        ObligationType entity = new ObligationType(dto.code(), dto.version() == null ? 1 : dto.version());
        entity.setName(dto.name());
        entity.setKind(dto.kind());
        entity.setPeriodicity(dto.periodicity());
        entity.setAnnualMonth(dto.annualMonth());
        entity.setDueRule(dto.dueRule());
        entity.setDueDay(dto.dueDay());
        entity.setDueMonthOffset(dto.dueMonthOffset() == null ? 1 : dto.dueMonthOffset());
        entity.setNonBusinessDayRule(dto.nonBusinessDayRule());
        entity.setRegimeSet(dto.regimes() == null || dto.regimes().isEmpty() ? EnumSet.noneOf(TaxRegime.class)
                : EnumSet.copyOf(dto.regimes()));
        entity.setUf(dto.uf());
        entity.setCityCode(dto.cityCode());
        entity.setRequiresStateRegistrationUf(dto.requiresStateRegistrationUf());
        entity.setDefaultMode(dto.defaultMode());
        entity.setRevenueCode(dto.revenueCode());
        entity.setSourceReference(dto.sourceReference());
        entity.setSourceUrl(dto.sourceUrl());
        entity.setValidFrom(dto.validFrom());
        entity.setValidTo(dto.validTo());
        return entity;
    }
}
