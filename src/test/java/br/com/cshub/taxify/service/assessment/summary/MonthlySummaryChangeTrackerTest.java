package br.com.cshub.taxify.service.assessment.summary;

import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository;
import org.hibernate.event.spi.PostUpdateEvent;
import org.hibernate.persister.entity.EntityPersister;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What counts as a change of the summary, and what one transaction records. */
class MonthlySummaryChangeTrackerTest {

    private static PostUpdateEvent update(String[] names, int[] dirty) {
        EntityPersister persister = mock(EntityPersister.class);
        when(persister.getPropertyNames()).thenReturn(names);
        PostUpdateEvent event = mock(PostUpdateEvent.class);
        when(event.getPersister()).thenReturn(persister);
        when(event.getDirtyProperties()).thenReturn(dirty);
        return event;
    }

    @Test
    void onlyTheFieldsTheSummaryReadsCountAndUnknownDirtinessCountsToo() {
        String[] names = {"company", "issueDate", "review", "status", "xmlFilePath", "xmlPurgedAt"};
        assertThat(MonthlySummaryChangeTracker.touches(update(names, new int[]{4, 5}), MonthlySummaryChangeTracker.DOCUMENT_FIELDS))
                .as("file path and purge").isFalse();
        assertThat(MonthlySummaryChangeTracker.touches(update(names, new int[]{2}), MonthlySummaryChangeTracker.DOCUMENT_FIELDS))
                .as("review (the closing checklist)").isTrue();
        assertThat(MonthlySummaryChangeTracker.touches(update(names, new int[]{2, 3}), MonthlySummaryChangeTracker.DOCUMENT_FIELDS))
                .as("status (cancellation)").isTrue();
        assertThat(MonthlySummaryChangeTracker.touches(update(names, null), MonthlySummaryChangeTracker.DOCUMENT_FIELDS)).isTrue();
        String[] item = {"document", "effectiveCfop", "product", "totalAmount"};
        assertThat(MonthlySummaryChangeTracker.touches(update(item, new int[]{1}), MonthlySummaryChangeTracker.ITEM_FIELDS))
                .as("the effective CFOP of a rectification is not what the revenue groups by").isFalse();
        assertThat(MonthlySummaryChangeTracker.touches(update(item, new int[]{3}), MonthlySummaryChangeTracker.ITEM_FIELDS)).isTrue();
    }

    @Test
    void oneRowPerCompanyAndMonthAndTheWholeCompanyCoversItsMonths() throws Exception {
        Company first = new Company(UUID.randomUUID());
        Company second = new Company(UUID.randomUUID());
        MonthlySummaryChangeTracker.Pending pending = new MonthlySummaryChangeTracker.Pending();
        pending.month(first, LocalDateTime.of(2026, 10, 1, 0, 0));
        pending.month(first, LocalDateTime.of(2026, 10, 31, 23, 59));
        pending.month(first, LocalDateTime.of(2025, 11, 15, 8, 0));
        pending.month(first, null);
        pending.month(second, LocalDateTime.of(2026, 3, 2, 9, 0));
        pending.wholeCompany(second);
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        when(connection.prepareStatement(anyString())).thenReturn(statement);

        MonthlySummaryChangeTracker.write(connection, pending, LocalDateTime.of(2026, 11, 29, 10, 0));

        // first: Oct/2026 and Nov/2025; second: only the whole-company row
        verify(statement, times(3)).addBatch();
        verify(statement).setObject(2, AssessmentMonthlySummaryRepository.FULL_PERIOD);
        verify(statement).setObject(2, LocalDate.of(2026, 10, 1));
        verify(statement).setObject(2, LocalDate.of(2025, 11, 1));
        verify(statement, never()).setObject(2, LocalDate.of(2026, 3, 1));
    }
}
