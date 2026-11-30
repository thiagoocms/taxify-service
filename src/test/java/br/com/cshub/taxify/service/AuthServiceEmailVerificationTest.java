package br.com.cshub.taxify.service;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.config.SaasProperties;
import br.com.cshub.taxify.domain.auth.Auth;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.auth.AuthLoginDTO;
import br.com.cshub.taxify.exception.ForbiddenException;
import br.com.cshub.taxify.service.firmaccess.EmailVerificationService;
import br.com.cshub.taxify.service.firmaccess.FirmAccess;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.CredentialsExpiredException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Verificação de e-mail no login: obrigatória (padrão) ou dispensada (SES em sandbox). Dados fictícios. */
class AuthServiceEmailVerificationTest {

    private final TokenService tokens = mock(TokenService.class);
    private final AuthenticationManager manager = mock(AuthenticationManager.class);
    private final MessageService messages = mock(MessageService.class);
    private final FirmAccessService access = mock(FirmAccessService.class);
    private final EmailVerificationService verification = mock(EmailVerificationService.class);
    private final SaasProperties properties = new SaasProperties();
    private AuthService service;
    private UUID firmId;
    private Auth auth;

    @BeforeEach
    void setUp() {
        service = new AuthService(tokens, manager, messages, access, properties, verification);
        when(messages.getMessage(anyString())).thenAnswer(i -> i.getArgument(0));
        br.com.cshub.taxify.domain.accountingfirm.AccountingFirm firm = new br.com.cshub.taxify.domain.accountingfirm.AccountingFirm(UUID.randomUUID());
        firmId = firm.getId();
        User user = new User(UUID.randomUUID());
        user.setAccountingFirm(firm);
        user.setLogin("dono.ficticio");
        auth = new Auth(user, false);
        when(manager.authenticate(any())).thenReturn(new UsernamePasswordAuthenticationToken(auth, "x"));
        when(tokens.generateToken(auth)).thenReturn("jwt-ficticio");
        FirmAccess pending = mock(FirmAccess.class);
        when(pending.pendingVerification()).thenReturn(true);
        when(access.accessOf(firmId)).thenReturn(pending);
    }

    private static AuthLoginDTO login() {
        AuthLoginDTO dto = new AuthLoginDTO();
        dto.setAuth(Base64.getEncoder().encodeToString("dono.ficticio:segredo".getBytes()));
        return dto;
    }

    @Test
    void pendingFirmCannotLoginWhenVerificationIsRequired() {
        assertThatThrownBy(() -> service.auth(login())).isInstanceOf(ForbiddenException.class);
        verify(verification, never()).releasePendingWithoutVerification(any());
    }

    @Test
    void expiredCredentialsStillMeanNotVerifiedWhenRequired() {
        when(manager.authenticate(any())).thenThrow(new CredentialsExpiredException("x"));
        assertThatThrownBy(() -> service.auth(login())).isInstanceOf(ForbiddenException.class);
    }

    @Test
    void pendingFirmIsReleasedAndLogsInWithoutVerification() {
        properties.setSignupEmailVerificationRequired(false);

        assertThat(service.auth(login()).token()).isEqualTo("jwt-ficticio");
        verify(verification).releasePendingWithoutVerification(firmId);
    }
}
