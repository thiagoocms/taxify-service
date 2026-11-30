package br.com.cshub.taxify.service.assessment.summary;

import br.com.cshub.taxify.enumerated.FiscalDirection;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository.CfopRow;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository.Change;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository.FirstSale;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository.TotalsRow;
import br.com.cshub.taxify.service.assessment.AssessmentFigures;
import br.com.cshub.taxify.service.assessment.LiveAssessmentFigures;
import br.com.cshub.taxify.service.assessment.TaxAssessmentCalculator.MonthRevenue;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Which companies come from the summary and which from the notes, and how the summary rows become the figures. */
class MonthlySummaryFiguresTest {

    private static final YearMonth OCT = YearMonth.of(2026, 10);
    private static final UUID BUILT = UUID.randomUUID();
    private static final UUID UNBUILT = UUID.randomUUID();

    private final LiveAssessmentFigures live = mock(LiveAssessmentFigures.class);
    private final AssessmentMonthlySummaryRepository repository = mock(AssessmentMonthlySummaryRepository.class);
    private final MonthlySummaryRefresher refresher = mock(MonthlySummaryRefresher.class);
    private final MonthlySummaryWatch watch = verifiedWatch();
    private final MonthlySummaryFigures figures = new MonthlySummaryFigures(live, repository, refresher, watch,
            mock(PlatformTransactionManager.class), true);

    private static MonthlySummaryWatch verifiedWatch() {
        MonthlySummaryWatch watch = mock(MonthlySummaryWatch.class);
        when(watch.verified()).thenReturn(true);
        return watch;
    }

    @Test
    void untilTheWritesSinceTheLastBeatAreCheckedEverythingComesFromTheNotes() {
        MonthlySummaryWatch unverified = mock(MonthlySummaryWatch.class);
        MonthlySummaryFigures early = new MonthlySummaryFigures(live, repository, refresher, unverified,
                mock(PlatformTransactionManager.class), true);
        when(live.load(any())).thenReturn(AssessmentFigures.empty());

        early.load(request(List.of(BUILT)));
        early.pendingReviews(List.of(BUILT), OCT);

        verify(live).pendingReviews(List.of(BUILT), OCT);
        verify(repository, never()).builtCompanies(anyCollection());
        verify(repository, never()).changes(anyCollection());
    }

    private static AssessmentFigures.Request request(List<UUID> ids) {
        return new AssessmentFigures.Request(ids, OCT.minusMonths(12), OCT, ids, false);
    }

    @Test
    void offEverythingComesFromTheNotes() {
        MonthlySummaryFigures off = new MonthlySummaryFigures(live, repository, refresher, watch, mock(PlatformTransactionManager.class), false);
        AssessmentFigures expected = AssessmentFigures.empty();
        when(live.load(any())).thenReturn(expected);

        assertThat(off.load(request(List.of(BUILT)))).isSameAs(expected);
        verify(repository, never()).builtCompanies(anyCollection());
    }

    @Test
    void aBuiltCompanyComesFromTheSummaryAndAnUnbuiltOneFromTheNotes() {
        when(repository.builtCompanies(anyCollection())).thenReturn(List.of(BUILT));
        when(repository.changes(anyCollection())).thenReturn(List.of());
        when(repository.cfopTotals(anyCollection(), eq(OCT.minusMonths(12)), eq(OCT))).thenReturn(List.of(
                new CfopRow(BUILT, OCT, FiscalDirection.OUTBOUND, "5102", new BigDecimal("100.10")),
                new CfopRow(BUILT, OCT, FiscalDirection.OUTBOUND, "5405", new BigDecimal("50.05")),
                new CfopRow(BUILT, OCT.minusMonths(1), FiscalDirection.INBOUND, "1102", new BigDecimal("70.07")),
                new CfopRow(BUILT, OCT, FiscalDirection.OUTBOUND, null, new BigDecimal("9.99"))));
        when(repository.totals(anyCollection(), eq(OCT.minusMonths(12)), eq(OCT))).thenReturn(List.of(
                new TotalsRow(BUILT, OCT, FiscalDirection.OUTBOUND, 3, 1, 2, new BigDecimal("0.20"), new BigDecimal("1.82"), 0),
                new TotalsRow(BUILT, OCT, FiscalDirection.INBOUND, 1, 0, 1, new BigDecimal("0.10"), new BigDecimal("0.91"), 4),
                new TotalsRow(BUILT, OCT.minusMonths(4), FiscalDirection.OUTBOUND, 2, 2, 0, BigDecimal.ZERO, BigDecimal.ZERO, 0),
                new TotalsRow(BUILT, OCT.minusMonths(5), FiscalDirection.OUTBOUND, 2, 0, 0, BigDecimal.ZERO, BigDecimal.ZERO, 0)));
        when(repository.firstSales(anyCollection())).thenReturn(List.of(new FirstSale(BUILT, YearMonth.of(2024, 2))));
        AssessmentFigures fromNotes = AssessmentFigures.empty();
        fromNotes.outboundInvoices().put(UNBUILT, 7L);
        when(live.load(any())).thenReturn(fromNotes);

        AssessmentFigures result = figures.load(request(List.of(BUILT, UNBUILT)));

        verify(live).load(argThat(r -> r.companyIds().equals(Set.of(UNBUILT)) && r.firstSaleOf().equals(List.of(UNBUILT))));
        assertThat(result.outboundInvoices()).containsEntry(BUILT, 3L).containsEntry(UNBUILT, 7L);
        MonthRevenue october = result.revenue().get(BUILT).get(OCT);
        assertThat(october.resales()).isEqualByComparingTo("150.15");
        assertThat(result.revenue().get(BUILT).get(OCT.minusMonths(1)).purchases()).isEqualByComparingTo("70.07");
        assertThat(result.nfceMonths().get(BUILT)).containsExactlyInAnyOrder(OCT, OCT.minusMonths(4));
        assertThat(result.firstSales()).containsEntry(BUILT, YearMonth.of(2024, 2));
        AssessmentFigures.IbsCbsSums ibsCbs = result.ibsCbs().get(BUILT);
        assertThat(ibsCbs.outbound()).isEqualTo(new AssessmentFigures.DirectionSums(new BigDecimal("0.20"), new BigDecimal("1.82"), 2));
        assertThat(ibsCbs.inbound()).isEqualTo(new AssessmentFigures.DirectionSums(new BigDecimal("0.10"), new BigDecimal("0.91"), 1));
        verify(refresher, never()).refresh(any(), anyBoolean());
    }

    @Test
    void pendingMonthsAreRebuiltFirstAndAWholeCompanyChangeIsLeftToTheRoutine() {
        UUID whole = UUID.randomUUID();
        when(repository.builtCompanies(anyCollection())).thenReturn(List.of(BUILT, whole));
        when(repository.changes(anyCollection())).thenReturn(List.of(
                new Change(1, BUILT, OCT.atDay(1)),
                new Change(2, whole, AssessmentMonthlySummaryRepository.FULL_PERIOD)));
        when(live.load(any())).thenReturn(AssessmentFigures.empty());

        figures.load(request(List.of(BUILT, whole)));

        verify(refresher).refresh(BUILT, false);
        verify(refresher, never()).refresh(eq(whole), anyBoolean());
        // the changes are still there in the snapshot (mocked): both read from the notes
        verify(live).load(argThat(r -> r.companyIds().equals(Set.of(BUILT, whole))));
    }

    @Test
    void aFailedRebuildFallsBackToTheNotes() {
        when(repository.builtCompanies(anyCollection())).thenReturn(List.of(BUILT));
        when(repository.changes(anyCollection())).thenReturn(List.of(new Change(1, BUILT, LocalDate.of(2026, 10, 1))));
        when(refresher.refresh(BUILT, false)).thenThrow(new IllegalStateException("lock wait"));
        AssessmentFigures fromNotes = AssessmentFigures.empty();
        fromNotes.outboundInvoices().put(BUILT, 4L);
        when(live.load(any())).thenReturn(fromNotes);

        assertThat(figures.load(request(List.of(BUILT))).outboundInvoices()).containsEntry(BUILT, 4L);
        verify(repository, never()).cfopTotals(anyCollection(), any(), any());
    }
}
