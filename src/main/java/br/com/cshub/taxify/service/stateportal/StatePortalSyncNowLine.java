package br.com.cshub.taxify.service.stateportal;

import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.stateportal.StateOutboundProviderRegistry;
import br.com.cshub.taxify.dto.capture.SyncNowSourceDTO;
import br.com.cshub.taxify.enumerated.SyncNowNotApplicableReason;
import br.com.cshub.taxify.enumerated.SyncNowSource;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * The state portal line of "Sincronizar agora" (spec 2026-12-04, PES-RN-04): the Taxify never reaches the e-Fisco by
 * itself, so the line is always NOT_APPLICABLE - ASSISTED_ONLY when the company's UF has a provider, else the UF's
 * reason. No line when the import is off for the firm (the answer keeps its four lines).
 */
@Component
public class StatePortalSyncNowLine {

    private final StatePortalAccess access;
    private final StateOutboundProviderRegistry registry;

    public StatePortalSyncNowLine(StatePortalAccess access, StateOutboundProviderRegistry registry) {
        this.access = access;
        this.registry = registry;
    }

    public Optional<SyncNowSourceDTO> line(Company company) {
        if (company.getAccountingFirm() == null || !access.importEnabledFor(company.getAccountingFirm().getId())) {
            return Optional.empty();
        }
        StateOutboundProviderRegistry.Resolution resolution = registry.resolve(company.getUf());
        SyncNowNotApplicableReason reason = resolution.applies() ? SyncNowNotApplicableReason.ASSISTED_ONLY
                : SyncNowNotApplicableReason.valueOf(resolution.reason().name());
        return Optional.of(SyncNowSourceDTO.notApplicable(SyncNowSource.STATE_PORTAL, reason, null));
    }
}
