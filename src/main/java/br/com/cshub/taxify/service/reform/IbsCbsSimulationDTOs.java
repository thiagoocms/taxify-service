package br.com.cshub.taxify.service.reform;

import br.com.cshub.taxify.domain.reform.IbsCbsMath;
import br.com.cshub.taxify.domain.reform.IbsCbsRateValues;
import br.com.cshub.taxify.domain.reform.simulation.ClassCodeEvaluation;
import br.com.cshub.taxify.domain.reform.simulation.ClassCodeRow;
import br.com.cshub.taxify.domain.reform.simulation.ClassTableVersion;
import br.com.cshub.taxify.domain.reform.simulation.IbsCbsSimulation;
import br.com.cshub.taxify.domain.reform.simulation.NcmLookup;
import br.com.cshub.taxify.dto.reform.IbsCbsSimulationDTO.Classification;
import br.com.cshub.taxify.dto.reform.IbsCbsSimulationDTO.NcmInfo;
import br.com.cshub.taxify.dto.reform.IbsCbsSimulationDTO.Rate;
import br.com.cshub.taxify.dto.reform.IbsCbsSimulationDTO.Tax;
import br.com.cshub.taxify.dto.reform.IbsCbsSimulationDTO.Totals;
import br.com.cshub.taxify.enumerated.ClassCodeSituation;
import br.com.cshub.taxify.enumerated.OfficialTableSituation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;

/**
 * The numeric parts of the simulation's answer (section 5): rates and reductions with 4 places (the effective rate
 * HALF_UP, display only - CA-RN-07), amounts with 2. Only shapes the numbers of {@link IbsCbsSimulation}.
 */
final class IbsCbsSimulationDTOs {

    private static final int RATE_PLACES = 4;

    private IbsCbsSimulationDTOs() {
    }

    static Rate rate(int year, IbsCbsRateValues rate) {
        if (rate == null) {
            return null;
        }
        return new Rate(year, rate.status(), percent(rate.cbsRate()), percent(rate.ibsStateRate()),
                percent(rate.ibsMunicipalRate()), rate.legalBasis(), rate.sourceUrl());
    }

    /** Without cClassTrib: {@code {situation: NOT_INFORMED, cst: "000"}} (CA-RN-06). */
    static Classification classification(IbsCbsSimulation simulation) {
        ClassCodeEvaluation evaluation = simulation.classification();
        if (evaluation.situation() == ClassCodeSituation.NOT_INFORMED) {
            return new Classification(ClassCodeSituation.NOT_INFORMED, null, IbsCbsMath.FULL_CST, null, null, null, null,
                    null, null, null, null, null, null);
        }
        ClassTableVersion table = evaluation.citedTable();
        String label = table == null ? null : table.versionLabel();
        LocalDate publishedOn = table == null ? null : table.publishedOn();
        String sourceUrl = table == null ? null : table.sourceUrl();
        OfficialTableSituation tableSituation = evaluation.activeTable() == null
                ? OfficialTableSituation.NO_TABLE : evaluation.activeTable().situation();
        ClassCodeRow row = evaluation.row();
        if (row == null) {
            return new Classification(evaluation.situation(), evaluation.classCode(), null, null, null, null, null, null,
                    null, label, publishedOn, sourceUrl, tableSituation);
        }
        return new Classification(evaluation.situation(), evaluation.classCode(), row.cst(), row.cstDescription(),
                row.description(), row.validFrom(), row.validTo(), percent(row.ibsReduction()), percent(row.cbsReduction()),
                label, publishedOn, sourceUrl, tableSituation);
    }

    static NcmInfo ncm(NcmLookup ncm) {
        return new NcmInfo(ncm.situation(), ncm.code(), ncm.description(), ncm.tableVersionLabel());
    }

    static List<Tax> taxes(IbsCbsSimulation simulation) {
        return simulation.taxes().stream()
                .map(line -> new Tax(line.tax(), line.base(), percent(line.nominalRate()), percent(line.reduction()),
                        percent(line.effectiveRate()), line.amount()))
                .toList();
    }

    static Totals totals(IbsCbsSimulation.Totals totals) {
        if (totals == null) {
            return null;
        }
        return new Totals(totals.cbsAmount(), totals.ibsStateAmount(), totals.ibsMunicipalAmount(), totals.ibsAmount(),
                totals.totalAmount());
    }

    private static BigDecimal percent(BigDecimal value) {
        return value == null ? null : value.setScale(RATE_PLACES, RoundingMode.HALF_UP);
    }
}
