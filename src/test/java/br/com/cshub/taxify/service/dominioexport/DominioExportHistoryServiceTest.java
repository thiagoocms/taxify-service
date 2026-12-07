package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.dominioexport.DominioExport;
import br.com.cshub.taxify.repository.DominioExportRepository;
import br.com.cshub.taxify.validation.CompanyValidation;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * DOM-RN-25: the history is an auxiliary write - it is flushed inside its own transaction, and a failure of it (here a
 * constraint at the flush) never reaches the export: no exception, no id, and the transaction is rolled back, not committed.
 */
class DominioExportHistoryServiceTest {

    private final DominioExportRepository repository = mock(DominioExportRepository.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final TransactionStatus status = mock(TransactionStatus.class);
    private final DominioExportHistoryService service = new DominioExportHistoryService(repository, mock(CompanyValidation.class),
            mock(MessageService.class), transactions);

    private static DominioExport.Summary summary() {
        return new DominioExport.Summary(UUID.randomUUID(), UUID.randomUUID(), "user-1", "Fiscal", LocalDateTime.of(2026, 12, 7, 10, 0), LocalDate.of(2026, 11, 1),
                LocalDate.of(2026, 11, 30), "{}", 3, 5, 1, "{}", false, "a".repeat(64));
    }

    @Test
    void writesWithFlushInANewTransactionAndReturnsTheId() {
        when(transactions.getTransaction(any(TransactionDefinition.class))).thenReturn(status);
        UUID id = UUID.randomUUID();
        when(repository.saveAndFlush(any(DominioExport.class))).thenAnswer(call -> {
            DominioExport saved = mock(DominioExport.class);
            when(saved.getId()).thenReturn(id);
            return saved;
        });

        Optional<UUID> recorded = service.record(summary());

        assertThat(recorded).contains(id);
        verify(transactions).commit(status);
    }

    @Test
    void aFailureAtTheFlushIsSwallowedAndRolledBack() {
        when(transactions.getTransaction(any(TransactionDefinition.class))).thenReturn(status);
        when(repository.saveAndFlush(any(DominioExport.class))).thenThrow(new DataIntegrityViolationException("boom"));

        Optional<UUID> recorded = service.record(summary());

        assertThat(recorded).isEmpty();
        verify(transactions).rollback(status);
        verify(transactions, never()).commit(status);
    }

    @Test
    void aFailureToOpenTheTransactionIsSwallowedToo() {
        when(transactions.getTransaction(any(TransactionDefinition.class))).thenThrow(new IllegalStateException("no connection"));

        assertThat(service.record(summary())).isEmpty();
    }
}
