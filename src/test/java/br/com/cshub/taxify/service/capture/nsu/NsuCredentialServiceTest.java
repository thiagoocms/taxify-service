package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.SecretCipher;
import br.com.cshub.taxify.config.IntegrationKeyProperties;
import br.com.cshub.taxify.domain.billing.FirmIntegration;
import br.com.cshub.taxify.enumerated.ApiKeyValidation;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.service.FirmIntegrationService;
import br.com.cshub.taxify.service.capture.CaptureEntitlement;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import br.com.cshub.taxify.service.firmaccess.TermsAcceptanceService;
import br.com.cshub.taxify.service.integration.IntegrationKeyVault;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * N2-RN-17, 18 (a): without CERT_ENCRYPTION_KEY a changed SIEG key would go unnoticed - a firm turned on for the first
 * time is refused, the pilot already on is never turned off by it.
 */
class NsuCredentialServiceTest {

    private static final UUID FIRM = UUID.randomUUID();
    private final FirmIntegrationService integrations = mock(FirmIntegrationService.class);
    private final MessageService messages = mock(MessageService.class);

    private NsuCredentialService service(String secret) {
        IntegrationKeyVault vault = new IntegrationKeyVault(new SecretCipher(secret), new IntegrationKeyProperties());
        return new NsuCredentialService(integrations, mock(FirmAccessService.class), mock(TermsAcceptanceService.class),
                mock(CompanyRepository.class), mock(CaptureEntitlement.class), messages, vault);
    }

    private void key(ApiKeyValidation validation) {
        FirmIntegration integration = new FirmIntegration();
        integration.setType(IntegrationType.SIEG);
        integration.setApiKey("chave-ficticia-0001-abcdef");
        integration.setApiKeyValidation(validation);
        when(integrations.find(FIRM, IntegrationType.SIEG)).thenReturn(Optional.of(integration));
        when(messages.getMessage(any())).thenReturn("mensagem");
    }

    @Test
    void withoutTheEncryptionKeyANewFirmIsRefusedAndOneAlreadyOnIsNot() {
        key(ApiKeyValidation.VALID);
        NsuCredentialService withoutKey = service("");

        assertThatThrownBy(() -> withoutKey.requireUsable(FIRM, false)).isInstanceOfSatisfying(ConflictException.class,
                error -> assertThat(error.getCode()).isEqualTo("error.capture.nsu.encryption.key.missing"));
        assertThat(withoutKey.requireUsable(FIRM, true)).isNull();
        assertThat(service("MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=").requireUsable(FIRM, false)).isNull();
    }

    @Test
    void aMissingOrRefusedKeyComesFirstWhateverTheEncryptionKey() {
        when(integrations.find(FIRM, IntegrationType.SIEG)).thenReturn(Optional.empty());
        when(messages.getMessage(any())).thenReturn("mensagem");
        assertThatThrownBy(() -> service("").requireUsable(FIRM, true)).isInstanceOfSatisfying(ConflictException.class,
                error -> assertThat(error.getCode()).isEqualTo("error.capture.nsu.credential.missing"));
        key(ApiKeyValidation.INVALID);
        assertThatThrownBy(() -> service("").requireUsable(FIRM, true)).isInstanceOfSatisfying(ConflictException.class,
                error -> assertThat(error.getCode()).isEqualTo("error.capture.nsu.credential.invalid"));
    }
}
