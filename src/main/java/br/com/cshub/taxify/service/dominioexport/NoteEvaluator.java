package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.domain.dominioexport.AccumulatorTable;
import br.com.cshub.taxify.domain.dominioexport.CfopResolution;
import br.com.cshub.taxify.domain.dominioexport.EntryCfopResolver;
import br.com.cshub.taxify.domain.dominioexport.ExclusionReason;
import br.com.cshub.taxify.domain.fiscalrule.ProductRules;
import br.com.cshub.taxify.enumerated.CompanyDocumentRole;
import br.com.cshub.taxify.enumerated.FiscalDocumentStatus;
import br.com.cshub.taxify.enumerated.ReviewStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * Decides, for one NF-e of the filter, whether it goes to the Domínio file or why not (DOM-RN-04/05) - the first reason of
 * {@link ExclusionReason}'s order - and resolves the entry CFOP of its items. Pure: the rules, the accumulators and the
 * switches come in; nothing is read here. A note goes only with <b>all</b> its items resolved (DOM-RN-05).
 */
public final class NoteEvaluator {

    /** One item and what the rules said about it. */
    public record EvaluatedItem(ItemRow item, CfopResolution resolution) {
    }

    /**
     * @param reason null = the note goes to the file
     * @param items  the resolved items; empty when the note was left out before the CFOPs were looked at
     * @param cfops  the distinct entry CFOPs of the items (only when every item resolved)
     */
    public record EvaluatedNote(NoteRow note, ExclusionReason reason, List<EvaluatedItem> items, SortedSet<String> cfops) {

        public boolean exportable() {
            return reason == null;
        }
    }

    private NoteEvaluator() {
    }

    public static EvaluatedNote evaluate(NoteRow note, List<ItemRow> items, ProductRules rules, AccumulatorTable accumulators,
                                         boolean includeDivergent, boolean accumulatorRequired) {
        ExclusionReason early = early(note, items, includeDivergent);
        if (early != null) {
            return new EvaluatedNote(note, early, List.of(), new TreeSet<>());
        }
        List<EvaluatedItem> evaluated = new ArrayList<>();
        ExclusionReason failure = null;
        for (ItemRow item : items) {
            CfopResolution resolution = EntryCfopResolver.resolve(rules, item.productCode(), note.supplierDocument(),
                    item.supplierCfop(), note.idDest());
            evaluated.add(new EvaluatedItem(item, resolution));
            if (!resolution.resolved() && (failure == null || resolution.failure().compareTo(failure) < 0)) {
                failure = resolution.failure();
            }
        }
        SortedSet<String> cfops = new TreeSet<>();
        if (failure == null) {
            evaluated.forEach(entry -> cfops.add(entry.resolution().entryCfop()));
            if (accumulatorRequired && cfops.stream().anyMatch(cfop -> accumulators.find(cfop).isEmpty())) {
                failure = ExclusionReason.SEM_ACUMULADOR;
            }
        }
        return new EvaluatedNote(note, failure, List.copyOf(evaluated), cfops);
    }

    /** The reasons that do not depend on the rules, in the order of DOM-RN-04. */
    private static ExclusionReason early(NoteRow note, List<ItemRow> items, boolean includeDivergent) {
        if (note.status() == FiscalDocumentStatus.CANCELED) {
            return ExclusionReason.CANCELADA;
        }
        if (note.companyRole() == CompanyDocumentRole.ISSUER) {
            return ExclusionReason.EMISSAO_PROPRIA;
        }
        if (items.isEmpty()) {
            return ExclusionReason.RESUMO_SEM_XML_COMPLETO;
        }
        if (!note.hasXmlFile()) {
            return ExclusionReason.SEM_XML;
        }
        if (note.reviewStatus() == ReviewStatus.DIVERGENT && !includeDivergent) {
            return ExclusionReason.DIVERGENTE;
        }
        return null;
    }
}
