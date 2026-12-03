package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.config.CapturePriorityProperties;
import br.com.cshub.taxify.config.SefazCteProperties;
import br.com.cshub.taxify.domain.capture.cte.CteNsu;
import br.com.cshub.taxify.domain.capture.cte.CteRunCounters;
import br.com.cshub.taxify.domain.capture.cte.SefazCteDistControl;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.xml.NfseAdnControl;
import br.com.cshub.taxify.domain.xml.SefazDistControl;
import br.com.cshub.taxify.dto.capture.SyncNowSourceDTO;
import br.com.cshub.taxify.enumerated.SyncNowNotApplicableReason;
import br.com.cshub.taxify.enumerated.SyncNowSource;
import br.com.cshub.taxify.enumerated.SyncNowSourceStatus;
import br.com.cshub.taxify.repository.NfseAdnControlRepository;
import br.com.cshub.taxify.repository.SefazCteDistControlRepository;
import br.com.cshub.taxify.repository.SefazDistControlRepository;
import br.com.cshub.taxify.service.NfseAdnService;
import br.com.cshub.taxify.service.SefazCteDistService;
import br.com.cshub.taxify.service.SefazDistService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** SNA-RN-02 to 04 and 09 with the numbers of the spec (CT-SNA-01 to 03, 05 to 07). */
class SyncNowDispatcherTest {

    private static final ZoneId RECIFE = ZoneId.of("America/Recife");
    /** 10:20 in Recife (CT-SNA-02). */
    private static final Instant NOW = LocalDateTime.of(2026, 12, 3, 10, 20).atZone(RECIFE).toInstant();

    private final CaptureSourceEligibility eligibility = mock(CaptureSourceEligibility.class);
    private final SefazDistControlRepository sefazControls = mock(SefazDistControlRepository.class);
    private final SefazCteDistControlRepository cteControls = mock(SefazCteDistControlRepository.class);
    private final NfseAdnControlRepository adnControls = mock(NfseAdnControlRepository.class);
    private final SefazDistService nfe = mock(SefazDistService.class);
    private final SefazCteDistService cte = mock(SefazCteDistService.class);
    private final NfseAdnService adn = mock(NfseAdnService.class);
    private final List<Runnable> held = new ArrayList<>();
    private final Company company = new Company(UUID.randomUUID());
    private SyncNowDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        CapturePriorityProperties properties = new CapturePriorityProperties();
        properties.setMaxConcurrent(4);
        SefazCteProperties cteProperties = new SefazCteProperties();
        dispatcher = new SyncNowDispatcher(eligibility, sefazControls, cteControls, adnControls, nfe, cte, adn, cteProperties,
                properties, Clock.fixed(NOW, RECIFE));
        dispatcher.setExecutor(Runnable::run);
        when(eligibility.sefazNfe(company)).thenReturn(Optional.empty());
        when(eligibility.sefazCte(company)).thenReturn(Optional.empty());
        when(eligibility.adn(company)).thenReturn(Optional.empty());
        when(sefazControls.findByCompany_Id(company.getId())).thenReturn(Optional.empty());
        when(cteControls.find(company.getId())).thenReturn(Optional.empty());
        when(adnControls.findByCompany_Id(company.getId())).thenReturn(Optional.empty());
        when(nfe.tryReserve(company.getId())).thenReturn("nfe-1");
        when(cte.tryReserve(company.getId())).thenReturn("cte-1");
        when(adn.tryReserve(company.getId())).thenReturn("adn-1");
        when(cte.capture(any(), anyInt(), anyString())).thenReturn(new SefazCteDistService.Outcome(SefazCteDistService.Result.RAN,
                SefazCteDistControl.Status.OK, CteRunCounters.NONE, null));
    }

    private static List<SyncNowSourceStatus> statuses(List<SyncNowSourceDTO> lines) {
        return lines.stream().map(SyncNowSourceDTO::status).toList();
    }

    @Test
    void everythingAptStartsTheThreeInSequenceAndReleasesThem() {
        // CT-SNA-01
        List<SyncNowSourceDTO> lines = dispatcher.dispatch(company);

        assertThat(lines).extracting(SyncNowSourceDTO::source)
                .containsExactly(SyncNowSource.SEFAZ_NFE, SyncNowSource.SEFAZ_CTE, SyncNowSource.ADN);
        assertThat(statuses(lines)).containsOnly(SyncNowSourceStatus.STARTED);
        InOrder order = inOrder(nfe, cte, adn);
        order.verify(nfe).capture(company, "nfe-1");
        order.verify(nfe).release(company.getId(), "nfe-1");
        order.verify(cte).capture(any(), anyInt(), any());
        order.verify(cte).release(company.getId(), "cte-1");
        order.verify(adn).capture(company, "adn-1");
        order.verify(adn).release(company.getId(), "adn-1");
    }

    @Test
    void aSourceWaitsOnlyWhileItsNextQueryIsAfterNow() {
        // CT-SNA-02: NF-e 11:12 (JVM zone, as stored), CT-e null, ADN 10:19
        LocalDateTime elevenTwelve = LocalDateTime.of(2026, 12, 3, 11, 12).atZone(RECIFE)
                .withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
        LocalDateTime tenNineteen = LocalDateTime.of(2026, 12, 3, 10, 19).atZone(RECIFE)
                .withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
        SefazDistControl nfeControl = new SefazDistControl();
        nfeControl.setNextQueryAt(elevenTwelve);
        NfseAdnControl adnControl = new NfseAdnControl();
        adnControl.setNextQueryAt(tenNineteen);
        when(sefazControls.findByCompany_Id(company.getId())).thenReturn(Optional.of(nfeControl));
        when(adnControls.findByCompany_Id(company.getId())).thenReturn(Optional.of(adnControl));

        List<SyncNowSourceDTO> lines = dispatcher.dispatch(company);

        assertThat(statuses(lines)).containsExactly(SyncNowSourceStatus.WAITING, SyncNowSourceStatus.STARTED,
                SyncNowSourceStatus.STARTED);
        assertThat(lines.get(0).retryAt()).isEqualTo(OffsetDateTime.parse("2026-12-03T11:12:00-03:00"));
        verify(nfe, never()).tryReserve(any());
        verify(nfe, never()).capture(any(), anyString());
    }

    @Test
    void theCteWaitInUtcAndTheBorderAtExactlyNow() {
        // CT-SNA-03: next_query_at = now exactly is not a wait
        assertThat(SyncNowDispatcher.retryAt(NOW, NOW)).isEmpty();
        assertThat(SyncNowDispatcher.retryAt(NOW.plusSeconds(1), NOW)).contains(NOW.plusSeconds(1));
        assertThat(SyncNowDispatcher.retryAt(null, NOW)).isEmpty();
        when(cteControls.find(company.getId())).thenReturn(Optional.of(new SefazCteDistControl("1", company.getId(), CteNsu.ZERO,
                null, NOW.plusSeconds(3600), null, null, null, null, null, null, null, null, null, null, false)));

        List<SyncNowSourceDTO> lines = dispatcher.dispatch(company);

        assertThat(lines.get(1).status()).isEqualTo(SyncNowSourceStatus.WAITING);
        assertThat(lines.get(1).retryAt()).isEqualTo(OffsetDateTime.parse("2026-12-03T11:20:00-03:00"));
    }

    @Test
    void aReservationHeldElsewhereIsAlreadyRunning() {
        // CA-SNA-03 / CT-SNA-04: the other click or the scheduler on the other instance holds the NF-e
        when(nfe.tryReserve(company.getId())).thenReturn(null);

        List<SyncNowSourceDTO> lines = dispatcher.dispatch(company);

        assertThat(statuses(lines)).containsExactly(SyncNowSourceStatus.ALREADY_RUNNING, SyncNowSourceStatus.STARTED,
                SyncNowSourceStatus.STARTED);
        verify(nfe, never()).capture(any(), anyString());
    }

    @Test
    void aFailingNfeStillReleasesAndTheOthersRun() {
        // CT-SNA-06
        when(nfe.capture(company, "nfe-1")).thenThrow(new IllegalStateException("boom"));

        dispatcher.dispatch(company);

        verify(nfe).release(company.getId(), "nfe-1");
        verify(cte).capture(any(), anyInt(), any());
        verify(adn).capture(company, "adn-1");
    }

    @Test
    void withoutABackgroundSlotNothingIsReserved() {
        // CT-SNA-07: four runs held on this instance, the fifth click
        dispatcher.setExecutor(held::add);
        for (int i = 0; i < 4; i++) {
            Company other = new Company(UUID.randomUUID());
            when(eligibility.sefazNfe(other)).thenReturn(Optional.empty());
            when(eligibility.sefazCte(other)).thenReturn(Optional.of(SyncNowNotApplicableReason.SOURCE_DISABLED));
            when(eligibility.adn(other)).thenReturn(Optional.of(SyncNowNotApplicableReason.NOT_IN_PLAN));
            when(sefazControls.findByCompany_Id(other.getId())).thenReturn(Optional.empty());
            when(nfe.tryReserve(other.getId())).thenReturn("nfe-other");
            dispatcher.dispatch(other);
        }

        List<SyncNowSourceDTO> lines = dispatcher.dispatch(company);

        assertThat(lines).allSatisfy(line -> {
            assertThat(line.status()).isEqualTo(SyncNowSourceStatus.REFUSED);
            assertThat(line.code()).isEqualTo("error.capture.syncnow.busy");
        });
        verify(nfe, never()).tryReserve(company.getId());
        verify(cte, never()).tryReserve(any());
        // a slot comes back when a run ends
        held.get(0).run();
        assertThat(statuses(dispatcher.dispatch(company))).containsOnly(SyncNowSourceStatus.STARTED);
    }

    @Test
    void nothingReservedGivesTheSlotBackAtOnce() {
        when(nfe.tryReserve(any())).thenReturn(null);
        when(cte.tryReserve(any())).thenReturn(null);
        when(adn.tryReserve(any())).thenReturn(null);
        dispatcher.setExecutor(held::add);
        for (int i = 0; i < 6; i++) {
            assertThat(statuses(dispatcher.dispatch(company))).containsOnly(SyncNowSourceStatus.ALREADY_RUNNING);
        }
        assertThat(held).isEmpty();
    }

    @Test
    void notApplicableSourcesKeepTheirReasonAndAreNeverReserved() {
        // CA-SNA-04 / CT-SNA-08
        when(eligibility.sefazNfe(company)).thenReturn(Optional.of(SyncNowNotApplicableReason.UF_NOT_COVERED));
        when(eligibility.sefazCte(company)).thenReturn(Optional.of(SyncNowNotApplicableReason.UF_NOT_COVERED));
        when(eligibility.adn(company)).thenReturn(Optional.of(SyncNowNotApplicableReason.NOT_IN_PLAN));

        List<SyncNowSourceDTO> lines = dispatcher.dispatch(company);

        assertThat(lines).extracting(SyncNowSourceDTO::notApplicableReason).containsExactly(
                SyncNowNotApplicableReason.UF_NOT_COVERED, SyncNowNotApplicableReason.UF_NOT_COVERED,
                SyncNowNotApplicableReason.NOT_IN_PLAN);
        verify(nfe, never()).tryReserve(any());
        verify(cte, never()).tryReserve(any());
        verify(adn, never()).tryReserve(any());
    }
}
