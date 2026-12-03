package br.com.cshub.taxify.service;

import br.com.cshub.taxify.domain.certificate.CompanyCertificate;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.document.Document;
import br.com.cshub.taxify.domain.xml.NfseAdnControl;
import br.com.cshub.taxify.domain.xml.SefazDistControl;
import br.com.cshub.taxify.dto.sieg.XmlDownloadResultDTO;
import br.com.cshub.taxify.enumerated.DocumentTypeEnum;
import br.com.cshub.taxify.integration.nfse.AdnClient;
import br.com.cshub.taxify.integration.nfse.AdnProperties;
import br.com.cshub.taxify.integration.nfse.AdnResponse;
import br.com.cshub.taxify.integration.sefaz.A1Certificate;
import br.com.cshub.taxify.integration.sefaz.SefazDistClient;
import br.com.cshub.taxify.integration.sefaz.SefazDistResponse;
import br.com.cshub.taxify.integration.sefaz.SefazProperties;
import br.com.cshub.taxify.repository.CaptureLeaseRepository;
import br.com.cshub.taxify.repository.CaptureRunRepository;
import br.com.cshub.taxify.repository.NfseAdnControlRepository;
import br.com.cshub.taxify.repository.SefazDistControlRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * SNA-RN-04, 06: the reservation of the SEFAZ NF-e and the ADN per company - the scheduler and "Capturar agora" reserve
 * before asking anything, a company held elsewhere is skipped, the lease is renewed per batch, a lost lease stops the run
 * after the batch saved and the reservation is always given back. Fictitious CNPJ only.
 */
class CaptureLeaseServicesTest {

    private static final String CNPJ = "11222333000181";
    private static final Instant NOW = Instant.parse("2026-12-03T13:20:00Z");

    private final CaptureLeaseRepository leases = mock(CaptureLeaseRepository.class);
    private final CompanyCertificateService certificates = mock(CompanyCertificateService.class);
    private final A1Certificate certificate = mock(A1Certificate.class);
    private Company company;

    @BeforeEach
    void setUp() throws Exception {
        company = new Company(UUID.randomUUID());
        company.setDocument(new Document(CNPJ, DocumentTypeEnum.CNPJ));
        company.setUf("PE");
        CompanyCertificate stored = new CompanyCertificate();
        stored.setValidUntil(LocalDateTime.now().plusYears(1));
        when(certificates.resolve(company)).thenReturn(Optional.of(stored));
        when(certificates.open(stored)).thenReturn(certificate);
    }

    // ------------------------------------------------------------------ SEFAZ NF-e

    private final SefazDistControlRepository sefazControls = mock(SefazDistControlRepository.class);
    private final SefazDistClient sefazClient = mock(SefazDistClient.class);
    private final SefazManifestService manifest = mock(SefazManifestService.class);
    private final FiscalXmlIntegrationService ingestion = mock(FiscalXmlIntegrationService.class);

    private SefazDistService sefaz() {
        SefazProperties properties = new SefazProperties();
        properties.setPauseBetweenBatchesMillis(0);
        properties.setMaxBatchesPerCompany(5);
        when(sefazControls.findByCompany_Id(company.getId())).thenReturn(Optional.empty());
        when(sefazControls.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(manifest.manifestAndFetch(any(), any(), anyString(), anyBoolean())).thenReturn(SefazManifestService.Outcome.NONE);
        when(ingestion.importFromSefaz(any(), any())).thenReturn(new XmlDownloadResultDTO(1, 1, 1, 0, 0, List.of(), List.of(), 0));
        SefazDistService service = new SefazDistService(sefazControls, certificates, ingestion, sefazClient, properties, manifest,
                mock(CaptureRunRepository.class));
        service.setLeaseRepository(leases);
        service.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
        return service;
    }

    @Test
    void theNfeReservesBeforeAskingAndGivesTheReservationBack() throws Exception {
        SefazDistService service = sefaz();
        when(leases.reserve(eq(CaptureLeaseRepository.Table.SEFAZ_NFE), eq(company.getId()), anyString(), eq(NOW),
                eq(NOW.plusSeconds(15 * 60)))).thenReturn(true);
        when(sefazClient.fetch(certificate, "PE", CNPJ, "000000000000000"))
                .thenReturn(new SefazDistResponse("137", "nada", "000000000000000", "000000000000000", List.of()));

        SefazDistService.Attempt attempt = service.attempt(company);

        assertThat(attempt.result()).isEqualTo(SefazDistService.Result.RAN);
        verify(leases).ensure(CaptureLeaseRepository.Table.SEFAZ_NFE, company.getId(), NOW);
        verify(leases).release(eq(CaptureLeaseRepository.Table.SEFAZ_NFE), eq(company.getId()), anyString());
    }

    @Test
    void aCompanyHeldElsewhereIsNotAskedAgain() {
        // CA-SNA-03 / CT-SNA-13: the button (or the other instance) holds the company
        SefazDistService service = sefaz();
        when(leases.reserve(any(), any(), anyString(), any(), any())).thenReturn(false);

        SefazDistService.Attempt attempt = service.attempt(company);

        assertThat(attempt.result()).isEqualTo(SefazDistService.Result.NOT_RESERVED);
        verifyNoInteractions(sefazClient);
        verify(sefazControls, never()).save(any());
        verify(leases, never()).release(any(), any(), anyString());
    }

    @Test
    void sefazWaitingHourIsCheckedBeforeReserving() {
        SefazDistService service = sefaz();
        SefazDistControl control = new SefazDistControl();
        control.setNextQueryAt(LocalDateTime.now().plusMinutes(30));
        when(sefazControls.findByCompany_Id(company.getId())).thenReturn(Optional.of(control));

        SefazDistService.Attempt attempt = service.attempt(company);

        assertThat(attempt.result()).isEqualTo(SefazDistService.Result.WAITING);
        verifyNoInteractions(leases, sefazClient);
    }

    @Test
    void aLostLeaseStopsTheNfeAfterTheBatchSaved() throws Exception {
        SefazDistService service = sefaz();
        when(leases.renew(any(), any(), anyString(), any())).thenReturn(false);
        when(sefazClient.fetch(certificate, "PE", CNPJ, "000000000000000")).thenReturn(new SefazDistResponse("138", "ok",
                "000000000000003", "000000000000009", List.of(new SefazDistResponse.Document("1", "procNFe_v4.00.xsd",
                        "<x/>".getBytes(StandardCharsets.UTF_8)))));

        SefazDistControl control = service.capture(company, "nfe-owner");

        // the batch's NSU is saved; no second batch, no ciência step, the run's status left to the run holding it now
        verify(sefazClient).fetch(certificate, "PE", CNPJ, "000000000000000");
        verify(sefazClient, never()).fetch(certificate, "PE", CNPJ, "000000000000003");
        verify(manifest, never()).manifestAndFetch(any(), any(), anyString(), anyBoolean());
        assertThat(control.getUltNsu()).isEqualTo("000000000000003");
        assertThat(control.getLastStatus()).isNull();
        verify(leases).release(CaptureLeaseRepository.Table.SEFAZ_NFE, company.getId(), "nfe-owner");
    }

    @Test
    void theNfeReservationIsGivenBackEvenWhenTheRunBlowsUp() {
        SefazDistService service = sefaz();
        when(sefazControls.save(any())).thenThrow(new IllegalStateException("db down"));
        when(certificates.resolve(company)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.capture(company, "nfe-owner")).isInstanceOf(IllegalStateException.class);

        verify(leases).release(CaptureLeaseRepository.Table.SEFAZ_NFE, company.getId(), "nfe-owner");
    }

    // ------------------------------------------------------------------ ADN

    private final NfseAdnControlRepository adnControls = mock(NfseAdnControlRepository.class);
    private final AdnClient adnClient = mock(AdnClient.class);
    private final ServiceInvoiceService invoices = mock(ServiceInvoiceService.class);

    private NfseAdnService adn() {
        AdnProperties properties = new AdnProperties();
        properties.setPauseBetweenBatchesMillis(0);
        when(adnControls.findByCompany_Id(company.getId())).thenReturn(Optional.empty());
        when(adnControls.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(invoices.store(any(), any(), anyString())).thenReturn(ServiceInvoiceService.Stored.NEW);
        NfseAdnService service = new NfseAdnService(adnControls, certificates, invoices, adnClient, properties,
                mock(CaptureRunRepository.class));
        service.setLeaseRepository(leases);
        service.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
        return service;
    }

    @Test
    void theAdnHeldElsewhereIsSkipped() {
        NfseAdnService service = adn();
        when(leases.reserve(any(), any(), anyString(), any(), any())).thenReturn(false);

        NfseAdnService.Attempt attempt = service.attempt(company);

        assertThat(attempt.result()).isEqualTo(NfseAdnService.Result.NOT_RESERVED);
        verify(leases).ensure(CaptureLeaseRepository.Table.ADN, company.getId(), NOW);
        verifyNoInteractions(adnClient);
    }

    @Test
    void theAdnRenewsPerBatchAndStopsWhenTheLeaseIsLost() throws Exception {
        NfseAdnService service = adn();
        List<AdnResponse.Document> full = new ArrayList<>();
        for (long nsu = 1; nsu <= 50; nsu++) {
            full.add(new AdnResponse.Document(nsu, null, "NFSE", null, "<NFSe/>".getBytes(StandardCharsets.UTF_8)));
        }
        when(adnClient.fetch(certificate, CNPJ, 0L)).thenReturn(new AdnResponse(200, AdnResponse.FOUND, full, List.of()));
        when(leases.renew(eq(CaptureLeaseRepository.Table.ADN), eq(company.getId()), eq("adn-owner"),
                eq(NOW.plusSeconds(15 * 60)))).thenReturn(false);

        NfseAdnControl control = service.capture(company, "adn-owner");

        verify(adnClient).fetch(certificate, CNPJ, 0L);
        verify(adnClient, never()).fetch(certificate, CNPJ, 50L);
        assertThat(control.getUltNsu()).isEqualTo(50L);
        verify(leases).release(CaptureLeaseRepository.Table.ADN, company.getId(), "adn-owner");
    }

    @Test
    void withoutTheLeaseRepositoryEveryRunGoesThroughAsBefore() throws Exception {
        NfseAdnService service = adn();
        service.setLeaseRepository(null);
        when(adnClient.fetch(any(), anyString(), anyLong())).thenReturn(new AdnResponse(200, AdnResponse.NONE, List.of(), List.of()));

        assertThat(service.attempt(company).result()).isEqualTo(NfseAdnService.Result.RAN);
        verifyNoInteractions(leases);
    }
}
