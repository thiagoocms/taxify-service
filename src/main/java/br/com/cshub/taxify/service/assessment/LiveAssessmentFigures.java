package br.com.cshub.taxify.service.assessment;

import br.com.cshub.taxify.common.InListChunks;
import br.com.cshub.taxify.enumerated.FiscalDirection;
import br.com.cshub.taxify.repository.FiscalDocumentItemRepository;
import br.com.cshub.taxify.repository.GoodsInvoiceRepository;
import br.com.cshub.taxify.service.assessment.AssessmentFigures.DirectionSums;
import br.com.cshub.taxify.service.assessment.AssessmentFigures.IbsCbsSums;
import br.com.cshub.taxify.service.assessment.TaxAssessmentCalculator.MonthRevenue;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The {@link AssessmentFigures} summed from the notes themselves (grouped queries over {@code fiscal_documents} and
 * {@code fiscal_document_items}, in slices of companies). The reference of the monthly summary, and its fallback for a
 * company whose summary is not ready.
 */
@Component
public class LiveAssessmentFigures implements AssessmentFigureSource {

    private final FiscalDocumentItemRepository itemRepository;
    private final GoodsInvoiceRepository documentRepository;

    public LiveAssessmentFigures(FiscalDocumentItemRepository itemRepository, GoodsInvoiceRepository documentRepository) {
        this.itemRepository = itemRepository;
        this.documentRepository = documentRepository;
    }

    @Override
    public AssessmentFigures load(AssessmentFigures.Request request) {
        AssessmentFigures figures = AssessmentFigures.empty();
        if (request.companyIds().isEmpty()) {
            return figures;
        }
        LocalDateTime from = request.firstMonth().atDay(1).atStartOfDay();
        LocalDateTime monthFrom = request.month().atDay(1).atStartOfDay();
        LocalDateTime to = request.month().plusMonths(1).atDay(1).atStartOfDay();
        revenue(request, from, to, figures.revenue());
        firstSales(request, figures.firstSales());
        if (request.revenueOnly()) {
            return figures;
        }
        for (Object[] row : InListChunks.query(request.companyIds(),
                chunk -> documentRepository.countOutboundByCompany(chunk, monthFrom, to))) {
            figures.outboundInvoices().put((UUID) row[0], ((Number) row[1]).longValue());
        }
        for (Object[] row : InListChunks.query(request.companyIds(), chunk -> documentRepository.nfceMonthsByCompany(chunk, from, to))) {
            figures.nfceMonths().computeIfAbsent((UUID) row[0], key -> new HashSet<>())
                    .add(YearMonth.of(((Number) row[1]).intValue(), ((Number) row[2]).intValue()));
        }
        ibsCbs(request, monthFrom, to, figures.ibsCbs());
        return figures;
    }

    @Override
    public Map<UUID, Long> pendingReviews(Collection<UUID> companyIds, YearMonth month) {
        Map<UUID, Long> pending = new HashMap<>();
        for (Object[] row : InListChunks.query(companyIds, chunk -> documentRepository.countPendingReviewByCompany(chunk,
                month.atDay(1).atStartOfDay(), month.plusMonths(1).atDay(1).atStartOfDay()))) {
            pending.put((UUID) row[0], ((Number) row[1]).longValue());
        }
        return pending;
    }

    private void revenue(AssessmentFigures.Request request, LocalDateTime from, LocalDateTime to,
                         Map<UUID, Map<YearMonth, MonthRevenue>> result) {
        for (Object[] row : InListChunks.query(request.companyIds(), chunk -> itemRepository.sumByCompanyMonthAndCfop(chunk, from, to))) {
            YearMonth month = YearMonth.of(((Number) row[1]).intValue(), ((Number) row[2]).intValue());
            addRevenue(result, (UUID) row[0], month, (FiscalDirection) row[3], (String) row[4], decimal(row[5]));
        }
    }

    /** One row of item values (company, month, direction, CFOP) into the revenue - shared with the summary. */
    public static void addRevenue(Map<UUID, Map<YearMonth, MonthRevenue>> result, UUID companyId, YearMonth month,
                                  FiscalDirection direction, String cfop, BigDecimal value) {
        RevenueCfops.Kind kind = RevenueCfops.classify(direction, cfop);
        if (kind == RevenueCfops.Kind.NONE) {
            return;
        }
        result.computeIfAbsent(companyId, key -> new HashMap<>())
                .merge(month, MonthRevenue.EMPTY.plus(kind, value), MonthRevenue::add);
    }

    private void firstSales(AssessmentFigures.Request request, Map<UUID, YearMonth> result) {
        if (request.firstSaleOf().isEmpty()) {
            return;
        }
        for (Object[] row : InListChunks.query(List.copyOf(request.firstSaleOf()), documentRepository::firstOutboundByCompany)) {
            if (row[1] != null) {
                result.put((UUID) row[0], YearMonth.from((LocalDateTime) row[1]));
            }
        }
    }

    private void ibsCbs(AssessmentFigures.Request request, LocalDateTime from, LocalDateTime to, Map<UUID, IbsCbsSums> result) {
        Map<UUID, DirectionSums> outbound = new HashMap<>();
        Map<UUID, DirectionSums> inbound = new HashMap<>();
        for (Object[] row : InListChunks.query(request.companyIds(), chunk -> itemRepository.sumIbsCbsByCompanyAndDirection(chunk, from, to))) {
            DirectionSums sums = new DirectionSums(nullableDecimal(row[2]), nullableDecimal(row[3]), ((Number) row[4]).longValue());
            (row[1] == FiscalDirection.OUTBOUND ? outbound : inbound).put((UUID) row[0], sums);
        }
        Set<UUID> companies = new HashSet<>(outbound.keySet());
        companies.addAll(inbound.keySet());
        companies.forEach(id -> result.put(id, new IbsCbsSums(outbound.get(id), inbound.get(id))));
    }

    private static BigDecimal decimal(Object value) {
        return value instanceof BigDecimal decimal ? decimal : new BigDecimal(Objects.toString(value, "0"));
    }

    private static BigDecimal nullableDecimal(Object value) {
        return value == null ? null : decimal(value);
    }
}
