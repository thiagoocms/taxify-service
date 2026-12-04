package br.com.cshub.taxify.service.stateportal;

import br.com.cshub.taxify.domain.stateportal.StatePortalImportTotals;

import java.util.UUID;

/** 6.9: what the import asks of the collector when the extension sends a ZIP with {@code X-Taxify-Collection-Run}. */
public interface StatePortalRunLink {

    /** The run exists in the firm and is still active; otherwise 404 (another firm's run never answers). */
    void requireActive(UUID firmId, UUID runId);

    /** The counts of an accepted import add to the run; a failed one marks the run's import failure (6.11). */
    void recordImport(UUID firmId, UUID runId, StatePortalImportTotals totals, boolean accepted);
}
