package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.RequestIds;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.dominioexport.AccumulatorScope;
import br.com.cshub.taxify.domain.dominioexport.AccumulatorTable;
import br.com.cshub.taxify.domain.dominioexport.DominioAccumulatorMapping;
import br.com.cshub.taxify.domain.fiscalrule.ProductRules;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.Filter;
import br.com.cshub.taxify.enumerated.CompanyDocumentRole;
import br.com.cshub.taxify.enumerated.FiscalDocumentStatus;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.UnprocessableEntityException;
import br.com.cshub.taxify.repository.DominioAccumulatorMappingRepository;
import br.com.cshub.taxify.repository.DominioExportReadRepository;
import br.com.cshub.taxify.repository.ProductFiscalRuleRepository;
import br.com.cshub.taxify.service.FiscalXmlQueryService;
import br.com.cshub.taxify.service.FiscalXmlQueryService.ListScope;
import br.com.cshub.taxify.service.dominioexport.NoteEvaluator.EvaluatedNote;
import br.com.cshub.taxify.validation.CompanyValidation;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Reads what the export and the preview share (spec 2026-12-07, DOM-RN-01 to 06, 11, 12, 22): the company and its
 * isolation (404), the period, the notes of the NF-e list (same predicate, forced to the entries of NF-e), the items in
 * batches of 500, the company's rules and accumulators - a fixed number of queries whatever the volume - and the
 * {@link NoteEvaluator}'s verdict per note. No XML is read here.
 */
@Service
public class DominioExportSelector {

    static final int MAX_PERIOD_DAYS = 31;
    private static final int ID_BATCH = 500;

    /** Everything decided without opening a file. */
    public record Selection(Company company, String companyName, String companyDocument, UUID firmId, LocalDate periodStart, LocalDate periodEnd, long notesInFilter,
                            List<EvaluatedNote> notes, AccumulatorTable accumulators, List<String> filterNames,
                            boolean includeDivergent) {
    }

    private final FiscalXmlQueryService listQuery;
    private final DominioExportReadRepository reads;
    private final ProductFiscalRuleRepository rules;
    private final DominioAccumulatorMappingRepository accumulatorRepository;
    private final CompanyValidation companyValidation;
    private final DominioExportProperties properties;
    private final MessageService messages;

    public DominioExportSelector(FiscalXmlQueryService listQuery, DominioExportReadRepository reads,
                                 ProductFiscalRuleRepository rules, DominioAccumulatorMappingRepository accumulatorRepository,
                                 CompanyValidation companyValidation, DominioExportProperties properties, MessageService messages) {
        this.listQuery = listQuery;
        this.reads = reads;
        this.rules = rules;
        this.accumulatorRepository = accumulatorRepository;
        this.companyValidation = companyValidation;
        this.properties = properties;
        this.messages = messages;
    }

    /** What both formats read before they judge the notes: the company, the notes of the list, their items and the rules. */
    public record Loaded(Company company, UUID firmId, LocalDate periodStart, LocalDate periodEnd, List<NoteRow> rows,
                         Map<UUID, List<ItemRow>> items, ProductRules rules, List<String> filterNames) {
    }

    @Transactional(readOnly = true)
    public Loaded load(Filter filter) {
        // the company first: another firm's or an out-of-portfolio company is a 404 before anything else (DOM-RN-26)
        companyValidation.checkExist(RequestIds.parse(filter.companyId(), messages));
        checkPeriod(filter.dataEmissaoInicio(), filter.dataEmissaoFim());
        ListScope scope = listQuery.listScope(filter.toListFilter(), properties.getMaxDocuments(), this::tooMany);
        Company company = scope.company();
        List<NoteRow> rows = scope.matchesNothing() ? List.of() : noteRows(scope);
        if (rows.size() > properties.getMaxDocuments()) {
            throw tooMany(rows.size());
        }
        Map<UUID, List<ItemRow>> items = itemsOf(rows);
        ProductRules productRules = ProductRules.of(rules.findByCompany_IdAndDeletedIsFalse(company.getId()));
        return new Loaded(company, company.getAccountingFirm().getId(), filter.dataEmissaoInicio(), filter.dataEmissaoFim(), rows,
                items, productRules, scope.activeFilterNames());
    }

    @Transactional(readOnly = true)
    public Selection select(Filter filter) {
        Loaded loaded = load(filter);
        Company company = loaded.company();
        List<NoteRow> rows = loaded.rows();
        Map<UUID, List<ItemRow>> items = loaded.items();
        ProductRules productRules = loaded.rules();
        UUID firmId = loaded.firmId();
        AccumulatorTable accumulators = accumulatorsOf(firmId, company.getId());
        List<EvaluatedNote> notes = new ArrayList<>(rows.size());
        for (NoteRow row : rows) {
            notes.add(NoteEvaluator.evaluate(row, items.getOrDefault(row.id(), List.of()), productRules, accumulators,
                    filter.includesDivergent(), properties.isAccumulatorRequired()));
        }
        return new Selection(company, company.getName(), company.getDocument().getNumber(), firmId, filter.dataEmissaoInicio(), filter.dataEmissaoFim(), rows.size(), notes, accumulators,
                loaded.filterNames(), filter.includesDivergent());
    }

    private List<NoteRow> noteRows(ListScope scope) {
        long total = reads.count(scope.filter());
        if (total > properties.getMaxDocuments()) {
            throw tooMany(total);
        }
        List<NoteRow> rows = reads.notes(scope.filter());
        if (scope.onlyDocumentIds() == null) {
            return rows;
        }
        return rows.stream().filter(row -> scope.onlyDocumentIds().contains(row.id())).toList();
    }

    /** The items of the notes that can still go (a canceled or own-issue note is left out whatever its items say). */
    private Map<UUID, List<ItemRow>> itemsOf(List<NoteRow> rows) {
        List<UUID> ids = rows.stream()
                .filter(row -> row.status() != FiscalDocumentStatus.CANCELED && row.companyRole() != CompanyDocumentRole.ISSUER)
                .map(NoteRow::id).toList();
        Map<UUID, List<ItemRow>> byNote = new HashMap<>();
        for (int start = 0; start < ids.size(); start += ID_BATCH) {
            for (ItemRow item : reads.items(ids.subList(start, Math.min(ids.size(), start + ID_BATCH)))) {
                byNote.computeIfAbsent(item.documentId(), key -> new ArrayList<>()).add(item);
            }
        }
        return byNote;
    }

    private AccumulatorTable accumulatorsOf(UUID firmId, UUID companyId) {
        Map<String, String> ofCompany = new HashMap<>();
        Map<String, String> ofFirm = new HashMap<>();
        for (DominioAccumulatorMapping mapping : accumulatorRepository.findOfFirmAndCompany(firmId, companyId)) {
            (mapping.getScope() == AccumulatorScope.COMPANY ? ofCompany : ofFirm).put(mapping.getEntryCfop(), mapping.getAccumulatorCode());
        }
        return new AccumulatorTable(ofCompany, ofFirm);
    }

    /** DOM-RN-01: both dates, at most 31 days. */
    private void checkPeriod(LocalDate start, LocalDate end) {
        if (start == null) {
            throw invalidFilter("dataEmissaoInicio");
        }
        if (end == null || end.isBefore(start) || ChronoUnit.DAYS.between(start, end) + 1 > MAX_PERIOD_DAYS) {
            throw invalidFilter("dataEmissaoFim");
        }
    }

    private BadRequestException invalidFilter(String field) {
        String code = "error.dominioExport.filter.invalid";
        return new BadRequestException(code, messages.getMessage(code), Map.of("invalidField", field));
    }

    private UnprocessableEntityException tooMany(long total) {
        String code = "error.dominioExport.too.many";
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("total", total);
        extras.put("limit", properties.getMaxDocuments());
        return new UnprocessableEntityException(code,
                messages.getMessage(code, String.valueOf(total), String.valueOf(properties.getMaxDocuments())), extras);
    }
}
