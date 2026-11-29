package br.com.cshub.taxify.service.firmaccess;

import br.com.cshub.taxify.common.DuplicateKeys;
import br.com.cshub.taxify.config.SaasProperties;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.firmaccess.FirmNotification;
import br.com.cshub.taxify.enumerated.FirmNotificationType;
import br.com.cshub.taxify.domain.firmaccess.FirmSubscription;
import br.com.cshub.taxify.enumerated.FirmSubscriptionStatus;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.enumerated.UserProfileEnum;
import br.com.cshub.taxify.enumerated.BlockedReason;
import br.com.cshub.taxify.integration.mail.MailSendException;
import br.com.cshub.taxify.integration.mail.MailSender;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.FirmNotificationRepository;
import br.com.cshub.taxify.repository.FirmSubscriptionRepository;
import br.com.cshub.taxify.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Avisos do fim do teste por e-mail (F1-RN-16): todo dia ({@code TAXIFY_TRIAL_NOTICE_CRON}, horário de Recife), aos
 * e-mails dos ADMIN de cada escritório em TRIAL - TRIAL_D3 quando faltam 3 dias, TRIAL_D1 quando falta 1 e TRIAL_D0 no
 * último dia.
 * <ul>
 *   <li>Idempotente: a chave única (escritório, tipo, {@code trial_ends_on}) de firm_notifications - rodar duas vezes no
 *       mesmo dia não manda de novo. Um teste estendido tem outra data e ganha avisos novos.</li>
 *   <li>Um aviso cuja data passou (o agendador ficou parado) não sai atrasado.</li>
 *   <li>A linha é reservada antes do envio: com duas instâncias, só uma envia (spec 2026-11-29, B-CC-03).</li>
 *   <li>Falha de envio: a reserva é desfeita, e a próxima rodada do mesmo dia tenta de novo.</li>
 *   <li>No dia seguinte ao fim do teste, TRIAL_EXPIRED se o escritório continua bloqueado pelo teste vencido
 *       (CC-RN-05). Os textos levam ao {@code /assinatura}.</li>
 * </ul>
 */
@Component
public class TrialNoticeScheduler {

    private static final Logger log = LoggerFactory.getLogger(TrialNoticeScheduler.class);

    /** TRIAL for D3/D1/D0; BLOCKED for TRIAL_EXPIRED (a TRIAL past its end is evaluated as BLOCKED too). */
    static final List<FirmSubscriptionStatus> NOTICE_STATUSES = List.of(FirmSubscriptionStatus.TRIAL, FirmSubscriptionStatus.BLOCKED);

    private final AtomicBoolean running = new AtomicBoolean(false);

    private final FirmSubscriptionRepository subscriptionRepository;
    private final FirmNotificationRepository notificationRepository;
    private final AccountingFirmRepository firmRepository;
    private final UserRepository userRepository;
    private final FirmAccessService accessService;
    private final MailSender mailSender;
    private final SaasProperties properties;
    private final Clock clock;

    public TrialNoticeScheduler(FirmSubscriptionRepository subscriptionRepository, FirmNotificationRepository notificationRepository,
                                AccountingFirmRepository firmRepository, UserRepository userRepository,
                                FirmAccessService accessService, MailSender mailSender, SaasProperties properties, Clock clock) {
        this.subscriptionRepository = subscriptionRepository;
        this.notificationRepository = notificationRepository;
        this.firmRepository = firmRepository;
        this.userRepository = userRepository;
        this.accessService = accessService;
        this.mailSender = mailSender;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(cron = "${taxify.saas.trial-notice-cron:0 0 9 * * *}", zone = "America/Recife")
    public void tick() {
        if (!properties.isTrialNoticeEnabled()) {
            return;
        }
        // one run at a time: a slow run is not overlapped by the next tick (convention 3.8.8)
        if (!running.compareAndSet(false, true)) {
            log.info("Trial notice run still running from the previous tick - skipped");
            return;
        }
        try {
            int sent = sendDue();
            if (sent > 0) {
                log.info("trial.notice.sent count={}", sent);
            }
        } catch (RuntimeException e) {
            log.warn("Trial notice run failed", e);
        } finally {
            running.set(false);
        }
    }

    public int sendDue() {
        LocalDate today = LocalDate.now(clock);
        int sent = 0;
        for (FirmSubscription subscription : subscriptionRepository.findByStatusInAndDeletedIsFalse(NOTICE_STATUSES)) {
            Optional<FirmNotificationType> due = FirmAccessRules.noticeDue(subscription.getTrialEndsOn(), today);
            if (due.isEmpty() || !applies(due.get(), accessService.evaluate(subscription.getAccountingFirmId(), subscription))
                    || notificationRepository.existsByAccountingFirmIdAndTypeAndReferenceDate(
                    subscription.getAccountingFirmId(), due.get(), subscription.getTrialEndsOn())) {
                continue;
            }
            try {
                if (send(subscription, due.get())) {
                    sent++;
                }
            } catch (RuntimeException e) {
                // one firm never stops the batch
                log.warn("trial.notice.failed firm={} type={} error={}", subscription.getAccountingFirmId(), due.get(),
                        e.getClass().getSimpleName());
            }
        }
        return sent;
    }

    /**
     * D3/D1/D0 while the trial is valid; TRIAL_EXPIRED (CC-RN-05) only while the firm is still read-only for the
     * expired trial - the agendador of 00:10 may or may not have written the BLOCKED yet, the effective access decides.
     */
    static boolean applies(FirmNotificationType type, FirmAccess access) {
        if (type.afterTheEnd()) {
            return !access.exempt() && access.status() == FirmSubscriptionStatus.BLOCKED
                    && access.reason() == BlockedReason.TRIAL_EXPIRED;
        }
        return access.trialLimited();
    }

    /**
     * Reserves the notice first (the INSERT of firm_notifications, committed at once - no transaction here) and only
     * then sends: with two instances at 09:00 the unique key lets one of them through, the other skips (before this, both
     * could send and only one would record it). A failed send gives the reservation back, so the next run of the same
     * day tries again.
     */
    private boolean send(FirmSubscription subscription, FirmNotificationType type) {
        AccountingFirm firm = firmRepository.findFirstByIdAndDeletedIsFalse(subscription.getAccountingFirmId()).orElse(null);
        if (firm == null) {
            return false;
        }
        List<String> admins = userRepository.findByAccountingFirm_IdAndDeletedIsFalse(firm.getId()).stream()
                .filter(user -> user.getProfile() == UserProfileEnum.ADMIN)
                .map(User::getEmail)
                .filter(email -> email != null && !email.isBlank())
                .distinct()
                .toList();
        if (admins.isEmpty()) {
            return false;
        }
        FirmNotification reservation;
        try {
            reservation = notificationRepository.saveAndFlush(
                    new FirmNotification(firm.getId(), type, subscription.getTrialEndsOn(), LocalDateTime.now(clock)));
        } catch (DataIntegrityViolationException e) {
            if (!DuplicateKeys.isDuplicateKey(e)) {
                log.warn("trial.notice.reserve.failed firm={} type={} error={}", firm.getId(), type, e.getClass().getSimpleName());
                throw e;
            }
            // the other instance reserved the same notice - the unique key held
            return false;
        }
        try {
            mailSender.send(FirmMailTemplates.trialNotice(admins, firm.getName(), type, subscription.getTrialEndsOn(),
                    properties.getPublicUrl()));
        } catch (RuntimeException e) {
            // MailSendException carries only the safe detail; anything else, only its class (the text could carry an address)
            String detail = e instanceof MailSendException ? e.getMessage() : e.getClass().getSimpleName();
            log.warn("trial.notice.failed firm={} type={} - tried again on the next run: {}", firm.getId(), type, detail);
            release(reservation);
            return false;
        }
        return true;
    }

    /** Gives a reservation back after a failed send; if even that fails, the notice is not sent again (logged). */
    private void release(FirmNotification reservation) {
        try {
            notificationRepository.delete(reservation);
        } catch (RuntimeException e) {
            log.warn("trial.notice.release.failed firm={} type={} error={}", reservation.getAccountingFirmId(),
                    reservation.getType(), e.getClass().getSimpleName());
        }
    }
}
