package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.exception.ServiceUnavailableException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;

import javax.sql.DataSource;
import java.time.Clock;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Incident of 04/12: the companies go in groups of at most 40 (40 x 4 types = 160 ranges, below the dive limit of 200). */
class FiscalDocumentReadsTest {

    @Test
    void threeHundredSevenCompaniesGoInEightGroupsOfAtMostForty() {
        List<Integer> companies = IntStream.range(0, 307).boxed().toList();
        List<List<Integer>> batches = FiscalDocumentReads.batches(companies);
        assertThat(batches).hasSize(8).allSatisfy(batch -> assertThat(batch).hasSizeLessThanOrEqualTo(40));
        assertThat(batches.stream().flatMap(List::stream).toList()).isEqualTo(companies);
        assertThat(FiscalDocumentReads.COMPANY_BATCH * 4).isLessThan(200);
        assertThat(FiscalDocumentReads.batches(List.of())).isEmpty();
    }

    @Test
    void aStatementCancelledByTheTimeoutAnswers503TryAgain() {
        MessageService messages = mock(MessageService.class);
        when(messages.getMessage(FiscalDocumentReads.TIMEOUT_CODE)).thenReturn("Tente de novo em instantes.");
        FiscalDocumentReads reads = new FiscalDocumentReads(mock(DataSource.class), Clock.systemUTC(), messages, 15, 30);
        assertThatThrownBy(() -> reads.read(call -> {
            throw new QueryTimeoutException("cancelled");
        })).isInstanceOfSatisfying(ServiceUnavailableException.class,
                e -> assertThat(e.getCode()).isEqualTo("error.capture.query.timeout"));
        int timeout = reads.read(call -> call.jdbc().getJdbcTemplate().getQueryTimeout());
        assertThat(timeout).isEqualTo(15);
    }
}
