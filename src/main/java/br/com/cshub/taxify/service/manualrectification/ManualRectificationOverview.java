package br.com.cshub.taxify.service.manualrectification;

import br.com.cshub.taxify.domain.fiscaldocument.FiscalDocument;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import br.com.cshub.taxify.domain.fiscalrule.ProductRules;
import br.com.cshub.taxify.domain.manualrectification.ManualFieldValue;
import br.com.cshub.taxify.domain.manualrectification.ManualRectificationField;
import br.com.cshub.taxify.repository.ManualRectificationFieldRepository;
import br.com.cshub.taxify.repository.ProductFiscalRuleRepository;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The manual flags the screens add to what they list (spec 2026-12-30, 6.4): per note on a page of the list and per item of
 * one note - one query of the manual fields by {@code document_id in (...)} (and one of the rules, only when some note of the
 * page has a manual field), never one per note.
 */
@Component
public class ManualRectificationOverview {

    /** The manual fields of a note and how many diverge from the rule of now (MR-RN-22). */
    public record NoteFlags(int fields, int conflicts) {
        public static final NoteFlags NONE = new NoteFlags(0, 0);

        public boolean manual() {
            return fields > 0;
        }
    }

    /** The flags of an item of a note. */
    public record ItemFlags(boolean manual, boolean conflict) {
        public static final ItemFlags NONE = new ItemFlags(false, false);
    }

    private final ManualRectificationFieldRepository fields;
    private final ProductFiscalRuleRepository rules;

    public ManualRectificationOverview(ManualRectificationFieldRepository fields, ProductFiscalRuleRepository rules) {
        this.fields = fields;
        this.rules = rules;
    }

    /** The flags of each note of a page (a note without manual fields is absent from the map). */
    public Map<UUID, NoteFlags> ofNotes(Collection<? extends FiscalDocument> notes) {
        Map<UUID, NoteFlags> flags = new HashMap<>();
        forEachField(notes, (note, field, conflict) -> flags.merge(note.getId(), new NoteFlags(1, conflict ? 1 : 0),
                (a, b) -> new NoteFlags(a.fields() + b.fields(), a.conflicts() + b.conflicts())));
        return flags;
    }

    /** The flags of each item (by number) of one note. */
    public Map<Integer, ItemFlags> ofItems(FiscalDocument note) {
        Map<Integer, ItemFlags> flags = new HashMap<>();
        forEachField(List.of(note), (doc, field, conflict) -> flags.merge(field.getItemNumber(), new ItemFlags(true, conflict),
                (a, b) -> new ItemFlags(true, a.conflict() || b.conflict())));
        return flags;
    }

    private interface FieldVisitor {
        void visit(FiscalDocument note, ManualRectificationField field, boolean conflict);
    }

    private void forEachField(Collection<? extends FiscalDocument> notes, FieldVisitor visitor) {
        if (notes.isEmpty()) {
            return;
        }
        Map<UUID, FiscalDocument> byId = new HashMap<>();
        notes.forEach(note -> byId.put(note.getId(), note));
        List<ManualRectificationField> found = fields.findOfDocuments(byId.keySet());
        if (found.isEmpty()) {
            return;
        }
        Map<UUID, ProductRules> rulesByCompany = new HashMap<>();
        for (ManualRectificationField field : found) {
            FiscalDocument note = byId.get(field.getDocumentId());
            ProductRules companyRules = rulesByCompany.computeIfAbsent(field.getCompanyId(),
                    id -> ProductRules.of(rules.findByCompany_IdAndDeletedIsFalse(id)));
            String idDest = note instanceof GoodsInvoice goods ? goods.getHeader().destinationType() : null;
            ManualFieldValue value = field.toValue();
            boolean conflict = companyRules.find(field.getProductCode(), ProductRules.supplierOf(note))
                    .map(rule -> value.conflictsWith(rule, idDest)).orElse(false);
            visitor.visit(note, field, conflict);
        }
    }
}
