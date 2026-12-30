package br.com.cshub.taxify.service.fronteira;

import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.FiscalDocumentItem;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import br.com.cshub.taxify.domain.fronteira.EfiscoExtractNote;
import br.com.cshub.taxify.domain.fiscalrule.ProductRules;
import br.com.cshub.taxify.dto.fronteira.FronteiraRuleDTOs;
import br.com.cshub.taxify.dto.fronteira.FronteiraRuleDTOs.CfopCount;
import br.com.cshub.taxify.dto.fronteira.FronteiraRuleDTOs.RuleItem;
import br.com.cshub.taxify.dto.fronteira.FronteiraRuleDTOs.RuleItems;
import br.com.cshub.taxify.dto.fronteira.FronteiraRuleDTOs.UfCount;
import br.com.cshub.taxify.domain.fiscaldocument.UfFilter;
import br.com.cshub.taxify.domain.fronteira.FronteiraRule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * "Ver itens que a regra pega" (spec 2026-12-28, FR-CF-20 to 27): the month's items that satisfy the criteria of a rule being
 * drafted. It loads and calculates what the month's report does ({@link FronteiraService#loadMonth}) and compares each item
 * with {@link FronteiraCalculator#matchesCriteria} - the same predicate the calculation uses - so the two cannot disagree.
 * Read only: the draft is never saved. It doesn't say whether the rule would win over a more specific one.
 */
@Service
public class FronteiraRuleItemsService {

    static final int DEFAULT_SIZE = 50;
    static final int MAX_SIZE = 200;
    private static final long SLOW_MS = 3_000;
    private static final Logger log = LoggerFactory.getLogger(FronteiraRuleItemsService.class);

    private final FronteiraService fronteiraService;
    private final FronteiraRuleService ruleService;

    public FronteiraRuleItemsService(FronteiraService fronteiraService, FronteiraRuleService ruleService) {
        this.fronteiraService = fronteiraService;
        this.ruleService = ruleService;
    }

    @Transactional
    public RuleItems search(String companyId, String requestedPeriod, FronteiraRuleDTOs.RuleInput input, Integer page, Integer size) {
        long started = System.nanoTime();
        Company company = fronteiraService.companyOfPernambuco(companyId);
        FronteiraRule draft = ruleService.draft(input);
        YearMonth month = fronteiraService.monthOf(company.getId(), requestedPeriod);
        FronteiraService.MonthData data = fronteiraService.loadMonth(company, month);
        Map<UUID, Integer> lines = lineOf(data);

        List<Candidate> matching = new ArrayList<>();
        Map<CfopKey, Integer> monthCfops = new TreeMap<>();
        Map<CfopKey, Integer> rectifiedCounts = new HashMap<>();
        FronteiraRule withoutCfop = copyOf(draft, false, true);
        FronteiraRule withoutUf = copyOf(draft, true, false);
        Map<String, Integer> monthUfs = new TreeMap<>();
        for (GoodsInvoice document : data.all()) {
            if (document.isCanceled()) {
                continue;
            }
            for (FiscalDocumentItem item : data.items().getOrDefault(document.getId(), List.of())) {
                FronteiraCalculator.EntryCfop deciding = FronteiraCalculator.decidingCfop(document, item, data.context().productRules());
                String entry = deciding.cfop();
                boolean simples = FronteiraCalculator.supplierSimples(document, item);
                if (FronteiraCalculator.matchesCriteria(withoutUf, document, item, entry, simples)) {
                    String uf = UfFilter.normalize(document.getIssuer().uf());
                    if (!uf.isEmpty()) {
                        monthUfs.merge(uf, 1, Integer::sum);
                    }
                }
                if (!FronteiraCalculator.matchesCriteria(withoutCfop, document, item, entry, simples)) {
                    continue;
                }
                countCfops(monthCfops, rectifiedCounts, item, entry, FronteiraCalculator.isCfopRectified(document, item));
                if (FronteiraCalculator.matchesCriteria(draft, document, item, entry, simples)) {
                    matching.add(new Candidate(document, item, deciding));
                }
            }
        }
        matching.sort(Comparator.comparing((Candidate c) -> c.document().getIssueDate(), Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(c -> numberOf(c.document().getNumber()))
                .thenComparing(c -> c.item().getItemNumber(), Comparator.nullsLast(Comparator.naturalOrder())));

        int pageNumber = page == null || page < 0 ? 0 : page;
        int pageSize = size == null || size < 1 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
        int from = (int) Math.min((long) pageNumber * pageSize, matching.size());
        List<RuleItem> items = new ArrayList<>();
        int withoutEffect = 0;
        Set<UUID> notes = new HashSet<>();
        for (int index = 0; index < matching.size(); index++) {
            Candidate candidate = matching.get(index);
            notes.add(candidate.document().getId());
            RuleItem dto = toDto(candidate, data, lines);
            if (dto.semEfeito()) {
                withoutEffect++;
            }
            if (index >= from && index < from + pageSize) {
                items.add(dto);
            }
        }
        List<CfopCount> counts = monthCfops.entrySet().stream()
                .map(e -> new CfopCount(e.getKey().cfop(), e.getKey().type(), e.getValue(), rectifiedCounts.getOrDefault(e.getKey(), 0)))
                .sorted(Comparator.comparingInt(CfopCount::itens).reversed().thenComparing(CfopCount::cfop).thenComparing(CfopCount::tipo))
                .toList();
        List<UfCount> ufCounts = monthUfs.entrySet().stream().map(e -> new UfCount(e.getKey(), e.getValue()))
                .sorted(Comparator.comparingInt(UfCount::itens).reversed().thenComparing(UfCount::uf)).toList();
        long millis = (System.nanoTime() - started) / 1_000_000;
        String line = "fronteira rule items: company {}, period {}, {} cfop(s), {} item(s), {} note(s), {} ms";
        if (millis > SLOW_MS) {
            log.warn(line, company.getId(), month, draft.getCfopList().size(), matching.size(), notes.size(), millis);
        } else if (log.isDebugEnabled()) {
            log.debug(line, company.getId(), month, draft.getCfopList().size(), matching.size(), notes.size(), millis);
        }
        return new RuleItems(month.toString(), matching.size(), notes.size(), withoutEffect, pageNumber, pageSize, counts, ufCounts, items);
    }

    private record Candidate(GoodsInvoice document, FiscalDocumentItem item, FronteiraCalculator.EntryCfop deciding) {
    }

    private record CfopKey(String type, String cfop) implements Comparable<CfopKey> {
        @Override
        public int compareTo(CfopKey other) {
            int byType = type.compareTo(other.type);
            return byType != 0 ? byType : cfop.compareTo(other.cfop);
        }
    }

    /** The same criteria without the CFOPs ({@code cfops} false) or without the UFs ({@code ufs} false): the items the suggestions of each are drawn from (FR-CF-24, FR-UF-26). */
    private static FronteiraRule copyOf(FronteiraRule draft, boolean cfops, boolean ufs) {
        FronteiraRule copy = new FronteiraRule();
        copy.setDeleted(false);
        copy.setEnabled(true);
        copy.setKind(draft.getKind());
        copy.setNcm(draft.getNcm());
        copy.setCest(draft.getCest());
        copy.setProductCode(draft.getProductCode());
        copy.setSupplierCnpj(draft.getSupplierCnpj());
        copy.setValidFrom(draft.getValidFrom());
        copy.setValidUntil(draft.getValidUntil());
        copy.setCfops(cfops ? draft.getCfops() : null);
        copy.setUfs(ufs ? draft.getUfs() : null);
        copy.setOriginRegion(draft.getOriginRegion());
        copy.setSimplesSupplier(draft.getSimplesSupplier());
        return copy;
    }

    /** One count per item and CFOP: the supplier's is FORNECEDOR, the entry one and a rectified note's differing effective are ENTRADA. */
    private static void countCfops(Map<CfopKey, Integer> counts, Map<CfopKey, Integer> rectifiedCounts, FiscalDocumentItem item,
                                   String entry, boolean rectified) {
        Set<CfopKey> keys = new LinkedHashSet<>();
        String supplier = clean(item.cfop());
        if (supplier != null) {
            keys.add(new CfopKey("FORNECEDOR", supplier));
        }
        for (String cfop : new String[]{clean(entry), clean(item.getEffectiveCfop())}) {
            if (cfop != null && !cfop.equals(supplier)) {
                keys.add(new CfopKey("ENTRADA", cfop));
            }
        }
        keys.forEach(key -> counts.merge(key, 1, Integer::sum));
        // FR-RV-05: the chip of the CFOP the note was rectified to says so
        if (rectified) {
            keys.stream().filter(key -> key.cfop().equals(clean(item.getEffectiveCfop())))
                    .forEach(key -> rectifiedCounts.merge(key, 1, Integer::sum));
        }
    }

    private static RuleItem toDto(Candidate candidate, FronteiraService.MonthData data, Map<UUID, Integer> lines) {
        GoodsInvoice document = candidate.document();
        FiscalDocumentItem item = candidate.item();
        FronteiraRuleDTOs.ItemCalc calc = calcOf(data, document, item);
        String treatment = calc == null ? null : calc.tratamento();
        boolean noEffect = FronteiraCalculator.Treatment.SEM_ANTECIPACAO.name().equals(treatment)
                || FronteiraCalculator.Treatment.ST_RETIDO.name().equals(treatment);
        BigDecimal current = calc == null || FronteiraCalculator.Treatment.SEM_REGRA.name().equals(treatment) ? null : calc.valor();
        BigDecimal amount = item.getTotalAmount() == null ? null : item.getTotalAmount().setScale(2, RoundingMode.HALF_UP);
        return new RuleItem(document.getId(), document.getNumber(), document.getIssueDate(), document.getIssuer().name(),
                document.getIssuer().cnpj(), document.getIssuer().uf(), lines.get(document.getId()),
                item.getItemNumber() == null ? 0 : item.getItemNumber(), item.getProduct().code(), item.getProduct().description(),
                item.getProduct().ncm(), item.hasTaxDetail() ? item.getProduct().cest() : null, clean(item.cfop()),
                clean(item.getEffectiveCfop()), clean(candidate.deciding().cfop()), document.getRectifiedFilePath() != null, amount,
                treatment, calc == null ? null : calc.tratamentoLabel(), current, noEffect,
                FronteiraCalculator.isCfopRectified(document, item), candidate.deciding().cfop() == null ? null : candidate.deciding().source().name(),
                candidate.deciding().cfop() == null ? null : candidate.deciding().source().label);
    }

    private static FronteiraRuleDTOs.ItemCalc calcOf(FronteiraService.MonthData data, GoodsInvoice document, FiscalDocumentItem item) {
        FronteiraRuleDTOs.NoteCalc note = data.calcs().get(document.getId());
        if (note == null) {
            return null;
        }
        int number = item.getItemNumber() == null ? 0 : item.getItemNumber();
        return note.itens().stream().filter(calc -> calc.numeroItem() == number).findFirst().orElse(null);
    }

    /** document id → the line of the extract it was matched with; the entries without a charge have none. */
    private static Map<UUID, Integer> lineOf(FronteiraService.MonthData data) {
        Map<UUID, Integer> lines = new HashMap<>();
        for (EfiscoExtractNote note : data.notes()) {
            GoodsInvoice document = data.documents().get(FronteiraService.noteKey(note.getIssuerCnpj(), note.getInvoiceNumber()));
            if (document != null) {
                lines.putIfAbsent(document.getId(), note.getLineNumber());
            }
        }
        return lines;
    }

    /** Numeric notes in numeric order ("9" before "10"), anything else after them by text. */
    private static String numberOf(String number) {
        String digits = number == null ? "" : number.replaceAll("\\D", "");
        return digits.isEmpty() || digits.length() > 20 ? "~" + (number == null ? "" : number) : "%020d".formatted(Long.parseLong(digits.length() > 18 ? digits.substring(digits.length() - 18) : digits));
    }

    private static String clean(String cfop) {
        return cfop == null || cfop.isBlank() ? null : cfop.strip();
    }
}
