package br.com.cshub.taxify.domain.capture;

import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Facts;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Origin;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.OriginCounts;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Present;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.ProviderCount;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.ReasonCode;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Result;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Role;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Row;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Side;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Signal;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.SignalChannel;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.SignalKind;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Status;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules.Type;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** CMP-RN-01 to 10, 13, 14 and 16 with the numbers of the spec (spec 2026-11-30, fictitious data). */
class CaptureCompletenessRulesTest {

    private static final YearMonth NOV = YearMonth.of(2026, 11);
    private static final YearMonth OCT = YearMonth.of(2026, 10);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 30, 10, 0);
    private static final LocalDateTime COUNTED = LocalDateTime.of(2026, 11, 30, 8, 12);
    private static final LocalDate FROM = LocalDate.of(2026, 11, 1);
    private static final LocalDate TO = LocalDate.of(2026, 11, 29);

    /** A builder of the facts of one company; the defaults are a company with SIEG, both NF-e sides counted at 08:12. */
    private static final class Scenario {
        final List<ProviderCount> counts = new ArrayList<>();
        final List<Present> presents = new ArrayList<>();
        final List<Present> civil = new ArrayList<>();
        final List<OriginCounts> origins = new ArrayList<>();
        final List<Signal> signals = new ArrayList<>();
        boolean siegRow = true;
        boolean entitled = true;
        LocalDateTime now = NOW;
        int matchMinutes = 10;

        Scenario nfe(Side side, int total) {
            counts.add(new ProviderCount(Type.NFE, side, NOV, FROM, TO, total, COUNTED, false));
            return this;
        }

        Scenario count(Type type, Side side, Integer total, LocalDateTime countedAt) {
            counts.add(new ProviderCount(type, side, NOV, null, null, total, countedAt, false));
            return this;
        }

        Scenario present(Type type, Side side, Role role, long count) {
            presents.add(new Present(type, side, NOV, role, count));
            return this;
        }

        Result result() {
            return CaptureCompletenessRules.evaluate(new Facts(siegRow, entitled, NOV, now, 24, matchMinutes, counts, presents,
                    civil.isEmpty() ? null : civil, origins.isEmpty() ? null : origins, signals));
        }
    }

    private static Row row(Result result, Type type, Side side) {
        return result.rows().stream().filter(row -> row.type() == type && row.side() == side && row.month().equals(NOV))
                .findFirst().orElse(null);
    }

    // ---- CMP-RN-01, 07, 11 (CA-CMP-01, 02, 03; CT-01, 02, 03)

    @Test
    void issuedFromTheNsuAreCompleteWhenTheTotalIsReached() {
        Result result = new Scenario().nfe(Side.ISSUED, 5429).nfe(Side.RECEIVED, 0)
                .present(Type.NFE, Side.ISSUED, Role.ISSUER, 5429).result();

        Row issued = row(result, Type.NFE, Side.ISSUED);
        assertThat(issued.present()).isEqualTo(5429);
        assertThat(issued.missing()).isZero();
        assertThat(issued.status()).isEqualTo(Status.COMPLETE);
        assertThat(result.status()).isEqualTo(Status.COMPLETE);
    }

    @Test
    void receivedShortOfTheTotalIsMissingTheDifference() {
        Result result = new Scenario().nfe(Side.RECEIVED, 2502).nfe(Side.ISSUED, 10)
                .present(Type.NFE, Side.RECEIVED, Role.RECIPIENT, 2500).present(Type.NFE, Side.ISSUED, Role.ISSUER, 10).result();

        assertThat(row(result, Type.NFE, Side.RECEIVED).missing()).isEqualTo(2);
        assertThat(row(result, Type.NFE, Side.RECEIVED).status()).isEqualTo(Status.MISSING);
        assertThat(result.status()).isEqualTo(Status.MISSING);
        assertThat(result.missingTotal()).isEqualTo(2);
        assertThat(result.missing()).extracting(CaptureCompletenessRules.Missing::type).containsExactly(Type.NFE);
    }

    @Test
    void moreInTaxifyThanTheTotalIsNeverAMissingNote() {
        Result result = new Scenario().nfe(Side.RECEIVED, 687).nfe(Side.ISSUED, 0)
                .present(Type.NFE, Side.RECEIVED, Role.RECIPIENT, 703).result();

        assertThat(row(result, Type.NFE, Side.RECEIVED).missing()).isZero();
        assertThat(row(result, Type.NFE, Side.RECEIVED).status()).isEqualTo(Status.COMPLETE);
    }

    @Test
    void theFourProductionCasesWithSyntheticNumbers() {
        // CA-CMP-16: present / total of the issued side - 1020/1000, 98/100, 300/300 and 280/300
        int[][] cases = {{1020, 1000, 0}, {98, 100, 2}, {300, 300, 0}, {280, 300, 20}};
        for (int[] value : cases) {
            Result result = new Scenario().nfe(Side.ISSUED, value[1]).nfe(Side.RECEIVED, 0)
                    .present(Type.NFE, Side.ISSUED, Role.ISSUER, value[0]).result();
            assertThat(row(result, Type.NFE, Side.ISSUED).missing()).isEqualTo(value[2]);
            assertThat(result.status()).isEqualTo(value[2] == 0 ? Status.COMPLETE : Status.MISSING);
        }
    }

    // ---- CMP-RN-01 sides (CA-CMP-18, 20; CT-19)

    @Test
    void eachSideCountsOnlyItsOwnRoleAndNeverTheOtherTypes() {
        Scenario scenario = new Scenario().nfe(Side.ISSUED, 1401).nfe(Side.RECEIVED, 1424)
                .present(Type.NFE, Side.ISSUED, Role.ISSUER, 1401).present(Type.NFE, Side.RECEIVED, Role.RECIPIENT, 1424)
                .present(Type.NFCE, Side.ISSUED, Role.ISSUER, 5);
        // the other window's counts are in the facts too: the issued window also holds the recipient notes
        scenario.present(Type.NFE, Side.ISSUED, Role.RECIPIENT, 1424).present(Type.NFE, Side.RECEIVED, Role.ISSUER, 1401);
        Result result = scenario.result();

        assertThat(row(result, Type.NFE, Side.ISSUED).present()).isEqualTo(1401);
        assertThat(row(result, Type.NFE, Side.RECEIVED).present()).isEqualTo(1424);
        assertThat(row(result, Type.NFCE, Side.ISSUED).present()).isEqualTo(5);
    }

    @Test
    void otherParticipationsAreOnlyAnInformativeLine() {
        // CA-CMP-20: SIEG CnpjDest 10, 10 RECIPIENT and 60 of other roles
        Result result = new Scenario().nfe(Side.RECEIVED, 10).nfe(Side.ISSUED, 0)
                .present(Type.NFE, Side.RECEIVED, Role.RECIPIENT, 10).present(Type.NFE, Side.RECEIVED, Role.OTHER, 60).result();

        assertThat(row(result, Type.NFE, Side.RECEIVED).status()).isEqualTo(Status.COMPLETE);
        Row other = row(result, Type.NFE, Side.OTHER_ROLES);
        assertThat(other.present()).isEqualTo(60);
        assertThat(other.status()).isNull();
        assertThat(other.reference()).isNull();
        assertThat(result.missingTotal()).isZero();
    }

    // ---- CMP-RN-02 (CA-CMP-04, 19; CT-20, 21)

    @Test
    void theTotalCoversUpToTheUtcDayItWasCounted() {
        // counted 27/11 10:00 Recife = 27/11 13:00 UTC; the window moved on to 29/11
        assertThat(CaptureCompletenessRules.effectiveEnd(LocalDate.of(2026, 11, 29), LocalDateTime.of(2026, 11, 27, 10, 0)))
                .isEqualTo(LocalDate.of(2026, 11, 27));
        // counted 29/11 22:00 Recife = 30/11 01:00 UTC; the window ends before: min(29/11, 30/11)
        assertThat(CaptureCompletenessRules.effectiveEnd(LocalDate.of(2026, 11, 29), LocalDateTime.of(2026, 11, 29, 22, 0)))
                .isEqualTo(LocalDate.of(2026, 11, 29));
        assertThat(CaptureCompletenessRules.effectiveEnd(LocalDate.of(2026, 11, 29), null)).isEqualTo(LocalDate.of(2026, 11, 29));
    }

    @Test
    void anOldCountIsMarkedStaleAndTheWindowIsCutAtTheCountedDay() {
        Scenario scenario = new Scenario();
        scenario.counts.add(new ProviderCount(Type.NFE, Side.ISSUED, NOV, FROM, TO, 117, LocalDateTime.of(2026, 11, 27, 10, 0), false));
        scenario.counts.add(new ProviderCount(Type.NFE, Side.RECEIVED, NOV, FROM, TO, 0, COUNTED, false));
        Result result = scenario.present(Type.NFE, Side.ISSUED, Role.ISSUER, 117).result();

        Row issued = row(result, Type.NFE, Side.ISSUED);
        assertThat(issued.windowTo()).isEqualTo(LocalDate.of(2026, 11, 27));
        assertThat(issued.present()).isEqualTo(117);
        assertThat(issued.missing()).isZero();
        assertThat(issued.referenceStale()).isTrue();
        assertThat(row(result, Type.NFE, Side.RECEIVED).referenceStale()).isFalse();
    }

    // ---- CMP-RN-05, 06 (CA-CMP-05, 06; CT-06 to 09)

    @Test
    void transportDocumentsCompareOnlyTheTotalOfBothSides() {
        Scenario scenario = new Scenario().nfe(Side.ISSUED, 0).nfe(Side.RECEIVED, 0)
                .count(Type.CTE, Side.ISSUED, 3, COUNTED).count(Type.CTE, Side.RECEIVED, 5, COUNTED);
        Result result = scenario.present(Type.CTE, Side.ISSUED, Role.ISSUER, 1).present(Type.CTE, Side.ISSUED, Role.OTHER, 8).result();

        Row cte = row(result, Type.CTE, Side.BOTH);
        assertThat(cte.present()).isEqualTo(9);
        assertThat(cte.reference().total()).isEqualTo(8);
        assertThat(cte.reference().issued()).isEqualTo(3);
        assertThat(cte.reference().received()).isEqualTo(5);
        assertThat(cte.status()).isEqualTo(Status.COMPLETE);
    }

    @Test
    void aTransportTotalWithOnlyOneSideHasNoReference() {
        Result result = new Scenario().nfe(Side.ISSUED, 0).nfe(Side.RECEIVED, 0)
                .count(Type.CTE, Side.ISSUED, 3, COUNTED).result();

        assertThat(row(result, Type.CTE, Side.BOTH).status()).isEqualTo(Status.NO_REFERENCE);
        assertThat(row(result, Type.CTE, Side.BOTH).reason()).isEqualTo(ReasonCode.INCOMPLETE_SUM);
    }

    @Test
    void sidesCountedInDifferentWindowsHaveNoReferenceForTheServiceInvoices() {
        Scenario scenario = new Scenario();
        scenario.counts.add(new ProviderCount(Type.NFE, Side.ISSUED, NOV, FROM, TO, 0, COUNTED, false));
        scenario.counts.add(new ProviderCount(Type.NFE, Side.RECEIVED, NOV, FROM, LocalDate.of(2026, 11, 28), 0, COUNTED, false));
        Result result = scenario.count(Type.NFSE, Side.ISSUED, 4, COUNTED).count(Type.NFSE, Side.RECEIVED, 2, COUNTED).result();

        assertThat(row(result, Type.NFSE, Side.BOTH).status()).isEqualTo(Status.NO_REFERENCE);
        assertThat(row(result, Type.NFSE, Side.BOTH).reason()).isEqualTo(ReasonCode.DIFFERENT_WINDOWS);
    }

    @Test
    void aCountMadeInAnotherVerificationHasNoReference() {
        // CT-09: 9 minutes after the NF-e is fine, 11 is not (limit 10); CA-CMP-06: 2 days before
        Result nine = new Scenario().nfe(Side.ISSUED, 5).nfe(Side.RECEIVED, 0)
                .count(Type.NFCE, Side.ISSUED, 5, COUNTED.plusMinutes(9)).present(Type.NFCE, Side.ISSUED, Role.ISSUER, 5).result();
        Result eleven = new Scenario().nfe(Side.ISSUED, 5).nfe(Side.RECEIVED, 0)
                .count(Type.NFCE, Side.ISSUED, 5, COUNTED.plusMinutes(11)).result();
        Result twoDays = new Scenario().nfe(Side.ISSUED, 5).nfe(Side.RECEIVED, 0)
                .count(Type.NFCE, Side.ISSUED, 5, COUNTED.minusDays(2)).result();

        assertThat(row(nine, Type.NFCE, Side.ISSUED).status()).isEqualTo(Status.COMPLETE);
        assertThat(row(eleven, Type.NFCE, Side.ISSUED).status()).isEqualTo(Status.NO_REFERENCE);
        assertThat(row(eleven, Type.NFCE, Side.ISSUED).reason()).isEqualTo(ReasonCode.OTHER_VERIFICATION);
        assertThat(row(twoDays, Type.NFCE, Side.ISSUED).reason()).isEqualTo(ReasonCode.OTHER_VERIFICATION);
    }

    @Test
    void theReceivedNfceLineOnlyShowsWithAReferenceOrNotes() {
        Result empty = new Scenario().nfe(Side.ISSUED, 0).nfe(Side.RECEIVED, 0)
                .count(Type.NFCE, Side.RECEIVED, 0, COUNTED).result();
        Result withNotes = new Scenario().nfe(Side.ISSUED, 0).nfe(Side.RECEIVED, 0)
                .count(Type.NFCE, Side.RECEIVED, 0, COUNTED).present(Type.NFCE, Side.RECEIVED, Role.RECIPIENT, 2).result();

        assertThat(row(empty, Type.NFCE, Side.RECEIVED)).isNull(); // CT-06: 0 of 0 is not shown
        Result noReference = new Scenario().nfe(Side.ISSUED, 0).nfe(Side.RECEIVED, 0).result();
        assertThat(row(noReference, Type.NFCE, Side.RECEIVED)).isNull();
        assertThat(row(withNotes, Type.NFCE, Side.RECEIVED).present()).isEqualTo(2);
    }

    // ---- CMP-RN-08, 10 (CA-CMP-07; CT-10, 11)

    @Test
    void aNsuGapOnACompleteCompanyIsNotGuaranteed() {
        Scenario scenario = new Scenario().nfe(Side.ISSUED, 5).nfe(Side.RECEIVED, 0).present(Type.NFE, Side.ISSUED, Role.ISSUER, 5);
        scenario.signals.add(new Signal(SignalChannel.SIEG_NSU, SignalKind.GAP, 1200L, 1210L, null));

        assertThat(scenario.result().status()).isEqualTo(Status.NOT_GUARANTEED);
    }

    @Test
    void readFailuresAreNotGuaranteedButAMissingNoteStillWins() {
        Scenario ok = new Scenario().nfe(Side.ISSUED, 5).nfe(Side.RECEIVED, 0).present(Type.NFE, Side.ISSUED, Role.ISSUER, 5);
        ok.signals.add(new Signal(SignalChannel.SIEG_NSU, SignalKind.READ_FAILURES, null, null, 2));
        Scenario missing = new Scenario().nfe(Side.ISSUED, 5).nfe(Side.RECEIVED, 0).present(Type.NFE, Side.ISSUED, Role.ISSUER, 4);
        missing.signals.add(new Signal(SignalChannel.SIEG_NSU, SignalKind.READ_FAILURES, null, null, 2));

        assertThat(ok.result().status()).isEqualTo(Status.NOT_GUARANTEED);
        assertThat(missing.result().status()).isEqualTo(Status.MISSING);
    }

    @Test
    void aSefazQueueBehindDoesNotDowngradeTheCompany() {
        Scenario scenario = new Scenario().nfe(Side.ISSUED, 5).nfe(Side.RECEIVED, 0).present(Type.NFE, Side.ISSUED, Role.ISSUER, 5);
        scenario.signals.add(new Signal(SignalChannel.SEFAZ, SignalKind.BEHIND, null, null, null));

        assertThat(scenario.result().status()).isEqualTo(Status.COMPLETE);
        assertThat(scenario.result().signals()).hasSize(1);
    }

    @Test
    void aLineWithoutReferenceAmongCompleteOnesLeavesTheCompanyComplete() {
        Result result = new Scenario().nfe(Side.ISSUED, 5).nfe(Side.RECEIVED, 0).present(Type.NFE, Side.ISSUED, Role.ISSUER, 5).result();

        assertThat(row(result, Type.CTE, Side.BOTH).status()).isEqualTo(Status.NO_REFERENCE);
        assertThat(result.status()).isEqualTo(Status.COMPLETE);
    }

    // ---- CMP-RN-09 (CA-CMP-08)

    @Test
    void whenOnlyUploadsCoverTheTotalTheLineIsCompleteWithANotice() {
        Scenario scenario = new Scenario().nfe(Side.RECEIVED, 10).nfe(Side.ISSUED, 0)
                .present(Type.NFE, Side.RECEIVED, Role.RECIPIENT, 10);
        Map<Origin, Integer> by = new EnumMap<>(Origin.class);
        by.put(Origin.SIEG_NSU, 9);
        by.put(Origin.UPLOAD, 1);
        scenario.origins.add(new OriginCounts(Type.NFE, Side.RECEIVED, NOV, Role.RECIPIENT, by, 9));
        Result result = scenario.result();

        Row received = row(result, Type.NFE, Side.RECEIVED);
        assertThat(received.status()).isEqualTo(Status.COMPLETE);
        assertThat(received.siegDelivered()).isEqualTo(9);
        assertThat(received.notice().reference()).isEqualTo(10);
        assertThat(received.notice().otherOrigin()).isEqualTo(1);
        assertThat(result.missingTotal()).isZero();
    }

    @Test
    void aNoteWithTwoOriginsCountsOnceInThePresentAndInEachOrigin() {
        // CA-CMP-09
        Scenario scenario = new Scenario().nfe(Side.RECEIVED, 1).nfe(Side.ISSUED, 0).present(Type.NFE, Side.RECEIVED, Role.RECIPIENT, 1);
        Map<Origin, Integer> by = new EnumMap<>(Origin.class);
        by.put(Origin.SIEG_NSU, 1);
        by.put(Origin.SEFAZ, 1);
        by.put(Origin.UPLOAD, 0);
        scenario.origins.add(new OriginCounts(Type.NFE, Side.RECEIVED, NOV, Role.RECIPIENT, by, 1));
        Row received = row(scenario.result(), Type.NFE, Side.RECEIVED);

        assertThat(received.present()).isEqualTo(1);
        assertThat(received.bySource()).containsEntry(Origin.SIEG_NSU, 1).containsEntry(Origin.SEFAZ, 1).doesNotContainKey(Origin.UPLOAD);
        assertThat(received.notice()).isNull();
    }

    // ---- previous month (CA-CMP-14; CT-05)

    @Test
    void theClosedMonthStillShowsItsMissingNotes() {
        Scenario scenario = new Scenario().nfe(Side.ISSUED, 0).nfe(Side.RECEIVED, 0);
        scenario.counts.add(new ProviderCount(Type.NFE, Side.ISSUED, OCT, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), 10,
                LocalDateTime.of(2026, 11, 2, 9, 0), true));
        scenario.presents.add(new Present(Type.NFE, Side.ISSUED, OCT, Role.ISSUER, 7));
        Result result = scenario.result();

        assertThat(result.status()).isEqualTo(Status.MISSING);
        assertThat(result.missing()).singleElement().satisfies(missing -> {
            assertThat(missing.month()).isEqualTo(OCT);
            assertThat(missing.count()).isEqualTo(3);
        });
        // only the lines with a reference stay in the closed month
        assertThat(result.rows().stream().filter(row -> row.month().equals(OCT))).hasSize(1);
    }

    // ---- CMP-RN-14 (CA-CMP-15)

    @Test
    void aCompanyWithoutSiegShowsTheCivilMonthWithoutReference() {
        Scenario scenario = new Scenario();
        scenario.siegRow = false;
        scenario.civil.add(new Present(Type.NFE, null, NOV, Role.RECIPIENT, 40));
        Result result = scenario.result();

        Row received = row(result, Type.NFE, Side.RECEIVED);
        assertThat(received.present()).isEqualTo(40);
        assertThat(received.status()).isEqualTo(Status.NO_REFERENCE);
        assertThat(received.reason()).isEqualTo(ReasonCode.NOT_USING_SIEG);
        assertThat(received.civilMonth()).isTrue();
        assertThat(result.status()).isEqualTo(Status.NO_REFERENCE);
    }

    @Test
    void withoutThePlanTheSiegCountsAreIgnored() {
        Scenario scenario = new Scenario().nfe(Side.ISSUED, 100).present(Type.NFE, Side.ISSUED, Role.ISSUER, 1);
        scenario.entitled = false;

        assertThat(scenario.result().status()).isEqualTo(Status.NO_REFERENCE);
        assertThat(row(scenario.result(), Type.NFE, Side.ISSUED).reason()).isEqualTo(ReasonCode.NOT_USING_SIEG);
    }

    @Test
    void aMonthWithoutWindowHasNoReferenceYet() {
        Scenario scenario = new Scenario();
        scenario.counts.add(new ProviderCount(Type.NFE, Side.ISSUED, NOV, null, null, 10, COUNTED, false));

        assertThat(row(scenario.result(), Type.NFE, Side.ISSUED).reason()).isEqualTo(ReasonCode.NO_COUNT);
        assertThat(row(scenario.result(), Type.NFE, Side.ISSUED).present()).isNull();
    }
}
