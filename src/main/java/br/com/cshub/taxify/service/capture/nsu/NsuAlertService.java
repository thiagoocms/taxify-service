package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.common.SqlErrors;
import br.com.cshub.taxify.config.SaasProperties;
import br.com.cshub.taxify.config.SiegNsuProperties;
import br.com.cshub.taxify.enumerated.NsuHealthLevel;
import br.com.cshub.taxify.enumerated.NsuHealthReason;
import br.com.cshub.taxify.integration.mail.MailMessage;
import br.com.cshub.taxify.integration.mail.MailSender;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.repository.CaptureStreamAlertRepository;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import br.com.cshub.taxify.service.firmaccess.RoutineGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * N2-RN-41: the alert e-mails of the NSU health for the platform's own addresses ({@code TAXIFY_PLATFORM_ALERT_EMAILS};
 * empty = nothing is sent). Two kinds: the immediate warning when a stream turns {@code CRITICAL} - at most one per
 * stream, reason and day, reserved by the unique key of {@code capture_stream_alerts} before sending, so with two
 * instances only the one that reserved sends - and the daily digest when some stream is {@code CRITICAL} or
 * {@code ATTENTION}. The mail goes through the {@link MailSender} (allowlist, interval, daily ceiling); a failure to send
 * is logged with the exception's class and never retried the same day. Logs carry ids and codes only.
 */
@Service
public class NsuAlertService {

    private static final Logger log = LoggerFactory.getLogger(NsuAlertService.class);

    private final NsuHealthService healthService;
    private final CaptureStreamAlertRepository alertRepository;
    private final AccountingFirmRepository firmRepository;
    private final FirmAccessService firmAccessService;
    private final MailSender mailSender;
    private final SiegNsuProperties properties;
    private final SaasProperties saasProperties;
    private final Clock clock;

    public NsuAlertService(NsuHealthService healthService, CaptureStreamAlertRepository alertRepository,
                           AccountingFirmRepository firmRepository, FirmAccessService firmAccessService, MailSender mailSender,
                           SiegNsuProperties properties, SaasProperties saasProperties, Clock clock) {
        this.healthService = healthService;
        this.alertRepository = alertRepository;
        this.firmRepository = firmRepository;
        this.firmAccessService = firmAccessService;
        this.mailSender = mailSender;
        this.properties = properties;
        this.saasProperties = saasProperties;
        this.clock = clock;
    }

    /** Whether any e-mail can leave at all: the switch on and at least one address (the cheap check before any query). */
    public boolean configured() {
        return properties.isAlertsEmailEnabled() && !properties.alertRecipients().isEmpty();
    }

    /**
     * The end of a cycle of the firm's stream: if it is {@code CRITICAL} now, each critical reason not yet alerted today
     * is reserved and, if any was new, one e-mail goes out. Never throws.
     *
     * @return the e-mails sent (0 or 1)
     */
    public int onCycleEnd(UUID firmId) {
        if (!configured()) {
            return 0;
        }
        try {
            NsuHealthService.FirmHealth health = healthService.evaluateFirms(List.of(firmId)).get(firmId);
            if (health == null || health.health().level() != NsuHealthLevel.CRITICAL || health.stream() == null) {
                return 0;
            }
            LocalDate today = LocalDate.now(clock);
            List<String> fresh = new ArrayList<>();
            for (NsuHealthReason reason : health.health().reasons()) {
                if (reason.level() == NsuHealthLevel.CRITICAL
                        && alertRepository.reserve(health.stream().id(), reason.name(), today, clock.instant())) {
                    fresh.add(reason.name());
                }
            }
            if (fresh.isEmpty()) {
                return 0; // already alerted today (or the other instance reserved it)
            }
            List<String> to = recipients();
            if (to.isEmpty()) {
                return 0;
            }
            NsuAlertMailTemplate.Line line = line(health, names(List.of(firmId)).get(firmId), fresh);
            boolean sent = send(NsuAlertMailTemplate.critical(to, line, saasProperties.getPublicUrl()));
            if (sent) {
                log.info("capture.nsu.alert.sent streamId={} reason={}", health.stream().id(), String.join(",", fresh));
            }
            return sent ? 1 : 0;
        } catch (RuntimeException e) {
            log.warn("capture.nsu.alert.failed firmId={} error={}", firmId, SqlErrors.describe(e));
            return 0;
        }
    }

    /**
     * The daily digest: only when some stream is {@code CRITICAL} or {@code ATTENTION} (firms that are read-only for the
     * routines are left out - their stream is stopped on purpose). @return the e-mails sent (0 or 1)
     */
    public int sendDigest() {
        if (!configured()) {
            return 0;
        }
        List<NsuHealthService.FirmHealth> problems = healthService.evaluateAll().values().stream()
                .filter(item -> item.health().level().isProblem()).toList();
        if (problems.isEmpty()) {
            return 0;
        }
        RoutineGate gate = firmAccessService.routineGate("nsu-alerts").prefetch(problems.stream().map(NsuHealthService.FirmHealth::firmId).toList());
        problems = problems.stream().filter(item -> gate.allowsFirm(item.firmId()))
                .sorted((a, b) -> a.health().level().compareTo(b.health().level())).toList();
        if (problems.isEmpty()) {
            return 0;
        }
        List<String> to = recipients();
        if (to.isEmpty()) {
            return 0;
        }
        Map<UUID, String> names = names(problems.stream().map(NsuHealthService.FirmHealth::firmId).toList());
        List<NsuAlertMailTemplate.Line> lines = problems.stream()
                .map(item -> line(item, names.get(item.firmId()), item.health().reasons().stream().map(Enum::name).toList())).toList();
        boolean sent = send(NsuAlertMailTemplate.digest(to, lines, saasProperties.getPublicUrl()));
        if (sent) {
            log.info("capture.nsu.alert.digest.sent firms={}", lines.size());
        }
        return sent ? 1 : 0;
    }

    /** Purges what is no longer needed (retention 400 days). */
    public void purge() {
        alertRepository.purgeBefore(LocalDate.now(clock).minusDays(400));
    }

    private List<String> recipients() {
        return properties.alertRecipients().stream().filter(mailSender::accepts).toList();
    }

    private boolean send(MailMessage message) {
        try {
            mailSender.send(message);
            return true;
        } catch (RuntimeException e) {
            log.warn("capture.nsu.alert.mail.failed code={}", e.getClass().getSimpleName());
            return false;
        }
    }

    private static NsuAlertMailTemplate.Line line(NsuHealthService.FirmHealth item, String firmName, List<String> reasons) {
        Long lag = item.stream() == null || item.stream().cursor() == null || item.stream().providerLast() == null ? null
                : Math.max(0, item.stream().providerLast() - item.stream().cursor());
        return new NsuAlertMailTemplate.Line(firmName, item.health().level().name(), reasons,
                item.stream() == null ? 0 : item.stream().consecutiveFailures(), lag, item.readFailuresOpen());
    }

    private Map<UUID, String> names(List<UUID> firmIds) {
        Map<UUID, String> names = new HashMap<>();
        for (AccountingFirm firm : firmRepository.findAllById(firmIds)) {
            names.put(firm.getId(), firm.getName());
        }
        return names;
    }
}
