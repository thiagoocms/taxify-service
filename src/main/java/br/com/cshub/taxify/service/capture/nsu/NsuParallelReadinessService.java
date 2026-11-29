package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.PlatformAdminService;
import br.com.cshub.taxify.config.SiegNsuProperties;
import br.com.cshub.taxify.repository.FirmCaptureProviderRepository.Row;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Whether a firm's parallel may end by the criterion (N2-RN-08): {@code streakDays} days in a row passed, at least
 * {@code requiredDays} (30 for the platform firm - the CS Hub, NSU-RN-14 - and {@code TAXIFY_SIEG_NSU_EXIT_REQUIRED_DAYS}
 * for the others) and crossing a month turn (P-N2-11). Until the daily check exists (B-N2-02) no day has passed: the
 * streak is 0 and only an {@code OVERRIDE} ends the parallel.
 */
@Service
public class NsuParallelReadinessService {

    static final int PLATFORM_FIRM_REQUIRED_DAYS = 30;

    /** The criterion of a firm today. {@code failingChecks}: the checks of the last day that failed ({@code C1}...). */
    public record Readiness(boolean ready, int streakDays, int requiredDays, boolean crossesMonthTurn,
                            List<String> failingChecks) {
    }

    private final SiegNsuProperties properties;
    private final PlatformAdminService platformAdminService;

    public NsuParallelReadinessService(SiegNsuProperties properties, PlatformAdminService platformAdminService) {
        this.properties = properties;
        this.platformAdminService = platformAdminService;
    }

    public int requiredDays(UUID firmId) {
        return platformAdminService.isPlatformFirm(firmId) ? PLATFORM_FIRM_REQUIRED_DAYS : properties.getExitRequiredDays();
    }

    public Readiness readinessOf(UUID firmId, Row row) {
        return new Readiness(false, 0, requiredDays(firmId), false, List.of());
    }
}
