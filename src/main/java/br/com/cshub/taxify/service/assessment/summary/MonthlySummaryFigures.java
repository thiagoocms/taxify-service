package br.com.cshub.taxify.service.assessment.summary;

import br.com.cshub.taxify.common.InListChunks;
import br.com.cshub.taxify.enumerated.FiscalDirection;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository.Change;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository.CfopRow;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository.FirstSale;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository.TotalsRow;
import br.com.cshub.taxify.service.assessment.AssessmentFigureSource;
import br.com.cshub.taxify.service.assessment.AssessmentFigures;
import br.com.cshub.taxify.service.assessment.AssessmentFigures.DirectionSums;
import br.com.cshub.taxify.service.assessment.AssessmentFigures.IbsCbsSums;
import br.com.cshub.taxify.service.assessment.LiveAssessmentFigures;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.YearMonth;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The {@link AssessmentFigures} from the monthly summary (a few thousand small rows) instead of 13 months of notes and
 * items - the notes of {@code fiscal_documents} no longer need to be in the buffer pool for the Apuração to open.
 *
 * <p>Never a stale number:
 * <ol>
 *   <li>the pending month changes of the companies asked for are applied first ({@link MonthlySummaryRefresher}, one
 *       short transaction per company with changes);</li>
 *   <li>then, in <b>one</b> new transaction (one snapshot, taken after those commits), a company is read from the
 *       summary only when it was built and has no pending change <i>in that snapshot</i>; any other - never built, a
 *       whole-company change, a change committed in between, a busy lock, an error - is read from the notes
 *       ({@link LiveAssessmentFigures}) in the same snapshot. Every committed write of the notes commits its change with
 *       it ({@link MonthlySummaryChangeTracker}), so "no pending change" means the summary has every note.</li>
 * </ol>
 * Off ({@code taxify.assessment-summary.enabled=false}), or until {@link MonthlySummaryWatch} checked the writes made
 * while nothing tracked them, everything is read from the notes, as before.
 *
 * <p>Connections: the transactions here are {@code REQUIRES_NEW}, run one after the other and never nested. Called
 * outside a transaction - the Apuração request, where {@code TaxAssessmentService} loads the figures between its own
 * reads - they all run on the request's (open-in-view) session: one connection per request.
 */
@Primary
@Component
public class MonthlySummaryFigures implements AssessmentFigureSource {

    private static final Logger log = LoggerFactory.getLogger(MonthlySummaryFigures.class);

    private final LiveAssessmentFigures live;
    private final AssessmentMonthlySummaryRepository repository;
    private final MonthlySummaryRefresher refresher;
    private final MonthlySummaryWatch watch;
    private final TransactionTemplate snapshot;
    private final boolean enabled;

    public MonthlySummaryFigures(LiveAssessmentFigures live, AssessmentMonthlySummaryRepository repository,
                                 MonthlySummaryRefresher refresher, MonthlySummaryWatch watch,
                                 PlatformTransactionManager transactionManager,
                                 @Value("${taxify.assessment-summary.enabled:true}") boolean enabled) {
        this.live = live;
        this.repository = repository;
        this.refresher = refresher;
        this.watch = watch;
        this.enabled = enabled;
        this.snapshot = new TransactionTemplate(transactionManager);
        this.snapshot.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.snapshot.setReadOnly(true);
    }

    @Override
    public AssessmentFigures load(AssessmentFigures.Request request) {
        if (!enabled || !watch.verified() || request.companyIds().isEmpty()) {
            return live.load(request);
        }
        return read(request.companyIds(), ready -> fromSummary(ready, request),
                others -> live.load(new AssessmentFigures.Request(others, request.firstMonth(), request.month(),
                        request.firstSaleOf().stream().filter(others::contains).toList(), request.revenueOnly())),
                AssessmentFigures::with);
    }

    @Override
    public Map<UUID, Long> pendingReviews(Collection<UUID> companyIds, YearMonth month) {
        if (!enabled || !watch.verified() || companyIds.isEmpty()) {
            return live.pendingReviews(companyIds, month);
        }
        return read(companyIds, ready -> {
            Map<UUID, Long> pending = new HashMap<>();
            InListChunks.query(ready, chunk -> List.of(repository.pendingReviews(chunk, month))).forEach(pending::putAll);
            return pending;
        }, others -> live.pendingReviews(others, month), (fromSummary, fromNotes) -> {
            Map<UUID, Long> merged = new HashMap<>(fromSummary);
            merged.putAll(fromNotes);
            return merged;
        });
    }

    /**
     * Steps 1 and 2: the pending months applied, then one snapshot where the ready companies are read with
     * {@code fromSummary} and the others with {@code fromNotes}.
     */
    private <T> T read(Collection<UUID> companyIds, Function<Set<UUID>, T> fromSummary, Function<Set<UUID>, T> fromNotes,
                       BinaryOperator<T> merge) {
        Set<UUID> ids = new LinkedHashSet<>(companyIds);
        applyPendingMonths(ids);
        return Objects.requireNonNull(snapshot.execute(status -> {
            Set<UUID> ready = ready(ids);
            Set<UUID> others = new LinkedHashSet<>(ids);
            others.removeAll(ready);
            T summary = fromSummary.apply(ready);
            return others.isEmpty() ? summary : merge.apply(summary, fromNotes.apply(others));
        }));
    }

    /** Step 1: the built companies with only month changes pending get those months rebuilt. */
    private void applyPendingMonths(Set<UUID> ids) {
        Set<UUID> toRefresh = Objects.requireNonNull(snapshot.execute(status -> {
            Map<UUID, List<Change>> changes = InListChunks.query(ids, repository::changes).stream()
                    .collect(Collectors.groupingBy(Change::companyId));
            if (changes.isEmpty()) {
                return Set.<UUID>of();
            }
            Set<UUID> built = new HashSet<>(InListChunks.query(changes.keySet(), repository::builtCompanies));
            return changes.entrySet().stream()
                    .filter(entry -> built.contains(entry.getKey()) && entry.getValue().stream().noneMatch(Change::wholeCompany))
                    .map(Map.Entry::getKey).collect(Collectors.toSet());
        }));
        for (UUID companyId : toRefresh) {
            try {
                refresher.refresh(companyId, false);
            } catch (RuntimeException e) {
                // the company is read from the notes in step 2 (its changes are still there)
                log.warn("assessment.summary.refresh.failed company={} {}", companyId, e.getClass().getSimpleName());
            }
        }
    }

    /** Built and without any pending change in this snapshot. */
    private Set<UUID> ready(Set<UUID> ids) {
        Set<UUID> ready = new HashSet<>(InListChunks.query(ids, repository::builtCompanies));
        InListChunks.query(ready, repository::changes).forEach(change -> ready.remove(change.companyId()));
        return ready;
    }

    private AssessmentFigures fromSummary(Set<UUID> ids, AssessmentFigures.Request request) {
        AssessmentFigures figures = AssessmentFigures.empty();
        if (ids.isEmpty()) {
            return figures;
        }
        for (CfopRow row : InListChunks.query(ids, chunk -> repository.cfopTotals(chunk, request.firstMonth(), request.month()))) {
            LiveAssessmentFigures.addRevenue(figures.revenue(), row.companyId(), row.month(), row.direction(), row.cfop(),
                    row.itemAmount());
        }
        List<UUID> firstSaleOf = request.firstSaleOf().stream().filter(ids::contains).toList();
        if (!firstSaleOf.isEmpty()) {
            for (FirstSale sale : InListChunks.query(firstSaleOf, repository::firstSales)) {
                figures.firstSales().put(sale.companyId(), sale.month());
            }
        }
        if (request.revenueOnly()) {
            return figures;
        }
        Map<UUID, DirectionSums> outbound = new HashMap<>();
        Map<UUID, DirectionSums> inbound = new HashMap<>();
        for (TotalsRow row : InListChunks.query(ids, chunk -> repository.totals(chunk, request.firstMonth(), request.month()))) {
            boolean out = row.direction() == FiscalDirection.OUTBOUND;
            if (out && row.nfceDocuments() > 0) {
                figures.nfceMonths().computeIfAbsent(row.companyId(), key -> new HashSet<>()).add(row.month());
            }
            if (!row.month().equals(request.month())) {
                continue;
            }
            if (out && row.goodsDocuments() > 0) {
                figures.outboundInvoices().put(row.companyId(), row.goodsDocuments());
            }
            if (row.ibsCbsDocuments() > 0) {
                (out ? outbound : inbound).put(row.companyId(), new DirectionSums(row.ibsAmount(), row.cbsAmount(), row.ibsCbsDocuments()));
            }
        }
        Set<UUID> withIbsCbs = new HashSet<>(outbound.keySet());
        withIbsCbs.addAll(inbound.keySet());
        withIbsCbs.forEach(id -> figures.ibsCbs().put(id, new IbsCbsSums(outbound.get(id), inbound.get(id))));
        return figures;
    }
}
