package br.com.cshub.taxify.service.firmaccess;

import br.com.cshub.taxify.config.SaasProperties;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.firmaccess.FirmNotification;
import br.com.cshub.taxify.enumerated.FirmNotificationType;
import br.com.cshub.taxify.domain.firmaccess.FirmSubscription;
import br.com.cshub.taxify.enumerated.FirmSubscriptionStatus;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.enumerated.UserProfileEnum;
import br.com.cshub.taxify.integration.mail.MailMessage;
import br.com.cshub.taxify.integration.mail.MailSendException;
import br.com.cshub.taxify.integration.mail.MailSender;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.FirmNotificationRepository;
import br.com.cshub.taxify.repository.FirmSubscriptionRepository;
import br.com.cshub.taxify.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import br.com.cshub.taxify.enumerated.BlockedReason;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** F1-RN-16: CA1-22, CT1-37, CT1-38, CT1-39 (e-mail pela implementação falsa, nada sai de verdade). */
class TrialNoticeSchedulerTest {

    private final FirmSubscriptionRepository subscriptions = mock(FirmSubscriptionRepository.class);
    private final FirmNotificationRepository notifications = mock(FirmNotificationRepository.class);
    private final AccountingFirmRepository firms = mock(AccountingFirmRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final FirmAccessService access = mock(FirmAccessService.class);
    private final MailSender mail = mock(MailSender.class);
    private final MutableClock clock = new MutableClock(LocalDateTime.of(2026, 12, 6, 9, 0));
    private final Set<String> sent = new HashSet<>();
    private TrialNoticeScheduler scheduler;
    private FirmSubscription subscription;
    private AccountingFirm firm;

    @BeforeEach
    void setUp() {
        scheduler = new TrialNoticeScheduler(subscriptions, notifications, firms, users, access, mail, new SaasProperties(), clock);
        firm = new AccountingFirm(UUID.randomUUID());
        firm.setName("Escritório Fictício");
        subscription = new FirmSubscription();
        subscription.setAccountingFirmId(firm.getId());
        subscription.setStatus(FirmSubscriptionStatus.TRIAL);
        subscription.setTrialEndsOn(LocalDate.of(2026, 12, 9));
        User admin = new User(UUID.randomUUID());
        admin.setProfile(UserProfileEnum.ADMIN);
        admin.setEmail("dona@ficticio.test");
        User employee = new User(UUID.randomUUID());
        employee.setProfile(UserProfileEnum.EMPLOYEE);
        employee.setEmail("colaborador@ficticio.test");
        when(subscriptions.findByStatusInAndDeletedIsFalse(TrialNoticeScheduler.NOTICE_STATUSES)).thenReturn(List.of(subscription));
        when(firms.findFirstByIdAndDeletedIsFalse(firm.getId())).thenReturn(Optional.of(firm));
        when(users.findByAccountingFirm_IdAndDeletedIsFalse(firm.getId())).thenReturn(List.of(admin, employee));
        lenient().when(access.evaluate(any(), any())).thenAnswer(invocation ->
                FirmAccessRules.evaluate(firm.getId(), invocation.getArgument(1), false, LocalDate.now(clock)));
        // the unique key (firm, type, trial_ends_on), in memory
        lenient().when(notifications.existsByAccountingFirmIdAndTypeAndReferenceDate(any(), any(), any()))
                .thenAnswer(invocation -> sent.contains(invocation.getArgument(1) + "@" + invocation.getArgument(2)));
        lenient().when(notifications.saveAndFlush(any(FirmNotification.class))).thenAnswer(invocation -> {
            FirmNotification notification = invocation.getArgument(0);
            if (!sent.add(notification.getType() + "@" + notification.getReferenceDate())) {
                throw new DuplicateKeyException("Duplicate entry");
            }
            return notification;
        });
        lenient().doAnswer(invocation -> {
            FirmNotification notification = invocation.getArgument(0);
            sent.remove(notification.getType() + "@" + notification.getReferenceDate());
            return null;
        }).when(notifications).delete(any(FirmNotification.class));
    }

    /** CA-07 (CC-RN-05): the day after the end, still blocked by the trial → 1 TRIAL_EXPIRED, none on the next run. */
    @Test
    void theDayAfterTheEndATrialExpiredNotice() {
        runOn(10, 9);
        runOn(10, 15);
        // the agendador of 00:10 wrote the BLOCKED meanwhile: the same notice is not sent again
        subscription.setStatus(FirmSubscriptionStatus.BLOCKED);
        subscription.setBlockedReason(BlockedReason.TRIAL_EXPIRED);
        runOn(10, 16);
        runOn(11, 9);

        ArgumentCaptor<MailMessage> messages = ArgumentCaptor.forClass(MailMessage.class);
        verify(mail, times(1)).send(messages.capture());
        MailMessage message = messages.getValue();
        assertThat(message.subject()).isEqualTo("Seu teste do Taxify terminou");
        assertThat(message.to()).containsExactly("dona@ficticio.test");
        assertThat(message.body()).contains("Escritório Fictício").contains("09/12/2026").contains("somente leitura")
                .contains("/assinatura");
        assertThat(sent).containsExactly("TRIAL_EXPIRED@2026-12-09");
    }

    /** CC-RN-05: released (or suspended) on the day after the end → no TRIAL_EXPIRED. */
    @Test
    void noTrialExpiredWhenNoLongerBlockedByTheTrial() {
        subscription.setStatus(FirmSubscriptionStatus.ACTIVE);
        runOn(10, 9);
        subscription.setStatus(FirmSubscriptionStatus.BLOCKED);
        subscription.setBlockedReason(BlockedReason.MANUAL);
        runOn(10, 10);

        verify(mail, never()).send(any());
    }

    /** B-CC-03: the notice is reserved before sending - the instance that loses the unique key sends nothing. */
    @Test
    void twoInstancesSendOneNotice() {
        clock.set(LocalDateTime.of(2026, 12, 6, 9, 0));
        // the other instance reserved it between our check and our INSERT
        when(notifications.existsByAccountingFirmIdAndTypeAndReferenceDate(any(), any(), any())).thenReturn(false);
        sent.add("TRIAL_D3@2026-12-09");

        assertThat(scheduler.sendDue()).isZero();
        verify(mail, never()).send(any());
    }

    /** Another integrity failure on the reservation is not "the other instance": nothing is sent, the batch goes on. */
    @Test
    void aReservationFailureThatIsNotADuplicateSendsNothing() {
        when(notifications.saveAndFlush(any(FirmNotification.class))).thenThrow(new DataIntegrityViolationException("fk"));

        runOn(6, 9);

        verify(mail, never()).send(any());
        assertThat(sent).isEmpty();
    }

    @Test
    void theD3TextPointsToThePlans() {
        runOn(6, 9);

        ArgumentCaptor<MailMessage> messages = ArgumentCaptor.forClass(MailMessage.class);
        verify(mail).send(messages.capture());
        assertThat(messages.getValue().body()).contains("veja os planos em").contains("/assinatura")
                .doesNotContain("fale com a CS Hub");
    }

    private void runOn(int day, int hour) {
        clock.set(LocalDateTime.of(2026, 12, day, hour, 0));
        scheduler.sendDue();
    }

    /** CA1-22 / CT1-37: 06, 08 e 09/12, duas vezes por dia → exatamente 1 D3, 1 D1 e 1 D0, só aos ADMIN. */
    @Test
    void oneNoticeOfEachKindEvenRunningTwiceADay() {
        for (int day : new int[]{6, 7, 8, 9}) {
            runOn(day, 9);
            runOn(day, 15);
        }

        ArgumentCaptor<MailMessage> messages = ArgumentCaptor.forClass(MailMessage.class);
        verify(mail, times(3)).send(messages.capture());
        assertThat(messages.getAllValues()).extracting(MailMessage::subject).containsExactly(
                "Seu teste do Taxify termina em 3 dias", "Seu teste do Taxify termina amanhã", "Seu teste do Taxify termina hoje");
        assertThat(messages.getAllValues()).allSatisfy(message -> {
            assertThat(message.to()).containsExactly("dona@ficticio.test");
            assertThat(message.body()).contains("Escritório Fictício").contains("09/12/2026");
        });
        assertThat(sent).containsExactlyInAnyOrder("TRIAL_D3@2026-12-09", "TRIAL_D1@2026-12-09", "TRIAL_D0@2026-12-09");
    }

    /** CT1-38: D3 enviado e o teste estendido até 20/12 → novos D3, D1 e D0 para 20/12. */
    @Test
    void anExtendedTrialGetsNewNotices() {
        runOn(6, 9);
        subscription.setTrialEndsOn(LocalDate.of(2026, 12, 20));
        runOn(17, 9);
        runOn(19, 9);
        runOn(20, 9);

        assertThat(sent).containsExactlyInAnyOrder("TRIAL_D3@2026-12-09",
                "TRIAL_D3@2026-12-20", "TRIAL_D1@2026-12-20", "TRIAL_D0@2026-12-20");
    }

    /** CT1-39: agendador parado de 05 a 07/12 → o D3 não sai atrasado; o D1 sai em 08/12. */
    @Test
    void aMissedNoticeIsNotSentLate() {
        runOn(8, 9);

        assertThat(sent).containsExactly("TRIAL_D1@2026-12-09");
    }

    /** F1-RN-17: falha no envio não grava o aviso, e a rodada seguinte do mesmo dia tenta de novo. */
    @Test
    void aFailedSendIsRetriedOnTheNextRun() {
        doThrow(new MailSendException("SES fora")).doNothing().when(mail).send(any());

        runOn(6, 9);
        assertThat(sent).isEmpty();
        runOn(6, 15);
        assertThat(sent).containsExactly("TRIAL_D3@2026-12-09");
    }
}
