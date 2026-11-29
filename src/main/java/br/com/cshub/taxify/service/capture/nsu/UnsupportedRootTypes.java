package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.config.SiegNsuProperties;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.Set;

/**
 * N2-RN-34: the root elements of the XMLs the Taxify knows it does not support (they count as {@code unsupported_other}
 * instead of a read failure and are never reprocessed). The list in the code is approved by the PO once the
 * classification of the read failures shows what they are (D-N2-02) - it is empty until then. The hypotheses to confirm
 * are the MDF-e ({@code mdfeProc}), the summaries ({@code resNFe}, {@code resEvento}) and the NFS-e or MDF-e events.
 * {@code TAXIFY_SIEG_NSU_UNSUPPORTED_ROOTS} adds to it without a deploy.
 */
@Component
public class UnsupportedRootTypes {

    /** Approved by the PO (none yet). */
    static final Set<String> KNOWN = Set.of();

    private final Set<String> roots = new HashSet<>(KNOWN);

    public UnsupportedRootTypes(SiegNsuProperties properties) {
        properties.getUnsupportedRoots().stream().map(String::strip).filter(root -> !root.isEmpty()).forEach(roots::add);
    }

    public boolean contains(String rootElement) {
        return rootElement != null && roots.contains(rootElement);
    }
}
