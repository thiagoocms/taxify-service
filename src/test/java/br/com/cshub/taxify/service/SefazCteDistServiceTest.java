package br.com.cshub.taxify.service;

import br.com.cshub.taxify.config.SefazCteProperties;
import br.com.cshub.taxify.domain.capture.cte.CteNsu;
import br.com.cshub.taxify.domain.capture.cte.CteRunCounters;
import br.com.cshub.taxify.domain.capture.cte.SefazCteDistControl;
import br.com.cshub.taxify.domain.certificate.CompanyCertificate;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.document.Document;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.domain.pendency.CaptureRun;
import br.com.cshub.taxify.dto.sieg.XmlDownloadResultDTO;
import br.com.cshub.taxify.enumerated.CaptureFailureCode;
import br.com.cshub.taxify.enumerated.CaptureStage;
import br.com.cshub.taxify.enumerated.DocumentTypeEnum;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.integration.sefaz.A1Certificate;
import br.com.cshub.taxify.integration.sefaz.SefazCteDistClient;
import br.com.cshub.taxify.integration.sefaz.SefazCteDistResponse;
import br.com.cshub.taxify.integration.sefaz.SefazProperties;
import br.com.cshub.taxify.repository.CaptureRunRepository;
import br.com.cshub.taxify.repository.SefazCteDistControlRepository;
import br.com.cshub.taxify.service.capture.CaptureStageRecorder;
import br.com.cshub.taxify.support.CteXmls;
import br.com.cshub.taxify.support.NsuXmls;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * B-CTD-03 with a fake SEFAZ and an in-memory control row: the batches, 137/138/656, the failures, the lease and the
 * counters (CT-01 to 07, CT-14; CA-CTD-03, 06, 07). Fictitious CNPJ and documents.
 */
class SefazCteDistServiceTest {

    private static final String CNPJ = NsuXmls.E1;
    private static final Instant NOW = Instant.parse("2026-11-29T13:45:00Z"); // 10:45 Recife
    private static final String DH = "2026-11-20T10:00:00-03:00";

    private SefazCteDistControlRepository repository;
    private CompanyCertificateService certificateService;
    private SefazCteDistClient client;
    private FiscalXmlIntegrationService ingestion;
    private CaptureRunRepository runs;
    private CaptureStageRecorder stages;
    private SefazCteProperties properties;
    private SefazCteDistService service;
    private Company company;
    private A1Certificate certificate;
    private CompanyCertificate stored;
    private final AtomicReference<CteNsu> nsu = new AtomicReference<>(CteNsu.ZERO);
    private final AtomicReference<String> owner = new AtomicReference<>();
    private final List<List<byte[]>> ingested = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        repository = mock(SefazCteDistControlRepository.class);
        certificateService = mock(CompanyCertificateService.class);
        client = mock(SefazCteDistClient.class);
        ingestion = mock(FiscalXmlIntegrationService.class);
        runs = mock(CaptureRunRepository.class);
        stages = mock(CaptureStageRecorder.class);
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        properties = new SefazCteProperties();
        properties.setPauseMillis(0);
        service = new SefazCteDistService(repository, certificateService, client, properties, new SefazProperties(), ingestion, runs,
                transactions, Clock.fixed(NOW, ZoneId.of("America/Recife")));
        service.setStageRecorder(stages);

        company = new Company(UUID.randomUUID());
        company.setDocument(new Document(CNPJ, DocumentTypeEnum.CNPJ));
        company.setUf("PE");
        stored = new CompanyCertificate();
        stored.setValidUntil(LocalDateTime.ofInstant(NOW, ZoneId.systemDefault()).plusYears(1));
        certificate = mock(A1Certificate.class);
        when(certificateService.resolve(company)).thenReturn(Optional.of(stored));
        when(certificateService.open(stored)).thenReturn(certificate);

        when(repository.reserve(eq(company.getId()), anyString(), any(), any())).thenAnswer(invocation -> {
            owner.set(invocation.getArgument(1));
            return 1;
        });
        when(repository.find(company.getId())).thenAnswer(invocation -> Optional.of(control()));
        when(repository.advance(eq(company.getId()), anyString(), any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            if (!invocation.getArgument(1).equals(owner.get()) || !invocation.getArgument(2).equals(nsu.get())) {
                return 0;
            }
            nsu.set(invocation.getArgument(3));
            return 1;
        });
        when(repository.finish(eq(company.getId()), anyString(), any(), any(), any(), any())).thenReturn(1);
        when(ingestion.ingestCaptured(eq(company), any(), eq(DocumentSourceKey.SEFAZ_DFE), eq(RetrievalMode.CURSOR)))
                .thenAnswer(invocation -> {
                    List<byte[]> xmls = invocation.getArgument(1);
                    ingested.add(xmls);
                    long events = xmls.stream().filter(x -> new String(x, StandardCharsets.UTF_8).contains("procEventoCTe")).count();
                    int docs = (int) (xmls.size() - events);
                    return new XmlDownloadResultDTO(xmls.size(), docs, docs, 0, 0, List.of(), List.of(), (int) events);
                });
    }

    private SefazCteDistControl control() {
        return new SefazCteDistControl("id", company.getId(), nsu.get(), null, null, owner.get(), null, null, null, null, null,
                null, null, null, null, false);
    }

    private static SefazCteDistResponse response(String cStat, long ult, long max, List<byte[]> xmls) {
        List<SefazCteDistResponse.Document> documents = new ArrayList<>();
        for (int i = 0; i < xmls.size(); i++) {
            documents.add(new SefazCteDistResponse.Document(String.valueOf(i + 1), "procCTe_v4.00.xsd", xmls.get(i)));
        }
        return new SefazCteDistResponse(cStat, new CteNsu(ult), new CteNsu(max), documents);
    }

    private static List<byte[]> ctes(int count, int from) {
        List<byte[]> xmls = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            xmls.add(NsuXmls.cte("57", NsuXmls.OUTSIDER, NsuXmls.OTHER, NsuXmls.OTHER, null, CNPJ, DH, from + i, List.of()));
        }
        return xmls;
    }

    private SefazCteDistControl.Status finishedStatus(ArgumentCaptor<CteRunCounters> counters, ArgumentCaptor<Instant> next) {
        ArgumentCaptor<SefazCteDistControl.Status> status = ArgumentCaptor.captor();
        verify(repository).finish(eq(company.getId()), eq(owner.get()), status.capture(), counters.capture(), next.capture(), any());
        return status.getValue();
    }

    @Test
    void readsBatchesUntilCaughtUpAndWaits65Minutes() throws Exception {
        // CT-01: 0 -> 50 (max 120) -> 100 -> 120 = max
        when(client.fetch(certificate, "PE", CNPJ, CteNsu.ZERO)).thenReturn(response("138", 50, 120, ctes(50, 1)));
        when(client.fetch(certificate, "PE", CNPJ, new CteNsu(50))).thenReturn(response("138", 100, 120, ctes(50, 51)));
        when(client.fetch(certificate, "PE", CNPJ, new CteNsu(100))).thenReturn(response("138", 120, 120, ctes(20, 101)));

        SefazCteDistService.Outcome outcome = service.capture(company, properties.getMaxBatches());

        assertThat(outcome.result()).isEqualTo(SefazCteDistService.Result.RAN);
        assertThat(nsu.get()).isEqualTo(new CteNsu(120));
        assertThat(ingested).hasSize(3);
        ArgumentCaptor<CteRunCounters> counters = ArgumentCaptor.captor();
        ArgumentCaptor<Instant> next = ArgumentCaptor.captor();
        assertThat(finishedStatus(counters, next)).isEqualTo(SefazCteDistControl.Status.OK);
        assertThat(counters.getValue().newDocuments()).isEqualTo(120);
        assertThat(next.getValue()).isEqualTo(NOW.plus(Duration.ofMinutes(65)));
        verify(stages).success(company.getId(), CaptureStage.SEFAZ_CTE_DIST, null, null);
        ArgumentCaptor<CaptureRun> run = ArgumentCaptor.captor();
        verify(runs).save(run.capture());
        assertThat(run.getValue().getService()).isEqualTo("SEFAZ_CTE_DIST");
        assertThat(run.getValue().getStatus()).isEqualTo("OK");
        assertThat(run.getValue().getNewDocuments()).isEqualTo(120);
        assertThat(run.getValue().getDetail()).isNull();
    }

    @Test
    void stopsAtTheBatchLimitWithoutWaiting() throws Exception {
        // CT-02: max 20 batches of 50 with maxNSU 1500 - stops at 1000, no wait
        properties.setMaxBatches(20);
        when(client.fetch(eq(certificate), eq("PE"), eq(CNPJ), any())).thenAnswer(invocation -> {
            long from = ((CteNsu) invocation.getArgument(3)).value();
            return response("138", from + 50, 1500, ctes(1, (int) from + 1));
        });

        service.capture(company, properties.getMaxBatches());

        assertThat(nsu.get()).isEqualTo(new CteNsu(1000));
        ArgumentCaptor<CteRunCounters> counters = ArgumentCaptor.captor();
        ArgumentCaptor<Instant> next = ArgumentCaptor.captor();
        finishedStatus(counters, next);
        // not up to date: due again at once, behind the companies not served yet (CTD-RN-16)
        assertThat(next.getValue()).isEqualTo(NOW);
        verify(client, times(20)).fetch(any(), any(), any(), any());
    }

    @Test
    void nothingFoundIsNoMovementAndWaits() throws Exception {
        when(client.fetch(certificate, "PE", CNPJ, CteNsu.ZERO)).thenReturn(response("137", 0, 0, List.of()));

        service.capture(company, 20);

        ArgumentCaptor<CteRunCounters> counters = ArgumentCaptor.captor();
        ArgumentCaptor<Instant> next = ArgumentCaptor.captor();
        assertThat(finishedStatus(counters, next)).isEqualTo(SefazCteDistControl.Status.SEM_MOVIMENTO);
        assertThat(next.getValue()).isEqualTo(NOW.plus(Duration.ofMinutes(65)));
        verify(ingestion, never()).ingestCaptured(any(), any(), any(), any());
    }

    @Test
    void consumoIndevidoMovesTheNsuForwardOnlyAndWaitsWithAWarning() throws Exception {
        // CT-04: 656 with ultNSU 300 over 100
        nsu.set(new CteNsu(100));
        when(client.fetch(certificate, "PE", CNPJ, new CteNsu(100))).thenReturn(response("656", 300, 300, List.of()));

        service.capture(company, 20);

        assertThat(nsu.get()).isEqualTo(new CteNsu(300));
        ArgumentCaptor<CteRunCounters> counters = ArgumentCaptor.captor();
        ArgumentCaptor<Instant> next = ArgumentCaptor.captor();
        assertThat(finishedStatus(counters, next)).isEqualTo(SefazCteDistControl.Status.SEM_MOVIMENTO);
        assertThat(counters.getValue().nsuJumped()).isTrue();
        assertThat(next.getValue()).isEqualTo(NOW.plus(Duration.ofMinutes(65)));
        verify(stages).success(company.getId(), CaptureStage.SEFAZ_CTE_DIST, CaptureFailureCode.SEFAZ_CONSUMO_INDEVIDO, null);
        verify(client, times(1)).fetch(any(), any(), any(), any());
    }

    @Test
    void consumoIndevidoNeverMovesTheNsuBack() throws Exception {
        // CT-05: 656 with ultNSU 50, stored 100
        nsu.set(new CteNsu(100));
        when(client.fetch(certificate, "PE", CNPJ, new CteNsu(100))).thenReturn(response("656", 50, 50, List.of()));

        service.capture(company, 20);

        assertThat(nsu.get()).isEqualTo(new CteNsu(100));
        ArgumentCaptor<CteRunCounters> counters = ArgumentCaptor.captor();
        ArgumentCaptor<Instant> next = ArgumentCaptor.captor();
        finishedStatus(counters, next);
        assertThat(counters.getValue().nsuJumped()).isFalse();
        assertThat(next.getValue()).isEqualTo(NOW.plus(Duration.ofMinutes(65)));
    }

    @Test
    void anotherStatusIsARejectionWithTheCodeOnlyAndNoWait() throws Exception {
        // CT-06: cStat 215
        when(client.fetch(certificate, "PE", CNPJ, CteNsu.ZERO)).thenReturn(response("215", 0, 0, List.of()));

        SefazCteDistService.Outcome outcome = service.capture(company, 20);

        assertThat(outcome.failure()).isEqualTo(CaptureFailureCode.SEFAZ_REJECTED);
        assertThat(nsu.get()).isEqualTo(CteNsu.ZERO);
        ArgumentCaptor<CteRunCounters> counters = ArgumentCaptor.captor();
        ArgumentCaptor<Instant> next = ArgumentCaptor.captor();
        assertThat(finishedStatus(counters, next)).isEqualTo(SefazCteDistControl.Status.ERRO);
        assertThat(next.getValue()).isEqualTo(NOW);
        verify(stages).failure(company.getId(), CaptureStage.SEFAZ_CTE_DIST, CaptureFailureCode.SEFAZ_REJECTED, "215");
    }

    @Test
    void anExpiredCertificateNeverCallsSefaz() throws Exception {
        // CT-07
        stored.setValidUntil(LocalDateTime.ofInstant(NOW, ZoneId.systemDefault()).minusDays(1));

        SefazCteDistService.Outcome outcome = service.capture(company, 20);

        assertThat(outcome.failure()).isEqualTo(CaptureFailureCode.CERT_EXPIRED);
        verify(client, never()).fetch(any(), any(), any(), any());
        verify(stages).failure(company.getId(), CaptureStage.SEFAZ_CTE_DIST, CaptureFailureCode.CERT_EXPIRED, null);
    }

    @Test
    void preconditionsUseTheNfeCodes() throws Exception {
        when(certificateService.resolve(company)).thenReturn(Optional.empty());
        assertThat(service.capture(company, 20).failure()).isEqualTo(CaptureFailureCode.CERT_MISSING);
        company.setUf(null);
        assertThat(service.capture(company, 20).failure()).isEqualTo(CaptureFailureCode.COMPANY_WITHOUT_UF);
        company.setDocument(null);
        assertThat(service.capture(company, 20).failure()).isEqualTo(CaptureFailureCode.COMPANY_WITHOUT_CNPJ);
        verify(client, never()).fetch(any(), any(), any(), any());
    }

    @Test
    void networkAndCertificateFailuresKeepTheNsu() throws Exception {
        doThrow(new HttpTimeoutException("timeout")).when(client).fetch(certificate, "PE", CNPJ, CteNsu.ZERO);
        assertThat(service.capture(company, 20).failure()).isEqualTo(CaptureFailureCode.SEFAZ_TIMEOUT);

        doThrow(new IOException("reset")).when(client).fetch(certificate, "PE", CNPJ, CteNsu.ZERO);
        assertThat(service.capture(company, 20).failure()).isEqualTo(CaptureFailureCode.SEFAZ_CONNECTION);

        doThrow(new GeneralSecurityException("tls")).when(client).fetch(certificate, "PE", CNPJ, CteNsu.ZERO);
        assertThat(service.capture(company, 20).failure()).isEqualTo(CaptureFailureCode.CERT_INVALID);
        assertThat(nsu.get()).isEqualTo(CteNsu.ZERO);
    }

    @Test
    void disabledOrNotReservedAsksNothing() throws Exception {
        // CA-CTD-03
        properties.setEnabled(false);
        assertThat(service.capture(company, 20).result()).isEqualTo(SefazCteDistService.Result.DISABLED);
        properties.setEnabled(true);
        when(repository.reserve(eq(company.getId()), anyString(), any(), any())).thenReturn(0);
        assertThat(service.capture(company, 20).result()).isEqualTo(SefazCteDistService.Result.NOT_RESERVED);

        verify(client, never()).fetch(any(), any(), any(), any());
        verify(runs, never()).save(any());
        verify(repository, never()).finish(any(), any(), any(), any(), any(), any());
    }

    @Test
    void aLostLeaseRollsTheBatchBackWithoutAnError() throws Exception {
        // CT-14: another instance took the company while SEFAZ answered
        when(client.fetch(certificate, "PE", CNPJ, CteNsu.ZERO)).thenAnswer(invocation -> {
            owner.set("instance-b");
            return response("138", 50, 120, ctes(2, 1));
        });

        SefazCteDistService.Outcome outcome = service.capture(company, 20);

        assertThat(outcome.failure()).isNull();
        assertThat(outcome.counters().lostLease()).isEqualTo(1);
        assertThat(outcome.counters().newDocuments()).isZero();
        assertThat(nsu.get()).isEqualTo(CteNsu.ZERO);
        verify(client, times(1)).fetch(any(), any(), any(), any());
    }

    @Test
    void aUniqueConflictRollsTheBatchBackWithoutAnError() throws Exception {
        // CT-15: SIEG stored the same key meanwhile
        when(client.fetch(certificate, "PE", CNPJ, CteNsu.ZERO)).thenReturn(response("138", 50, 120, ctes(1, 1)));
        when(ingestion.ingestCaptured(eq(company), any(), any(), any())).thenThrow(new DataIntegrityViolationException("dup"));

        SefazCteDistService.Outcome outcome = service.capture(company, 20);

        assertThat(outcome.failure()).isNull();
        assertThat(outcome.counters().lostLease()).isZero();
        assertThat(nsu.get()).isEqualTo(CteNsu.ZERO);
    }

    @Test
    void aUniqueKeyStraightFromTheFlushIsAlreadyKnown() throws Exception {
        when(client.fetch(certificate, "PE", CNPJ, CteNsu.ZERO)).thenReturn(response("138", 50, 120, ctes(1, 1)));
        when(ingestion.ingestCaptured(eq(company), any(), any(), any())).thenThrow(new jakarta.persistence.PersistenceException(
                new ConstraintViolationException("dup", null, "uk_fiscal_documents_company_key")));

        SefazCteDistService.Outcome outcome = service.capture(company, 20);

        assertThat(outcome.failure()).isNull();
        assertThat(nsu.get()).isEqualTo(CteNsu.ZERO);
        verify(client, times(1)).fetch(any(), any(), any(), any());
    }

    @Test
    void aFoundAnswerWithoutALaterNsuEndsTheRunAndWaits() throws Exception {
        // never the same query twice in the loop (656 risk): 138 with ultNSU equal to the stored one, or missing
        nsu.set(new CteNsu(100));
        when(client.fetch(certificate, "PE", CNPJ, new CteNsu(100))).thenReturn(response("138", 100, 500, ctes(1, 1)));

        service.capture(company, 20);

        verify(client, times(1)).fetch(any(), any(), any(), any());
        ArgumentCaptor<CteRunCounters> counters = ArgumentCaptor.captor();
        ArgumentCaptor<Instant> next = ArgumentCaptor.captor();
        finishedStatus(counters, next);
        assertThat(next.getValue()).isEqualTo(NOW.plus(Duration.ofMinutes(65)));

        org.mockito.Mockito.clearInvocations(client, repository);
        nsu.set(new CteNsu(100));
        when(client.fetch(certificate, "PE", CNPJ, new CteNsu(100))).thenReturn(new SefazCteDistResponse("138", null, null, List.of()));
        service.capture(company, 20);
        verify(client, times(1)).fetch(any(), any(), any(), any());
    }

    @Test
    void aDatabaseFailureBeforeTheRunIsAnInternalErrorOfTheStage() throws Exception {
        // the button's NF-e is already stored: never a 500 because of the CT-e
        doThrow(new org.springframework.dao.QueryTimeoutException("timeout")).when(repository).reserve(any(), any(), any(), any());
        SefazCteDistService.Outcome outcome = service.captureNow(company);
        assertThat(outcome.result()).isEqualTo(SefazCteDistService.Result.FAILED);
        assertThat(outcome.failure()).isEqualTo(CaptureFailureCode.INTERNAL_ERROR);

        when(certificateService.resolve(company)).thenThrow(new org.springframework.dao.QueryTimeoutException("timeout"));
        assertThat(service.captureNow(company).failure()).isEqualTo(CaptureFailureCode.INTERNAL_ERROR);

        verify(stages, times(2)).failure(company.getId(), CaptureStage.SEFAZ_CTE_DIST, CaptureFailureCode.INTERNAL_ERROR, null);
        verify(client, never()).fetch(any(), any(), any(), any());
    }

    @Test
    void discardsAreCountedAndNeverStored() throws Exception {
        // CA-CTD-08: a CT-e OS, an event of a model 67 key and a CT-e with E1 only in autXML; the NSU still moves
        byte[] cteOs = NsuXmls.cte("67", NsuXmls.OUTSIDER, CNPJ, NsuXmls.OTHER, "0", null, DH, 9, List.of());
        byte[] event67 = CteXmls.cancellation(NsuXmls.key(NsuXmls.OUTSIDER, "2611", "67", 9), NsuXmls.OUTSIDER, DH);
        byte[] autXml = CteXmls.withAutXml(NsuXmls.cte("57", NsuXmls.OUTSIDER, NsuXmls.OTHER, NsuXmls.OTHER, "0", null, DH, 10,
                List.of()), CNPJ);
        List<SefazCteDistResponse.Document> documents = new ArrayList<>();
        for (byte[] xml : List.of(cteOs, event67, autXml)) {
            documents.add(new SefazCteDistResponse.Document("1", "procCTe_v4.00.xsd", xml));
        }
        documents.add(new SefazCteDistResponse.Document("4", "procCTe_v4.00.xsd", null));
        when(client.fetch(certificate, "PE", CNPJ, CteNsu.ZERO)).thenReturn(new SefazCteDistResponse("138", new CteNsu(4),
                new CteNsu(4), documents));

        SefazCteDistService.Outcome outcome = service.capture(company, 20);

        assertThat(outcome.counters().unsupported()).isEqualTo(2);
        assertThat(outcome.counters().notParticipant()).isEqualTo(1);
        assertThat(outcome.counters().parseErrors()).isEqualTo(1);
        assertThat(outcome.status()).isEqualTo(SefazCteDistControl.Status.SEM_MOVIMENTO);
        assertThat(nsu.get()).isEqualTo(new CteNsu(4));
        verify(ingestion, never()).ingestCaptured(any(), any(), any(), any());
    }

    @Test
    void theButtonSkipsACompanyOutsideTheRule() throws Exception {
        // CTD-RN-18: no certificate of the root, or the channel off - skipped, no error, nothing asked
        when(certificateService.resolve(company)).thenReturn(Optional.empty());
        assertThat(service.captureNow(company).result()).isEqualTo(SefazCteDistService.Result.NOT_ELIGIBLE);
        properties.setEnabled(false);
        assertThat(service.captureNow(company).result()).isEqualTo(SefazCteDistService.Result.DISABLED);
        verify(client, never()).fetch(any(), any(), any(), any());
        verify(repository, never()).reserve(any(), any(), any(), any());
    }

    @Test
    void theManualLimitIsHonoured() throws Exception {
        when(client.fetch(eq(certificate), eq("PE"), eq(CNPJ), any())).thenAnswer(invocation -> {
            long from = ((CteNsu) invocation.getArgument(3)).value();
            return response("138", from + 50, 9000, ctes(1, (int) from + 1));
        });

        service.captureNow(company);

        verify(client, times(5)).fetch(any(), any(), any(), any());
        verify(repository, times(1)).finish(eq(company.getId()), anyString(), any(), any(), eq(NOW), any());
    }
}
