package br.com.cshub.taxify.domain.stateportal;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Where a note of a state portal package goes (spec 2026-12-04, PES-RN-09), over the map of the request's firm
 * (PES-RN-07): one lookup per note, no query. A company of another firm is never in the map, so it never receives a note.
 */
public final class StatePortalRouter {

    public static final Set<String> MODELS = Set.of("55", "65");

    /** A company of the firm, by its CNPJ. */
    public record Candidate(UUID companyId, String name, boolean active, boolean inPlan, boolean inPortfolio, String uf) {
    }

    public enum Outcome { STORE, NOT_NFE, INACTIVE, NOT_IN_PLAN, NOT_IN_PORTFOLIO, NOT_REGISTERED }

    /** @param ufMismatch the issuer is stored but its UF is not the provider's (a warning, never a block) */
    public record Route(Outcome outcome, Candidate company, boolean ufMismatch) {
    }

    private final Map<String, Candidate> byCnpj;
    private final String providerUf;

    public StatePortalRouter(Map<String, Candidate> byCnpj, String providerUf) {
        this.byCnpj = Map.copyOf(byCnpj);
        this.providerUf = providerUf;
    }

    /** The companies of the map (for the names of the answer). */
    public java.util.Collection<Candidate> candidates() {
        return byCnpj.values();
    }

    /** PES-RN-09 (a) to (f), in this order. */
    public Route route(String model, String issuerCnpj) {
        if (model == null || !MODELS.contains(model)) {
            return new Route(Outcome.NOT_NFE, null, false);
        }
        Candidate company = issuerCnpj == null ? null : byCnpj.get(issuerCnpj);
        if (company == null) {
            return new Route(Outcome.NOT_REGISTERED, null, false);
        }
        if (!company.active()) {
            return new Route(Outcome.INACTIVE, null, false);
        }
        if (!company.inPlan()) {
            return new Route(Outcome.NOT_IN_PLAN, null, false);
        }
        if (!company.inPortfolio()) {
            // (e): the answer never says which company it is
            return new Route(Outcome.NOT_IN_PORTFOLIO, null, false);
        }
        boolean mismatch = providerUf != null && (company.uf() == null || !providerUf.equalsIgnoreCase(company.uf().strip()));
        return new Route(Outcome.STORE, company, mismatch);
    }

    /** PES-RN-11: an event goes to the issuer of its key (positions 7 to 20 of the NF-e key). */
    public Route routeEvent(String accessKey) {
        if (accessKey == null || accessKey.length() != 44) {
            return new Route(Outcome.NOT_NFE, null, false);
        }
        return route(accessKey.substring(20, 22), accessKey.substring(6, 20));
    }
}
