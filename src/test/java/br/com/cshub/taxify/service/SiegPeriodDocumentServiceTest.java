package br.com.cshub.taxify.service;

import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.document.Document;
import br.com.cshub.taxify.domain.fiscaldocument.CapturePeriodCount;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.domain.fiscaldocument.ProviderKey;
import br.com.cshub.taxify.dto.sieg.XmlDownloadResultDTO;
import br.com.cshub.taxify.enumerated.CaptureSide;
import br.com.cshub.taxify.enumerated.DocumentTypeEnum;
import br.com.cshub.taxify.enumerated.FiscalDocumentType;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.exception.SiegIntegrationException;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlSide;
import br.com.cshub.taxify.integration.fiscalxml.PeriodDocumentType;
import br.com.cshub.taxify.integration.fiscalxml.PeriodDocumentsResult;
import br.com.cshub.taxify.integration.sieg.SiegClient;
import br.com.cshub.taxify.integration.sieg.SiegDocumentCounts;
import br.com.cshub.taxify.integration.sieg.SiegDownloadXmlsRequest;
import br.com.cshub.taxify.repository.FiscalDocumentRepository;
import br.com.cshub.taxify.support.InMemoryCaptureCounts;
import br.com.cshub.taxify.validation.CompanyValidation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * CT-e and NFC-e of the SIEG period mode (stages SIEG_CTE and SIEG_NFCE): the count decides whether to ask, the page
 * starts after what SIEG delivered, a short end re-reads from the first page. SIEG simulated; fictitious CNPJ.
 */
class SiegPeriodDocumentServiceTest {

    private static final ZoneId RECIFE = ZoneId.of("America/Recife");
    private static final String CNPJ = "11222333000181";
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 20);
    private static final LocalDate FROM = TODAY.withDayOfMonth(1);

    private final SiegClient sieg = mock(SiegClient.class);
    private final FiscalXmlIntegrationService integration = mock(FiscalXmlIntegrationService.class);
    private final FiscalDocumentRepository documents = mock(FiscalDocumentRepository.class);
    private final CompanyValidation companyValidation = mock(CompanyValidation.class);
    private final FirmIntegrationService firmIntegrations = mock(FirmIntegrationService.class);
    private final InMemoryCaptureCounts counts = new InMemoryCaptureCounts();
    private final Clock clock = Clock.fixed(ZonedDateTime.of(TODAY.atTime(10, 0), RECIFE).toInstant(), RECIFE);
    private final Company company = new Company(UUID.fromString("00000000-0000-0000-0000-00000000c7e1"));
    /** What SIEG delivered (PERIOD) so far, read by the service before and after each page. */
    private final List<Integer> deliveredAnswers = new ArrayList<>();

    private SiegPeriodDocumentService service;

    @BeforeEach
    void setUp() {
        company.setDocument(new Document(CNPJ, DocumentTypeEnum.CNPJ));
        AccountingFirm firm = new AccountingFirm(UUID.randomUUID());
        company.setAccountingFirm(firm);
        when(companyValidation.checkExist(company.getId())).thenReturn(company);
        when(firmIntegrations.getApiKey(firm.getId(), IntegrationType.SIEG)).thenReturn("chave-ficticia");
        service = new SiegPeriodDocumentService(sieg, integration, documents, counts.service(), companyValidation, firmIntegrations,
                null, clock);
    }

    private void delivered(Integer... answers) {
        deliveredAnswers.clear();
        Collections.addAll(deliveredAnswers, answers);
        org.mockito.stubbing.Answer<Long> next = call -> (long) (deliveredAnswers.size() > 1 ? deliveredAnswers.removeFirst()
                : deliveredAnswers.getFirst());
        when(documents.countCteDeliveredBy(any(), anyBoolean(), any(), any(), any(), any())).thenAnswer(next);
        when(documents.countNfceDeliveredBy(any(), anyBoolean(), any(), any(), any(), any())).thenAnswer(next);
    }

    private static List<byte[]> page(int size) {
        List<byte[]> xmls = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            xmls.add(new byte[]{1});
        }
        return xmls;
    }

    private static XmlDownloadResultDTO stored(int notes, int persistedNew) {
        return new XmlDownloadResultDTO(notes, notes, persistedNew, notes - persistedNew, 0, List.of(), List.of(), 0);
    }

    private CapturePeriodCount row(FiscalDocumentType type, CaptureSide side) {
        return counts.rows().stream().filter(row -> row.getDocumentType() == type && row.getSide() == side).findFirst()
                .orElseThrow();
    }

    @Test
    void aZeroCountOfTheTypeSpendsNoCallAtAll() {
        delivered(0);

        PeriodDocumentsResult result = service.sync(company.getId(), PeriodDocumentType.CTE, FiscalXmlSide.ISSUED, FROM, TODAY, 0);

        assertThat(result.downloaded()).isFalse();
        verify(sieg, never()).countXmls(any(), anyString());
        verify(sieg, never()).downloadXmls(any(), anyString());
        CapturePeriodCount row = row(FiscalDocumentType.CTE, CaptureSide.ISSUED);
        assertThat(row.getProviderTotal()).isZero();
        assertThat(row.getImportedTotal()).isZero();
        assertThat(row.getWindowStart()).isEqualTo(FROM);
    }

    @Test
    void theCteIssuedArePagedAfterWhatSiegDeliveredWithTheirEvents() {
        delivered(50, 53);
        when(sieg.downloadXmls(any(), anyString())).thenReturn(page(3));
        when(integration.ingestCaptured(eq(company), anyList(), eq(DocumentSourceKey.SIEG), eq(RetrievalMode.PERIOD)))
                .thenReturn(stored(3, 3));

        PeriodDocumentsResult result = service.sync(company.getId(), PeriodDocumentType.CTE, FiscalXmlSide.ISSUED, FROM, TODAY, 53);

        ArgumentCaptor<SiegDownloadXmlsRequest> request = ArgumentCaptor.forClass(SiegDownloadXmlsRequest.class);
        verify(sieg).downloadXmls(request.capture(), eq("chave-ficticia"));
        assertThat(request.getValue().xmlType()).isEqualTo(2);
        assertThat(request.getValue().skip()).isEqualTo(50);
        assertThat(request.getValue().take()).isEqualTo(50);
        assertThat(request.getValue().cnpjEmit()).isEqualTo(CNPJ);
        assertThat(request.getValue().cnpjDest()).isNull();
        assertThat(request.getValue().includeEvents()).isTrue();
        assertThat(result.persistedNew()).isEqualTo(3);
        assertThat(result.downloaded()).isTrue();
        verify(sieg, never()).countXmls(any(), anyString());
        CapturePeriodCount row = row(FiscalDocumentType.CTE, CaptureSide.ISSUED);
        assertThat(row.getProviderTotal()).isEqualTo(53);
        assertThat(row.getImportedTotal()).isEqualTo(53);
    }

    @Test
    void theNfceReceivedUseTheirOwnTypeAndTheRecipientFilter() {
        delivered(0, 2);
        when(sieg.downloadXmls(any(), anyString())).thenReturn(page(2));
        when(integration.ingestCaptured(any(), anyList(), any(), any())).thenReturn(stored(2, 2));

        service.sync(company.getId(), PeriodDocumentType.NFCE, FiscalXmlSide.RECEIVED, FROM, TODAY, 2);

        ArgumentCaptor<SiegDownloadXmlsRequest> request = ArgumentCaptor.forClass(SiegDownloadXmlsRequest.class);
        verify(sieg).downloadXmls(request.capture(), anyString());
        assertThat(request.getValue().xmlType()).isEqualTo(4);
        assertThat(request.getValue().cnpjDest()).isEqualTo(CNPJ);
        assertThat(request.getValue().cnpjEmit()).isNull();
        assertThat(request.getValue().skip()).isZero();
    }

    @Test
    void nothingBeyondWhatSiegDeliveredIsNotAskedFor() {
        delivered(7);

        PeriodDocumentsResult result = service.sync(company.getId(), PeriodDocumentType.NFCE, FiscalXmlSide.ISSUED, FROM, TODAY, 7);

        assertThat(result).isEqualTo(PeriodDocumentsResult.NOTHING);
        verify(sieg, never()).downloadXmls(any(), anyString());
    }

    @Test
    void aCountOfTodayOnTheTypesRowIsReusedWithoutAskingSiegAgain() {
        CapturePeriodCount seeded = new CapturePeriodCount(company, ProviderKey.SIEG, FiscalDocumentType.NFCE, CaptureSide.ISSUED,
                YearMonth.from(TODAY));
        seeded.recordProviderCount(0, TODAY.atTime(8, 0));
        counts.rows().add(seeded);
        delivered(0);

        service.sync(company.getId(), PeriodDocumentType.NFCE, FiscalXmlSide.ISSUED, FROM, TODAY, null);

        verify(sieg, never()).countXmls(any(), anyString());
        verify(sieg, never()).downloadXmls(any(), anyString());
    }

    @Test
    void withoutAnyCountOfTodayOneCountServesTheTypeAndRecordsBoth() {
        delivered(0);
        when(sieg.countXmls(any(), anyString())).thenReturn(new SiegDocumentCounts(4, 0, 0, null));

        PeriodDocumentsResult result = service.sync(company.getId(), PeriodDocumentType.NFCE, FiscalXmlSide.ISSUED, FROM, TODAY, null);

        assertThat(result.downloaded()).isFalse();
        ArgumentCaptor<SiegDownloadXmlsRequest> request = ArgumentCaptor.forClass(SiegDownloadXmlsRequest.class);
        verify(sieg, times(1)).countXmls(request.capture(), anyString());
        assertThat(request.getValue().skip()).isZero();
        assertThat(request.getValue().includeEvents()).isNull();
        verify(sieg, never()).downloadXmls(any(), anyString());
        // the NFC-e and CT-e of the same answer are kept (a type SIEG left out is not written there)
        verify(counts.repository()).recordProviderCount(anyString(), eq(company.getId().toString()), eq("SIEG"), eq("NFCE"),
                eq("ISSUED"), eq(YearMonth.from(TODAY).toString()), eq(0), any(LocalDateTime.class));
        assertThat(row(FiscalDocumentType.NFCE, CaptureSide.ISSUED).getProviderTotal()).isZero();
    }

    @Test
    void aFailedCountDownloadsAnywayWithTheWarning() {
        delivered(0, 1);
        when(sieg.countXmls(any(), anyString())).thenThrow(new SiegIntegrationException("error.sieg.integration.failed", "x", 429));
        when(sieg.downloadXmls(any(), anyString())).thenReturn(page(1));
        when(integration.ingestCaptured(any(), anyList(), any(), any())).thenReturn(stored(1, 1));

        PeriodDocumentsResult result = service.sync(company.getId(), PeriodDocumentType.CTE, FiscalXmlSide.RECEIVED, FROM, TODAY, null);

        assertThat(result.countFailed()).isTrue();
        assertThat(result.persistedNew()).isEqualTo(1);
        assertThat(row(FiscalDocumentType.CTE, CaptureSide.RECEIVED).getProviderTotal()).isNull();
    }

    @Test
    void aShortEndAfterTheFirstPageIsReReadFromTheFirstPage() {
        // 120 counted, 100 delivered: the third page brings 5 (short) and 105 are delivered - 15 sit before the skip
        delivered(100, 105, 112, 120);
        when(sieg.downloadXmls(any(), anyString())).thenReturn(page(5), page(50), page(50));
        when(integration.ingestCaptured(any(), anyList(), any(), any())).thenReturn(stored(5, 5), stored(50, 7), stored(50, 8));

        PeriodDocumentsResult result = service.sync(company.getId(), PeriodDocumentType.CTE, FiscalXmlSide.ISSUED, FROM, TODAY, 120);

        ArgumentCaptor<SiegDownloadXmlsRequest> requests = ArgumentCaptor.forClass(SiegDownloadXmlsRequest.class);
        verify(sieg, times(3)).downloadXmls(requests.capture(), anyString());
        assertThat(requests.getAllValues()).extracting(SiegDownloadXmlsRequest::skip).containsExactly(100, 0, 50);
        assertThat(result.persistedNew()).isEqualTo(20);
        CapturePeriodCount row = row(FiscalDocumentType.CTE, CaptureSide.ISSUED);
        assertThat(row.getImportedTotal()).isEqualTo(120);
        assertThat(row.getKnownGap()).isZero();
    }

    @Test
    void aCompletePassThatEndsShortKeepsTheDifferenceAndIsNotAskedAgain() {
        delivered(0, 3);
        when(sieg.downloadXmls(any(), anyString())).thenReturn(page(3));
        when(integration.ingestCaptured(any(), anyList(), any(), any())).thenReturn(stored(3, 3));

        service.sync(company.getId(), PeriodDocumentType.NFCE, FiscalXmlSide.ISSUED, FROM, TODAY, 4);
        assertThat(row(FiscalDocumentType.NFCE, CaptureSide.ISSUED).getKnownGap()).isEqualTo(1);

        delivered(3);
        service.sync(company.getId(), PeriodDocumentType.NFCE, FiscalXmlSide.ISSUED, FROM, TODAY, 4);
        verify(sieg, times(1)).downloadXmls(any(), anyString());
    }

    @Test
    void aClosedMonthAlreadyCheckedTodayIsNotAskedAgain() {
        LocalDate previous = FROM.minusMonths(1);
        CapturePeriodCount seeded = new CapturePeriodCount(company, ProviderKey.SIEG, FiscalDocumentType.CTE, CaptureSide.ISSUED,
                YearMonth.from(previous));
        seeded.recordImported(2, TODAY.atTime(7, 0));
        counts.rows().add(seeded);
        delivered(2);

        PeriodDocumentsResult result = service.sync(company.getId(), PeriodDocumentType.CTE, FiscalXmlSide.ISSUED, previous,
                previous.withDayOfMonth(previous.lengthOfMonth()), null);

        assertThat(result).isEqualTo(PeriodDocumentsResult.NOTHING);
        verify(sieg, never()).countXmls(any(), anyString());
        verify(sieg, never()).downloadXmls(any(), anyString());
    }

    @Test
    void theEventSweepOnlyAsksWhenTheSideHasARecentDocument() {
        when(documents.existsNfceIssuedBetween(any(), anyBoolean(), any(), any())).thenReturn(false);
        assertThat(service.refreshEvents(company.getId(), PeriodDocumentType.NFCE, FiscalXmlSide.ISSUED, TODAY.minusDays(2), TODAY))
                .isZero();
        verify(sieg, never()).downloadXmls(any(), anyString());

        when(documents.existsCteIssuedBetween(any(), anyBoolean(), any(), any())).thenReturn(true);
        when(sieg.downloadXmls(any(), anyString())).thenReturn(page(2));
        when(integration.ingestCaptured(any(), anyList(), any(), any()))
                .thenReturn(new XmlDownloadResultDTO(2, 1, 0, 1, 0, List.of(), List.of(), 1));
        assertThat(service.refreshEvents(company.getId(), PeriodDocumentType.CTE, FiscalXmlSide.ISSUED, TODAY.minusDays(2), TODAY))
                .isEqualTo(1);
        ArgumentCaptor<SiegDownloadXmlsRequest> request = ArgumentCaptor.forClass(SiegDownloadXmlsRequest.class);
        verify(sieg).downloadXmls(request.capture(), anyString());
        assertThat(request.getValue().xmlType()).isEqualTo(2);
        assertThat(request.getValue().includeEvents()).isTrue();
    }
}
