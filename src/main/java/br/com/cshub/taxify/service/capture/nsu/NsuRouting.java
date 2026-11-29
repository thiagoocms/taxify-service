package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.domain.capture.nsu.NsuReach;
import br.com.cshub.taxify.domain.capture.nsu.ReadFailure;
import br.com.cshub.taxify.enumerated.ReadFailureReason;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlEnvelope;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Where one XML of the cursor goes (NSU-RN-03, 04, 17, 23, 36) - pure, no I/O:
 * <ul>
 *   <li>CF-e, another model and an unreadable file are only counted;</li>
 *   <li>a document without a reference date is a parse error (NSU-RN-25); one older than the reach is discarded
 *       ({@code TOO_OLD}); otherwise it goes to every active company of the firm among its participants
 *       ({@code STORE}), and to none = {@code UNMATCHED} (discarded in memory);</li>
 *   <li>an event goes to the companies of its author, of the issuer in its key and to the ones that already hold the
 *       key ({@code EVENT}); an old event only to the holders ({@code OLD_EVENT}, applied whatever the date) and,
 *       with no holder, is discarded ({@code TOO_OLD}) - never kept waiting (NSU-RN-23).</li>
 * </ul>
 */
public final class NsuRouting {

    public enum Outcome { STORE, EVENT, OLD_EVENT, UNMATCHED, TOO_OLD, CFE, UNSUPPORTED, UNSUPPORTED_CTE_OS, UNREADABLE }

    /** {@code failure}: only on {@code UNREADABLE} (N2-RN-29, 30) - the reason and root element of the file. */
    public record Decision(Outcome outcome, Set<UUID> companies, ReadFailure failure) {
        public Decision {
            companies = Set.copyOf(companies);
        }

        public Decision(Outcome outcome, Set<UUID> companies) {
            this(outcome, companies, null);
        }

        static Decision of(Outcome outcome) {
            return new Decision(outcome, Set.of(), null);
        }

        static Decision unreadable(ReadFailureReason reason, String rootElement) {
            return new Decision(Outcome.UNREADABLE, Set.of(), ReadFailure.of(reason, rootElement));
        }
    }

    /** The active companies of one firm by the digits of their document (one query per tick, no N+1). */
    public static final class FirmCompanies {
        private final Map<String, Set<UUID>> byDocument = new HashMap<>();

        public FirmCompanies add(String documentDigits, UUID companyId) {
            if (documentDigits != null && !documentDigits.isBlank() && companyId != null) {
                byDocument.computeIfAbsent(documentDigits, key -> new HashSet<>()).add(companyId);
            }
            return this;
        }

        public Set<UUID> of(Collection<String> documents) {
            Set<UUID> companies = new HashSet<>();
            for (String document : documents) {
                if (document != null) {
                    companies.addAll(byDocument.getOrDefault(document, Set.of()));
                }
            }
            return companies;
        }

        public boolean isEmpty() {
            return byDocument.isEmpty();
        }

        public Set<UUID> all() {
            Set<UUID> all = new HashSet<>();
            byDocument.values().forEach(all::addAll);
            return all;
        }
    }

    private NsuRouting() {
    }

    /** @param holdersOfKey the companies of the firm that already have a document with the envelope's key */
    public static Decision route(FiscalXmlEnvelope envelope, NsuReach reach, FirmCompanies companies, Set<UUID> holdersOfKey) {
        switch (envelope.kind()) {
            case CFE:
                return Decision.of(Outcome.CFE);
            case UNSUPPORTED:
                return Decision.of(envelope.cteOs() ? Outcome.UNSUPPORTED_CTE_OS : Outcome.UNSUPPORTED);
            case UNREADABLE:
                return Decision.unreadable(envelope.failure() == null ? ReadFailureReason.NOT_XML : envelope.failure(),
                        envelope.rootElement());
            case EVENT:
                return event(envelope, reach, companies, holdersOfKey);
            default:
                break;
        }
        if (envelope.reference() == null) {
            return Decision.unreadable(ReadFailureReason.DOCUMENT_WITHOUT_DATE, envelope.rootElement());
        }
        if (reach.isTooOld(envelope.reference())) {
            return Decision.of(Outcome.TOO_OLD);
        }
        Set<UUID> targets = companies.of(envelope.participants());
        return targets.isEmpty() ? Decision.of(Outcome.UNMATCHED) : new Decision(Outcome.STORE, targets);
    }

    private static Decision event(FiscalXmlEnvelope envelope, NsuReach reach, FirmCompanies companies, Set<UUID> holders) {
        if (envelope.accessKey() == null) {
            return Decision.unreadable(ReadFailureReason.EVENT_WITHOUT_KEY, envelope.rootElement());
        }
        if (envelope.reference() == null) {
            return Decision.unreadable(ReadFailureReason.EVENT_WITHOUT_DATE, envelope.rootElement());
        }
        if (reach.isTooOld(envelope.reference())) {
            return holders.isEmpty() ? Decision.of(Outcome.TOO_OLD) : new Decision(Outcome.OLD_EVENT, holders);
        }
        Set<String> documents = new HashSet<>(envelope.participants());
        if (envelope.keyIssuerCnpj() != null) {
            documents.add(envelope.keyIssuerCnpj());
        }
        Set<UUID> targets = companies.of(documents);
        targets.addAll(holders);
        return targets.isEmpty() ? Decision.of(Outcome.UNMATCHED) : new Decision(Outcome.EVENT, targets);
    }
}
