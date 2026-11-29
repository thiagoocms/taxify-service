package br.com.cshub.taxify.service.reform;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.domain.feature.FeatureKeys;
import br.com.cshub.taxify.domain.reform.IbsCbsRate;
import br.com.cshub.taxify.domain.reform.IbsCbsRateValues;
import br.com.cshub.taxify.domain.reform.simulation.ClassCodeCatalog;
import br.com.cshub.taxify.domain.reform.simulation.ClassCodeEvaluation;
import br.com.cshub.taxify.domain.reform.simulation.ClassCodeEvaluator;
import br.com.cshub.taxify.domain.reform.simulation.ClassCodeLookup;
import br.com.cshub.taxify.domain.reform.simulation.IbsCbsSimulation;
import br.com.cshub.taxify.domain.reform.simulation.IbsCbsSimulationInput;
import br.com.cshub.taxify.domain.reform.simulation.IbsCbsSimulator;
import br.com.cshub.taxify.domain.reform.simulation.NcmCatalog;
import br.com.cshub.taxify.domain.reform.simulation.NcmLookup;
import br.com.cshub.taxify.dto.reform.IbsCbsSimulationDTO;
import br.com.cshub.taxify.dto.reform.IbsCbsSimulationRequestDTO;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.repository.IbsCbsRateRepository;
import br.com.cshub.taxify.service.feature.FeatureService;
import br.com.cshub.taxify.validation.IbsCbsSimulationValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;

/**
 * Calculadora de IBS/CBS (spec 2026-11-28): checks the input (CA-RN-01 and 02), reads the year's rate row (one query,
 * no cache - a change made on one instance is valid on the other at the next simulation, CA-RN-10), asks the cClassTrib
 * catalog (CA-RN-04, its own signature query when the official table exists) and the NCM table (CA-RN-06), and hands
 * the numbers to the pure {@link IbsCbsSimulator}. Nothing is written (CA-RN-10). The log carries no amount, NCM or
 * memória text - only codes and counts (section 8). On or off by the feature {@code taxify.reform.ibs-cbs-calculator}
 * (spec 2026-11-29-rollout-funcionalidades-mvp): the ceiling TAXIFY_IBSCBS_SIMULATION_ENABLED and, with the module on,
 * the stage for the user's firm; off = 404 {@code error.reform.simulation.disabled} (ROM-RN-07).
 */
@Service
public class IbsCbsSimulationService {

    private static final Logger log = LoggerFactory.getLogger(IbsCbsSimulationService.class);

    private final FeatureService featureService;
    private final IbsCbsSimulationValidation validation;
    private final IbsCbsRateRepository rateRepository;
    private final ClassCodeCatalog classCodeCatalog;
    private final NcmCatalog ncmCatalog;
    private final IbsCbsSimulationTexts texts;
    private final CurrentUserService currentUserService;
    private final Clock clock;

    public IbsCbsSimulationService(FeatureService featureService, IbsCbsSimulationValidation validation,
                                   IbsCbsRateRepository rateRepository, ClassCodeCatalog classCodeCatalog,
                                   NcmCatalog ncmCatalog, IbsCbsSimulationTexts texts,
                                   CurrentUserService currentUserService, Clock clock) {
        this.featureService = featureService;
        this.validation = validation;
        this.rateRepository = rateRepository;
        this.classCodeCatalog = classCodeCatalog;
        this.ncmCatalog = ncmCatalog;
        this.texts = texts;
        this.currentUserService = currentUserService;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public IbsCbsSimulationDTO simulate(IbsCbsSimulationRequestDTO body) {
        if (!featureService.isEnabledForCurrentUser(FeatureKeys.IBS_CBS_CALCULATOR)) {
            throw validation.disabled();
        }
        try {
            IbsCbsSimulation simulation = run(validation.checkInput(body));
            log.info("reform.simulation.done year={} outcome={} reason={} resultType={} cst={} hasClassCode={} hasNcm={} userId={}",
                    simulation.input().year(), simulation.outcome(),
                    simulation.reasons().isEmpty() ? null : simulation.reasons().getFirst(), simulation.resultType(),
                    simulation.appliedCst(), simulation.input().classCode() != null, simulation.input().ncm() != null,
                    currentUserId());
            return toDto(simulation);
        } catch (BadRequestException e) {
            log.info("reform.simulation.invalid code={} userId={}", e.getCode(), currentUserId());
            throw e;
        }
    }

    private IbsCbsSimulation run(IbsCbsSimulationInput input) {
        IbsCbsRateValues rate = rateRepository.findFirstByIdAndDeletedIsFalse(input.year()).map(IbsCbsRate::values).orElse(null);
        ClassCodeLookup lookup = input.classCode() == null ? ClassCodeLookup.noTable() : classCodeCatalog.lookup(input.classCode());
        ClassCodeEvaluation classification = ClassCodeEvaluator.evaluate(input.classCode(), lookup, input.year(),
                input.operationDate());
        if (classification.requiresDate()) {
            throw validation.dateRequired(classification.periods());
        }
        NcmLookup ncm = input.ncm() == null ? NcmLookup.notInformed() : ncmCatalog.check(input.ncm(), input.referenceDate());
        return IbsCbsSimulator.simulate(input, rate, classification, ncm);
    }

    private IbsCbsSimulationDTO toDto(IbsCbsSimulation simulation) {
        IbsCbsSimulationInput input = simulation.input();
        return new IbsCbsSimulationDTO(input.year(), input.amount(), input.classCode(), input.ncm(), input.operationDate(),
                simulation.outcome(), texts.reasons(simulation), simulation.resultType(),
                IbsCbsSimulationDTOs.rate(input.year(), simulation.rate()),
                IbsCbsSimulationDTOs.classification(simulation), IbsCbsSimulationDTOs.ncm(simulation.ncm()),
                IbsCbsSimulationDTOs.taxes(simulation), IbsCbsSimulationDTOs.totals(simulation.totals()),
                texts.steps(simulation), texts.warnings(simulation), OffsetDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS));
    }

    /** From the token: no query just for the log (CA-RN-11). */
    private String currentUserId() {
        return currentUserService.currentUserIdClaim().orElse(null);
    }
}
