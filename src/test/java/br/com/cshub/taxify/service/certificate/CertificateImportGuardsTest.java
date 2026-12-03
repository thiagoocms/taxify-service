package br.com.cshub.taxify.service.certificate;

import br.com.cshub.taxify.common.CurrentFirmService;
import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.SecretCipher;
import br.com.cshub.taxify.config.CertificateImportProperties;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.ItemRequest;
import br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.Request;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.exception.TooManyRequestsException;
import br.com.cshub.taxify.repository.CertificateImportBatchCounters;
import br.com.cshub.taxify.repository.CertificateImportBatchRepository;
import br.com.cshub.taxify.repository.CompanyCertificateRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** CI-RN-01, CI-RN-03, CI-RN-06, CI-RN-14 and the base64 rules (CT-08 to CT-10, CT-22, CT-31, CT-32, CT-36), no database. */
class CertificateImportGuardsTest {

    private final MessageService messages = mock(MessageService.class);
    private CertificateImportProperties properties;

    @BeforeEach
    void setUp() {
        when(messages.getMessage(anyString())).thenAnswer(call -> call.getArgument(0));
        when(messages.getMessage(anyString(), any(String[].class))).thenAnswer(call -> call.getArgument(0));
        properties = new CertificateImportProperties();
        properties.setEnabled(true);
    }

    private CertificateImportService service(SecretCipher cipher) {
        return new CertificateImportService(properties, cipher, mock(CurrentFirmService.class), mock(CurrentUserService.class),
                mock(CompanyRepository.class), mock(CompanyCertificateRepository.class), mock(CertificateImportBatchRepository.class),
                mock(CertificateImportBatchCounters.class), mock(CertificateImportItemWriter.class),
                new CertificateImportGate(messages), messages, Clock.fixed(Instant.parse("2026-12-02T13:00:00Z"), ZoneOffset.UTC));
    }

    private static Request oneItem() {
        return new Request(List.of(new ItemRequest(1, "AAAA", "x", null)));
    }

    @Test
    void ct36_withTheFeatureOffEveryRouteButSettingsIsNotFound() {
        properties.setEnabled(false);
        CertificateImportService service = service(new SecretCipher(Base64.getEncoder().encodeToString(new byte[32])));

        assertThat(service.settings().enabled()).isFalse();
        assertThat(service.settings().maxFileSizeBytes()).isEqualTo(51200);
        assertThatThrownBy(() -> service.preview(oneItem())).isInstanceOf(ResourceNotFoundException.class)
                .extracting(e -> ((ResourceNotFoundException) e).getCode()).isEqualTo("error.generic.not.found");
        assertThatThrownBy(() -> service.history(0, 20)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.start(null)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void ct31_withoutTheEncryptionKeyCheckAndImportAreRefused() {
        CertificateImportService service = service(new SecretCipher(""));

        assertThat(service.settings().encryptionConfigured()).isFalse();
        assertThatThrownBy(() -> service.preview(oneItem())).isInstanceOf(ConflictException.class)
                .extracting(e -> ((ConflictException) e).getCode()).isEqualTo("error.certificate.import.encryption.key.missing");
        assertThatThrownBy(() -> service.importItems(java.util.UUID.randomUUID(), oneItem())).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> service.start(new br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.StartRequest(3)))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void withTheFlagOnAndNoKeyTheGuardLetsTheRequestThrough() {
        properties.setAllowWithoutEncryptionKey(true);
        CertificateImportService service = service(new SecretCipher(""));

        assertThat(service.settings().encryptionConfigured()).isFalse();
        assertThat(service.settings().allowWithoutEncryptionKey()).isTrue();
        assertThatThrownBy(() -> service.preview(new Request(List.of()))).isNotInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> service.start(new br.com.cshub.taxify.dto.certificate.CertificateImportDTOs.StartRequest(0)))
                .isNotInstanceOf(ConflictException.class);
    }

    @Test
    void ct22_theThirdSimultaneousRequestOnTheInstanceIsBusy() throws Exception {
        CertificateImportGate gate = new CertificateImportGate(messages);
        CountDownLatch inside = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        for (int i = 0; i < 2; i++) {
            pool.submit(() -> gate.run(() -> {
                inside.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }));
        }
        assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();

        assertThatThrownBy(() -> gate.run(() -> "third")).isInstanceOf(TooManyRequestsException.class)
                .satisfies(e -> {
                    TooManyRequestsException busy = (TooManyRequestsException) e;
                    assertThat(busy.getCode()).isEqualTo("error.certificate.import.busy");
                    assertThat(busy.getExtras()).containsEntry("retryAfterSeconds", 5);
                });

        release.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        assertThat(gate.run(() -> "again")).isEqualTo("again");
    }

    @Test
    void base64RulesOfTheFile() {
        byte[] bytes = new byte[2048];
        Arrays.fill(bytes, (byte) 7);
        String lineBroken = Base64.getMimeEncoder().encodeToString(bytes);

        assertThat(CertificateImportService.decode(lineBroken)).hasSize(2048);
        assertThat(CertificateImportService.decode("%%%")).as("CT-10").isNull();
        assertThat(CertificateImportService.decode("")).isNull();
        assertThat(CertificateImportService.decode(null)).isNull();
        assertThat(CertificateImportService.decode(Base64.getEncoder().encodeToString(new byte[60 * 1024]))).as("CT-09").isNull();
        assertThat(CertificateImportService.decode(Base64.getEncoder().encodeToString(new byte[50 * 1024]))).hasSize(50 * 1024);
    }

    @Test
    void theRequestAndItsItemsNeverPrintThePassword() {
        ItemRequest item = new ItemRequest(4, "AAAA", "senha-secreta", null);

        assertThat(item.toString()).doesNotContain("senha-secreta").doesNotContain("AAAA");
        assertThat(new Request(List.of(item)).toString()).doesNotContain("senha-secreta");
    }
}
