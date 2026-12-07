package br.com.cshub.taxify.domain.dominioexport;

import java.util.Map;
import java.util.Optional;

/**
 * The accumulators that apply to one company (DOM-RN-12): the company's own mapping of an entry CFOP first, then the
 * firm's. Pure.
 */
public final class AccumulatorTable {

    /** The accumulator that applies to a CFOP and the scope it came from. */
    public record Accumulator(String code, AccumulatorScope scope) {
    }

    private final Map<String, String> company;
    private final Map<String, String> firm;

    /** Entry CFOP to code of the company's mappings, and the same for the firm's. */
    public AccumulatorTable(Map<String, String> company, Map<String, String> firm) {
        this.company = Map.copyOf(company);
        this.firm = Map.copyOf(firm);
    }

    public Optional<Accumulator> find(String entryCfop) {
        String own = company.get(entryCfop);
        if (own != null) {
            return Optional.of(new Accumulator(own, AccumulatorScope.COMPANY));
        }
        String shared = firm.get(entryCfop);
        return shared == null ? Optional.empty() : Optional.of(new Accumulator(shared, AccumulatorScope.FIRM));
    }
}
