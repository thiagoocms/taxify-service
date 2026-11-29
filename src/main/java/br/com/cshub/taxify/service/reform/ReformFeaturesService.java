package br.com.cshub.taxify.service.reform;

import br.com.cshub.taxify.domain.feature.FeatureKeys;
import br.com.cshub.taxify.domain.reform.stock.StockSurveyCalendar;
import br.com.cshub.taxify.dto.reform.ReformFeaturesDTO;
import br.com.cshub.taxify.service.feature.FeatureService;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * CE-RN-15: which "Reforma Tributária" features are on, for the front's menu. Kept for one release next to
 * {@code GET /features/me} (spec 2026-11-29-rollout-funcionalidades-mvp, ROM-RN-12): both {@code enabled} are now the
 * features' evaluation for the session's user (the ceiling alone with the module off - no query, as before). The calendar
 * ({@code closed}, {@code closesOn}) is no flag and stays here.
 */
@Service
public class ReformFeaturesService {

    private final FeatureService featureService;
    private final Clock clock;

    public ReformFeaturesService(FeatureService featureService, Clock clock) {
        this.featureService = featureService;
        this.clock = clock;
    }

    public ReformFeaturesDTO features() {
        return new ReformFeaturesDTO(new ReformFeaturesDTO.StockCredit(featureService.isEnabledForCurrentUser(FeatureKeys.STOCK_CREDIT),
                StockSurveyCalendar.isClosed(LocalDateTime.now(clock)), StockSurveyCalendar.CLOSES_ON),
                new ReformFeaturesDTO.IbsCbsSimulation(featureService.isEnabledForCurrentUser(FeatureKeys.IBS_CBS_CALCULATOR)));
    }
}
