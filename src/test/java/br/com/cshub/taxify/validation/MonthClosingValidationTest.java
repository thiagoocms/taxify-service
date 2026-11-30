package br.com.cshub.taxify.validation;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.dto.obligation.MonthClosingDTOs;
import br.com.cshub.taxify.enumerated.ObligationStatus;
import br.com.cshub.taxify.exception.BadRequestException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** FM-RN-08 (CT-13, CA-11) and the competence parsing, with the clock at 30/11/2026 in Recife. */
class MonthClosingValidationTest {

    private final MessageService messages = mock(MessageService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-30T13:00:00Z"), ZoneId.of("America/Recife"));
    private final MonthClosingValidation validation = new MonthClosingValidation(messages, clock);

    MonthClosingValidationTest() {
        when(messages.getMessage(anyString())).thenAnswer(call -> call.getArgument(0));
    }

    private MonthClosingDTOs.MarkRequest mark(ObligationStatus status, String amount, LocalDate doneAt, String notes) {
        return new MonthClosingDTOs.MarkRequest(status, amount, doneAt, notes, null);
    }

    @Test
    void ct13_threeDecimalPlacesAreRefusedNeverRounded() {
        assertThatThrownBy(() -> validation.checkMarking(mark(ObligationStatus.DONE, "1983.755", null, null)))
                .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                .isEqualTo("error.obligation.amount.invalid");
    }

    @Test
    void negativeAndTextAmountsAreRefused() {
        for (String amount : new String[]{"-1.00", "abc", "1,50", "1e3", "1983.7.5"}) {
            assertThatThrownBy(() -> validation.checkMarking(mark(ObligationStatus.DONE, amount, null, null)))
                    .as(amount).isInstanceOf(BadRequestException.class);
        }
    }

    @Test
    void anAmountWithUpToTwoPlacesKeepsTwoPlaces() {
        assertThat(validation.checkMarking(mark(ObligationStatus.DONE, "1983.75", null, null)).amount()).isEqualByComparingTo("1983.75");
        BigDecimal whole = validation.checkMarking(mark(ObligationStatus.DONE, "10", null, null)).amount();
        assertThat(whole.scale()).isEqualTo(2);
        assertThat(validation.checkMarking(mark(ObligationStatus.DONE, "  ", null, null)).amount()).isNull();
    }

    @Test
    void onlyDoneNotApplicableAndPendingAreAccepted() {
        assertThatThrownBy(() -> validation.checkMarking(mark(ObligationStatus.OVERDUE, null, null, null)))
                .extracting(e -> ((BadRequestException) e).getCode()).isEqualTo("error.obligation.status.invalid");
        assertThatThrownBy(() -> validation.checkMarking(null)).isInstanceOf(BadRequestException.class);
        assertThat(validation.checkMarking(mark(ObligationStatus.PENDING, null, null, null)).status()).isEqualTo(ObligationStatus.PENDING);
    }

    @Test
    void doneAtDefaultsToTodayInRecifeAndCannotBeInTheFuture() {
        assertThat(validation.checkMarking(mark(ObligationStatus.DONE, null, null, null)).doneAt()).isEqualTo(LocalDate.of(2026, 11, 30));
        assertThatThrownBy(() -> validation.checkMarking(mark(ObligationStatus.DONE, null, LocalDate.of(2026, 12, 1), null)))
                .extracting(e -> ((BadRequestException) e).getCode()).isEqualTo("error.obligation.done.date.invalid");
    }

    @Test
    void notesAreCappedAtFiveHundredCharacters() {
        assertThat(validation.checkMarking(mark(ObligationStatus.DONE, null, null, "x".repeat(500))).notes()).hasSize(500);
        assertThatThrownBy(() -> validation.checkMarking(mark(ObligationStatus.DONE, null, null, "x".repeat(501))))
                .extracting(e -> ((BadRequestException) e).getCode()).isEqualTo("error.obligation.notes.invalid");
    }

    @Test
    void ca11_aFutureCompetenceCannotBeMarked_theCurrentOneCan() {
        assertThatThrownBy(() -> validation.checkNotFuture(YearMonth.parse("2027-01")))
                .extracting(e -> ((BadRequestException) e).getCode()).isEqualTo("error.obligation.competence.future");
        validation.checkNotFuture(YearMonth.parse("2026-11"));
        validation.checkNotFuture(YearMonth.parse("2026-10"));
    }

    @Test
    void theCompetenceDefaultsToThePreviousMonthAndRefusesGarbage() {
        assertThat(validation.competenceOrPrevious(null)).isEqualTo(YearMonth.parse("2026-10"));
        assertThat(validation.competenceOrPrevious(" 2026-05 ")).isEqualTo(YearMonth.parse("2026-05"));
        assertThatThrownBy(() -> validation.competenceOrPrevious("05/2026"))
                .extracting(e -> ((BadRequestException) e).getCode()).isEqualTo("error.obligation.competence.invalid");
    }
}
