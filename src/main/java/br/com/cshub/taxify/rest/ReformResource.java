package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.reform.IbsCbsRateReferenceDTO;
import br.com.cshub.taxify.dto.reform.IbsCbsRatesDTO;
import br.com.cshub.taxify.dto.reform.IbsCbsSimulationDTO;
import br.com.cshub.taxify.dto.reform.IbsCbsSimulationRequestDTO;
import br.com.cshub.taxify.dto.reform.ReformFeaturesDTO;
import br.com.cshub.taxify.enumerated.Permission;
import br.com.cshub.taxify.security.ReadOnlyOperation;
import br.com.cshub.taxify.security.RequiresPermission;
import br.com.cshub.taxify.service.reform.IbsCbsRateService;
import br.com.cshub.taxify.service.reform.IbsCbsSimulationService;
import br.com.cshub.taxify.service.reform.ReformFeaturesService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Reforma Tributária, what every logged-in firm user reads (any profile; also in trial and in a blocked firm - only
 * GETs): the features that are on (CE-RN-15) and the IBS/CBS reference rates per year with the warnings (F1a-0,
 * AL-RN-06). Also the Calculadora de IBS/CBS (spec 2026-11-28): a POST that only reads, for INVOICES_VIEW or
 * TAX_ASSESSMENT_VIEW (CA-RN-12), allowed in a blocked firm (nothing is written, CA-RN-10).
 */
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/reform")
public class ReformResource {

    private final IbsCbsRateService rateService;
    private final ReformFeaturesService featuresService;
    private final IbsCbsSimulationService simulationService;

    public ReformResource(IbsCbsRateService rateService, ReformFeaturesService featuresService,
                          IbsCbsSimulationService simulationService) {
        this.rateService = rateService;
        this.featuresService = featuresService;
        this.simulationService = simulationService;
    }

    /** What the "Reforma Tributária" menu shows. */
    @GetMapping("/features")
    public ResponseEntity<ReformFeaturesDTO> features() {
        return ResponseEntity.ok(featuresService.features());
    }

    /** Every year and status (the reference with its status badge) and the warnings of AL-RN-05. */
    @GetMapping("/ibs-cbs-rates")
    public ResponseEntity<IbsCbsRatesDTO<IbsCbsRateReferenceDTO>> ibsCbsRates() {
        return ResponseEntity.ok(rateService.referenceList());
    }

    /** Simulates IBS/CBS of one operation with the memória de cálculo; 404 with the flag off (CA-RN-01). */
    @RequiresPermission({Permission.INVOICES_VIEW, Permission.TAX_ASSESSMENT_VIEW})
    @ReadOnlyOperation
    @PostMapping("/ibs-cbs-simulations")
    public ResponseEntity<IbsCbsSimulationDTO> simulateIbsCbs(@RequestBody(required = false) IbsCbsSimulationRequestDTO body) {
        return ResponseEntity.ok(simulationService.simulate(body));
    }
}
