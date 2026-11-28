package br.com.cshub.taxify.service.firmaccess;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.config.SaasProperties;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.firmaccess.TermsAcceptance;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.enumerated.UserProfileEnum;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ForbiddenException;
import br.com.cshub.taxify.repository.TermsAcceptanceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** NSU-RN-38 (P-NSU-14 c): the new acceptance of the terms by the firms already registered. */
class TermsAcceptanceServiceTest {

    private final TermsAcceptanceRepository repository = mock(TermsAcceptanceRepository.class);
    private final CurrentUserService currentUser = mock(CurrentUserService.class);
    private final MessageService messages = mock(MessageService.class);
    private final SaasProperties properties = new SaasProperties();
    private final UUID firmId = UUID.randomUUID();
    private TermsAcceptanceService service;

    @BeforeEach
    void setUp() {
        when(messages.getMessage(anyString())).thenReturn("mensagem");
        when(repository.findFirstByAccountingFirmIdAndDeletedIsFalseOrderByAcceptedAtDesc(any())).thenReturn(Optional.empty());
        service = new TermsAcceptanceService(repository, properties, currentUser, messages, new MutableClock(LocalDateTime.of(2026, 11, 28, 9, 0)));
        properties.setTermsVersion("2026-12");
    }

    private void loggedIn(UserProfileEnum profile) {
        User user = mock(User.class);
        AccountingFirm firm = mock(AccountingFirm.class);
        when(firm.getId()).thenReturn(firmId);
        when(user.getAccountingFirm()).thenReturn(firm);
        when(user.getProfile()).thenReturn(profile);
        when(user.getId()).thenReturn(UUID.randomUUID());
        when(currentUser.getCurrentUser()).thenReturn(Optional.of(user));
    }

    @Test
    void offByDefaultNothingIsRequired() {
        assertThat(service.requiredVersion()).isEmpty();
        assertThat(service.pending(firmId)).isFalse();
    }

    @Test
    void aDraftOrBlankVersionRequiresNothingEvenWhenOn() {
        properties.setTermsReacceptEnabled(true);
        properties.setTermsVersion("RASCUNHO-2");
        assertThat(service.pending(firmId)).isFalse();
        properties.setTermsVersion("");
        assertThat(service.pending(firmId)).isFalse();
    }

    @Test
    void aFirmWithoutTheCurrentVersionIsHeldUntilTheAdminAccepts() {
        properties.setTermsReacceptEnabled(true);
        when(repository.existsByAccountingFirmIdAndTermsVersionAndDeletedIsFalse(firmId, "2026-12")).thenReturn(false);
        assertThat(service.pending(firmId)).isTrue();

        loggedIn(UserProfileEnum.EMPLOYEE);
        assertThatThrownBy(() -> service.accept("2026-12", "10.0.0.1")).isInstanceOf(ForbiddenException.class);

        loggedIn(UserProfileEnum.ADMIN);
        assertThatThrownBy(() -> service.accept("2026-11", "10.0.0.1")).isInstanceOf(ConflictException.class);
        service.accept("2026-12", "10.0.0.1");
        ArgumentCaptor<TermsAcceptance> saved = ArgumentCaptor.forClass(TermsAcceptance.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getTermsVersion()).isEqualTo("2026-12");
        assertThat(saved.getValue().getAccountingFirmId()).isEqualTo(firmId);
        // remembered: no query after the acceptance
        assertThat(service.pending(firmId)).isFalse();
        verify(repository, times(2)).existsByAccountingFirmIdAndTermsVersionAndDeletedIsFalse(eq(firmId), eq("2026-12"));
    }

    @Test
    void acceptingAgainAddsNoRow() {
        properties.setTermsReacceptEnabled(true);
        when(repository.existsByAccountingFirmIdAndTermsVersionAndDeletedIsFalse(firmId, "2026-12")).thenReturn(true);
        loggedIn(UserProfileEnum.ADMIN);
        service.accept("2026-12", "10.0.0.1");
        verify(repository, never()).save(any());
    }
}
