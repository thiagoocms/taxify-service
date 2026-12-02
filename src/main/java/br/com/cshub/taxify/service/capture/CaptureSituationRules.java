package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.enumerated.CaptureChannel;
import br.com.cshub.taxify.enumerated.CaptureFailureCode;
import br.com.cshub.taxify.enumerated.CaptureSituation;
import br.com.cshub.taxify.enumerated.CaptureStage;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * A situação de cada canal e da empresa no painel da captura (CP-RN-06 a CP-RN-08), uma função pura: sem I/O, sem
 * relógio (o "agora" e o "hoje" de Recife vêm de fora). Vale a primeira linha da tabela que se aplica. O motivo sai
 * como chave do i18n e argumentos ({@link Reason}); quem monta a resposta resolve o texto.
 *
 * <p>Nenhuma regra fiscal: "em dia" e "atrasada" são decisões de produto (P-CP-03), com as janelas configuráveis.
 */
public final class CaptureSituationRules {

    /** CNC-RN-02: SEFAZ or ADN without a certificate of the company or of the head office. */
    public static final String CERTIFICATE_MISSING = "capture.reason.certificate.missing";
    /** CNC-RN-04: no channel left once the not configured and the out of plan ones are set aside. */
    public static final String NO_CHANNEL_CONFIGURED = "capture.reason.no.channel.configured";
    /** CNC-RN-05: a valid certificate arrived after a CERT_MISSING / CERT_EXPIRED; waiting for the next query. */
    public static final String CERTIFICATE_RECEIVED = "capture.reason.direct.certificate.received";

    /** The channel needs a CNPJ and the company has none (individual): not applicable. */
    public static final String CNPJ_REQUIRED = "capture.reason.cnpj.required";
    /** The registration lacks the UF the SEFAZ NF-e and CT-e ask with. */
    /** No document, or one that is neither a CNPJ nor a CPF: the registration lacks the CNPJ. */
    public static final String CNPJ_MISSING = "capture.reason.registration.cnpj.missing";
    public static final String UF_MISSING = "capture.reason.registration.uf.missing";

    /** The open failures of the stage that a certificate arriving makes old (CNC-RN-05). */
    private static final Set<CaptureFailureCode> CERTIFICATE_FAILURES =
            EnumSet.of(CaptureFailureCode.CERT_MISSING, CaptureFailureCode.CERT_EXPIRED);

    /** The SIEG answers that mean "wait and ask again" (429, 5xx): a warning while isolated, an error once they persist. */
    public static final Set<CaptureFailureCode> TRANSIENT_SIEG_FAILURES =
            EnumSet.of(CaptureFailureCode.SIEG_RATE_LIMITED, CaptureFailureCode.SIEG_UNAVAILABLE);
    /** "O SIEG pediu para esperar em {0}. Nova tentativa por volta de {1}." - + the code, + {@code .notime}. */
    public static final String TRANSIENT_REASON = "capture.reason.sieg.transient.";

    private CaptureSituationRules() {
    }

    /**
     * When an open transient SIEG failure stops being a warning: {@code maxConsecutiveFailures} failures in a row, or the
     * stage's last success older than {@code maxHoursWithoutSuccess}. {@link #NONE}: every failure is an error (the old
     * rule).
     */
    public record TransientTolerance(int maxConsecutiveFailures, int maxHoursWithoutSuccess) {
        public static final TransientTolerance NONE = new TransientTolerance(0, 0);

        /**
         * The window follows the queue: a company is tried once per lap, so a success older than the configured hours can
         * be just the previous lap. The window is the larger of the configured hours and {@code maxConsecutiveFailures}
         * laps (lap 0 = unknown: only the configured hours).
         */
        public static TransientTolerance forQueue(int maxConsecutiveFailures, int configuredHours, long lapMinutes) {
            long lapsHours = Math.ceilDiv(Math.max(0, lapMinutes) * Math.max(0, maxConsecutiveFailures), 60L);
            int hours = (int) Math.min(Integer.MAX_VALUE, Math.max(configuredHours, lapsHours));
            return new TransientTolerance(maxConsecutiveFailures, hours);
        }
    }

    /**
     * The open failure is a transient SIEG answer still isolated: fewer than N failures in a row and a success of the
     * stage at most X hours ago (a stage that never succeeded only by the count). The queue retries it on the company's
     * next turn - the screen warns instead of showing an error.
     */
    public static boolean toleratedTransient(StageFacts stage, TransientTolerance tolerance, LocalDateTime now) {
        if (stage == null || !stage.failure() || tolerance == null || !TRANSIENT_SIEG_FAILURES.contains(stage.failureCode())
                || stage.consecutiveFailures() >= tolerance.maxConsecutiveFailures()) {
            return false;
        }
        return stage.lastSuccessAt() == null || now == null
                || Duration.between(stage.lastSuccessAt(), now).compareTo(Duration.ofHours(tolerance.maxHoursWithoutSuccess())) <= 0;
    }

    /** Chave do i18n ({@code capture.reason.*} ou {@code capture.failure.*}) e os argumentos já formatáveis. */
    public record Reason(String key, Object... args) {
    }

    public record Verdict(CaptureSituation situation, Reason reason, CaptureFailureCode failureCode) {

        static Verdict of(CaptureSituation situation, Reason reason) {
            return new Verdict(situation, reason, null);
        }
    }

    /** O último resultado de uma etapa (capture_stage_status). */
    public record StageFacts(CaptureStage stage, boolean failure, LocalDateTime outcomeAt, LocalDateTime lastSuccessAt,
                             LocalDateTime lastFailureAt, CaptureFailureCode failureCode, String providerStatus,
                             CaptureFailureCode warningCode, Integer warningCount, int consecutiveFailures) {
    }

    /** Janelas configuráveis (P-CP-03) e o relógio de Recife. */
    public record Clock(LocalDateTime now, LocalDate today, int siegFreshHours, int directFreshHours) {
    }

    /**
     * ATR-RN-01: what the SIEG "late" is measured against. {@code NSU}: the firm's NSU stream brings the notes, so its
     * health ({@link NsuProblem}) decides and the period's verification is only information, with a ceiling
     * ({@code countMaxHours}) when the count is expected. {@code PERIOD}: the period is the capture; late after
     * {@code periodLimitMinutes}. A null basis is the old rule (24 h fixed).
     */
    public record CaptureBasis(Kind kind, NsuProblem problem, int consecutiveFailures, LocalDateTime upToDateAt,
                               boolean countExpected, int countMaxHours, long periodLimitMinutes) {

        public enum Kind { NSU, PERIOD }

        /** ATR-RN-02, in the order they win. The ATTENTION levels and the gap (ATR-RN-03) are not here on purpose. */
        public enum NsuProblem { NONE, CREDENTIAL, FAILING, STALE }

        public static CaptureBasis period(long limitMinutes) {
            return new CaptureBasis(Kind.PERIOD, NsuProblem.NONE, 0, null, false, 0, limitMinutes);
        }

        public static CaptureBasis nsu(NsuProblem problem, int consecutiveFailures, LocalDateTime upToDateAt,
                                       boolean countExpected, int countMaxHours) {
            return new CaptureBasis(Kind.NSU, problem, consecutiveFailures, upToDateAt, countExpected, countMaxHours, 0);
        }

        public boolean isNsu() {
            return kind == Kind.NSU;
        }

        public boolean hasNsuProblem() {
            return isNsu() && problem != NsuProblem.NONE;
        }

        /** How old the period's verification may be: the ceiling with the NSU (null = not expected), the limit otherwise. */
        public Duration verificationLimit(int fallbackHours) {
            if (isNsu()) {
                return countExpected ? Duration.ofHours(countMaxHours) : null;
            }
            return Duration.ofMinutes(periodLimitMinutes > 0 ? periodLimitMinutes : fallbackHours * 60L);
        }
    }

    /** Os fatos do canal SIEG de uma empresa (fiscal_xml_sync_control, direito, etapas). */
    public record SiegFacts(boolean firmAllowed, boolean entitled, boolean hasSubscription, LocalDateTime lastAttemptAt,
                            int receivedTotalSieg, int receivedImported, LocalDateTime receivedCheckedAt,
                            Integer issuedTotalSieg, Integer issuedImported, LocalDateTime issuedCheckedAt,
                            LocalDate receivedEventsOn, LocalDate issuedEventsOn, LocalDate serviceInvoicesOn,
                            String receivedPrevMonth, Integer receivedPrevTotalSieg, Integer receivedPrevImported,
                            String issuedPrevMonth, Integer issuedPrevTotalSieg, Integer issuedPrevImported,
                            Map<CaptureStage, StageFacts> stages, Integer queuePosition) {

        /** A verificação completa: a mais antiga das duas; nula enquanto um lado nunca foi verificado. */
        public LocalDateTime verifiedAt() {
            if (receivedCheckedAt == null || issuedCheckedAt == null) {
                return null;
            }
            return issuedCheckedAt.isBefore(receivedCheckedAt) ? issuedCheckedAt : receivedCheckedAt;
        }
    }

    /** Os fatos de SEFAZ ou ADN (controle, certificado, direito, etapa). */
    public record DirectFacts(CaptureChannel channel, boolean firmAllowed, boolean planHasService, boolean hasSubscription,
                              boolean ufMissing, boolean ufCovered, boolean cnpjMissing, boolean certificatePresent,
                              LocalDate certificateValidUntil, boolean controlRow, LocalDateTime lastRunAt, String lastStatus,
                              StageFacts stage, boolean individual) {

        /** Without the {@code individual} fact: a company without a valid CNPJ is then an incomplete registration. */
        public DirectFacts(CaptureChannel channel, boolean firmAllowed, boolean planHasService, boolean hasSubscription,
                           boolean ufMissing, boolean ufCovered, boolean cnpjMissing, boolean certificatePresent,
                           LocalDate certificateValidUntil, boolean controlRow, LocalDateTime lastRunAt, String lastStatus,
                           StageFacts stage) {
            this(channel, firmAllowed, planHasService, hasSubscription, ufMissing, ufCovered, cnpjMissing, certificatePresent,
                    certificateValidUntil, controlRow, lastRunAt, lastStatus, stage, false);
        }
    }

    // ------------------------------------------------------------------ SIEG (CP-RN-06)

    public static Verdict sieg(SiegFacts facts, Clock clock) {
        return sieg(facts, clock, TransientTolerance.NONE, null);
    }

    /**
     * CP-RN-06 with the transient failures (2026-11-30): an open SIEG failure that is a tolerated transient one
     * ({@link #toleratedTransient}) is not COM_ERRO but ATRASADA, with when SIEG refused and the queue's next attempt
     * ({@code nextAttemptAt}, null = unknown). Any other open SIEG failure still wins as COM_ERRO.
     */
    public static Verdict sieg(SiegFacts facts, Clock clock, TransientTolerance tolerance, LocalDateTime nextAttemptAt) {
        return sieg(facts, clock, tolerance, nextAttemptAt, null);
    }

    /** With the {@code basis} of the late rule (ATR-RN-01); null is the old rule. Lines 1 to 4 and the tolerated transient come first. */
    public static Verdict sieg(SiegFacts facts, Clock clock, TransientTolerance tolerance, LocalDateTime nextAttemptAt,
                               CaptureBasis basis) {
        if (!facts.firmAllowed()) {
            return Verdict.of(CaptureSituation.BLOQUEADA, new Reason("capture.reason.blocked"));
        }
        if (!facts.entitled()) {
            return Verdict.of(CaptureSituation.FORA_DO_PLANO, new Reason(facts.hasSubscription()
                    ? "capture.reason.sieg.not.in.plan" : "capture.reason.no.subscription"));
        }
        if (facts.lastAttemptAt() == null) {
            return Verdict.of(CaptureSituation.NUNCA_TENTADA, facts.queuePosition() == null
                    ? new Reason("capture.reason.never.attempted.no.position")
                    // the screen shows the position plus 1 (CP-RN-12): "Posição: 1" is the next one
                    : new Reason("capture.reason.never.attempted", facts.queuePosition() + 1));
        }
        StageFacts failing = mostRecentFailure(facts.stages(), CaptureChannel.SIEG,
                stage -> !toleratedTransient(stage, tolerance, clock.now()));
        if (failing != null) {
            return new Verdict(CaptureSituation.COM_ERRO, failureReason(failing, null), failing.failureCode());
        }
        StageFacts waiting = mostRecentFailure(facts.stages(), CaptureChannel.SIEG);
        if (waiting != null) {
            return Verdict.of(CaptureSituation.ATRASADA, transientReason(waiting, nextAttemptAt));
        }
        Verdict nsuProblem = nsuProblem(basis);
        if (nsuProblem != null) {
            return nsuProblem;
        }
        Reason late = siegLate(facts, clock, basis);
        if (late != null) {
            return Verdict.of(CaptureSituation.ATRASADA, late);
        }
        Reason pending = siegPending(facts, clock);
        if (pending != null) {
            return Verdict.of(CaptureSituation.PENDENTE, pending);
        }
        return Verdict.of(CaptureSituation.EM_DIA, null);
    }

    /*
     * B-ATR-04 (checked): NsuLotWriter stores events and NFS-e (ingestCaptured) in every mode, PARALLEL included, so the NSU
     * basis never waits for the period's event/NFS-e sweep.
     */
    /** ATR-RN-02: the NSU stream stopped or failing is the capture of every company of the firm; null = none (or not the NSU basis). */
    static Verdict nsuProblem(CaptureBasis basis) {
        if (basis == null || !basis.hasNsuProblem()) {
            return null;
        }
        return switch (basis.problem()) {
            case CREDENTIAL -> Verdict.of(CaptureSituation.COM_ERRO, new Reason("capture.reason.nsu.credential"));
            case FAILING -> Verdict.of(CaptureSituation.COM_ERRO, new Reason("capture.reason.nsu.failing", basis.consecutiveFailures()));
            case STALE -> Verdict.of(CaptureSituation.ATRASADA, new Reason("capture.reason.nsu.stale", basis.upToDateAt()));
            case NONE -> null;
        };
    }

    /** CP-RN-06 #5 as before (24 h, sweep). */
    static Reason siegLate(SiegFacts facts, Clock clock) {
        return siegLate(facts, clock, null);
    }

    /**
     * CP-RN-06 #5 by basis (ATR-RN-04, 05): no full verification inside the basis' limit, or events/NFS-e not swept since
     * before yesterday - the sweep only counts outside the NSU basis (the NSU brings events and NFS-e too).
     */
    static Reason siegLate(SiegFacts facts, Clock clock, CaptureBasis basis) {
        LocalDateTime verifiedAt = facts.verifiedAt();
        if (basis != null && basis.isNsu()) {
            return countCeiling(verifiedAt, basis, clock);
        }
        if (verifiedAt == null) {
            return new Reason("capture.reason.never.verified");
        }
        Duration age = Duration.between(verifiedAt, clock.now());
        if (age.compareTo(limit(basis, clock)) > 0) {
            return new Reason("capture.reason.verification.late", age.toHours());
        }
        return sweepLate(facts, clock);
    }

    /** ATR-RN-04: the ceiling of the SIEG total's check when the notes come by NSU; null = no ceiling or not reached. */
    private static Reason countCeiling(LocalDateTime verifiedAt, CaptureBasis basis, Clock clock) {
        Duration ceiling = basis.verificationLimit(clock.siegFreshHours());
        if (ceiling == null) {
            return null;
        }
        if (verifiedAt == null) {
            return new Reason("capture.reason.count.never");
        }
        Duration age = Duration.between(verifiedAt, clock.now());
        return age.compareTo(ceiling) > 0 ? new Reason("capture.reason.count.late", age.toHours()) : null;
    }

    /** The age a verification may reach: the basis' limit, or the configured window without one. Null = no limit (NSU, count not expected). */
    private static Duration limit(CaptureBasis basis, Clock clock) {
        return basis == null ? Duration.ofHours(clock.siegFreshHours()) : basis.verificationLimit(clock.siegFreshHours());
    }

    private static Reason sweepLate(SiegFacts facts, Clock clock) {
        LocalDate yesterday = clock.today().minusDays(1);
        LocalDate oldest = null;
        boolean never = false;
        for (LocalDate day : new LocalDate[]{facts.receivedEventsOn(), facts.issuedEventsOn(), facts.serviceInvoicesOn()}) {
            if (day == null) {
                never = true;
            } else if (day.isBefore(yesterday) && (oldest == null || day.isBefore(oldest))) {
                oldest = day;
            }
        }
        if (oldest != null) {
            return new Reason("capture.reason.sweep.late", oldest);
        }
        if (never) {
            return new Reason("capture.reason.sweep.never");
        }
        return null;
    }

    /** CP-RN-06 #6: um lado verificado no mês corrente com importado &lt; total SIEG, ou o mês anterior fechado com falta. */
    static Reason siegPending(SiegFacts facts, Clock clock) {
        int receivedMissing = missingThisMonth(facts.receivedCheckedAt(), facts.receivedTotalSieg(), facts.receivedImported(), clock);
        int issuedMissing = missingThisMonth(facts.issuedCheckedAt(), facts.issuedTotalSieg(), facts.issuedImported(), clock);
        if (receivedMissing > 0 && issuedMissing > 0) {
            return new Reason("capture.reason.missing.both", receivedMissing, issuedMissing);
        }
        if (receivedMissing > 0) {
            return new Reason("capture.reason.missing.received", receivedMissing);
        }
        if (issuedMissing > 0) {
            return new Reason("capture.reason.missing.issued", issuedMissing);
        }
        String previous = YearMonth.from(clock.today()).minusMonths(1).toString();
        int prevMissing = missingPrevious(previous, facts.receivedPrevMonth(), facts.receivedPrevTotalSieg(), facts.receivedPrevImported())
                + missingPrevious(previous, facts.issuedPrevMonth(), facts.issuedPrevTotalSieg(), facts.issuedPrevImported());
        if (prevMissing > 0) {
            return new Reason("capture.reason.previous.month.missing", YearMonth.parse(previous), prevMissing);
        }
        return null;
    }

    /** total SIEG − importado, só quando a verificação do lado é do mês corrente; importado &gt; total não é pendência. */
    public static int missingThisMonth(LocalDateTime checkedAt, Integer totalSieg, Integer imported, Clock clock) {
        if (checkedAt == null || totalSieg == null || !YearMonth.from(checkedAt).equals(YearMonth.from(clock.today()))) {
            return 0;
        }
        int done = imported == null ? 0 : imported;
        return Math.max(0, totalSieg - done);
    }

    /** O mês anterior fechou com falta (CP-RN-22) - só o mês imediatamente anterior ao corrente, até a virada seguinte. */
    public static int missingPrevious(String previousMonth, String month, Integer totalSieg, Integer imported) {
        if (month == null || totalSieg == null || !previousMonth.equals(month.strip())) {
            return 0;
        }
        return Math.max(0, totalSieg - (imported == null ? 0 : imported));
    }

    // ------------------------------------------------------------------ SEFAZ and ADN (CP-RN-07)

    /** CTD-RN-02: the CT-e reason for "off" when {@code TAXIFY_SEFAZ_CTE_ENABLED=false}. */
    public static final String CTE_DISABLED = "capture.reason.cte.disabled";

    /**
     * CTD-RN-21: the CT-e channel of the SEFAZ - the rules of the other direct channels (CP-RN-07, CNC-RN-01 to 07),
     * with {@code FORA_DO_PLANO} "Captura de CT-e pela SEFAZ desligada" when the channel is off (CTD-RN-02). The blocked
     * firm comes first.
     */
    public static Verdict cte(DirectFacts facts, boolean enabled, Clock clock) {
        if (facts.firmAllowed() && !enabled) {
            return Verdict.of(CaptureSituation.FORA_DO_PLANO, new Reason(CTE_DISABLED));
        }
        return direct(facts, clock);
    }

    /** The SEFAZ distributions (NF-e and CT-e) ask with the company's UF (cUFAutor). */
    private static boolean sefazChannel(CaptureChannel channel) {
        return channel == CaptureChannel.SEFAZ || channel == CaptureChannel.SEFAZ_CTE;
    }

    public static Verdict direct(DirectFacts facts, Clock clock) {
        if (!facts.firmAllowed()) {
            return Verdict.of(CaptureSituation.BLOQUEADA, new Reason("capture.reason.blocked"));
        }
        String channel = facts.channel().name().toLowerCase(Locale.ROOT);
        if (!facts.planHasService()) {
            return Verdict.of(CaptureSituation.FORA_DO_PLANO, new Reason(facts.hasSubscription()
                    ? "capture.reason." + channel + ".not.in.plan" : "capture.reason.no.subscription"));
        }
        if (sefazChannel(facts.channel()) && !facts.ufMissing() && !facts.ufCovered()) {
            return Verdict.of(CaptureSituation.FORA_DO_PLANO, new Reason("capture.reason.sefaz.uf.not.covered"));
        }
        if (facts.cnpjMissing()) {
            // only an individual (CPF) is "not applicable"; no document or a malformed one is a registration to complete
            return facts.individual() ? Verdict.of(CaptureSituation.NOT_APPLICABLE, new Reason(CNPJ_REQUIRED))
                    : Verdict.of(CaptureSituation.INCOMPLETE_REGISTRATION, new Reason(CNPJ_MISSING));
        }
        if (sefazChannel(facts.channel()) && facts.ufMissing()) {
            return Verdict.of(CaptureSituation.INCOMPLETE_REGISTRATION, new Reason(UF_MISSING));
        }
        if (!facts.certificatePresent()) {
            // CNC-RN-02: a pending configuration, not a failure - no failure code, no failure message
            return Verdict.of(CaptureSituation.NOT_CONFIGURED, new Reason(CERTIFICATE_MISSING));
        }
        if (facts.certificateValidUntil() != null && facts.certificateValidUntil().isBefore(clock.today())) {
            // the date comes from company_certificates, never from the capture's text
            return failure(CaptureFailureCode.CERT_EXPIRED, facts.certificateValidUntil());
        }
        if ("ERRO".equals(facts.lastStatus())) {
            StageFacts stage = facts.stage();
            if (stage == null || !stage.failure() || stage.failureCode() == null) {
                // ERRO recorded before the panel existed: never last_detail (CP-RN-07)
                return failure(CaptureFailureCode.LEGACY_ERROR, null);
            }
            if (certificateReceived(facts, clock)) {
                return Verdict.of(CaptureSituation.NUNCA_TENTADA, new Reason(CERTIFICATE_RECEIVED));
            }
            return new Verdict(CaptureSituation.COM_ERRO, failureReason(stage, facts.certificateValidUntil()), stage.failureCode());
        }
        if (!facts.controlRow() || facts.lastRunAt() == null) {
            return Verdict.of(CaptureSituation.NUNCA_TENTADA, new Reason("capture.reason.direct.never"));
        }
        Duration age = Duration.between(facts.lastRunAt(), clock.now());
        if (age.compareTo(Duration.ofHours(clock.directFreshHours())) > 0) {
            return Verdict.of(CaptureSituation.ATRASADA, new Reason("capture.reason.direct.late", age.toHours()));
        }
        return Verdict.of(CaptureSituation.EM_DIA, null);
    }

    /**
     * CNC-RN-05: the stage is still open with CERT_MISSING or CERT_EXPIRED, but a certificate valid strictly after today
     * (or without a date) is there now - the failure is old until the next run records the new result. Strictly after:
     * on the day it ends the panel compares dates and the routine compares date and time, so they could disagree.
     */
    static boolean certificateReceived(DirectFacts facts, Clock clock) {
        StageFacts stage = facts.stage();
        return facts.certificatePresent() && stage != null && stage.failure() && CERTIFICATE_FAILURES.contains(stage.failureCode())
                && (facts.certificateValidUntil() == null || facts.certificateValidUntil().isAfter(clock.today()));
    }

    /**
     * CNC-RN-06: the channel's open stage failure is not the company's last failure when the channel is not configured or
     * when a certificate arrived after it (CNC-RN-05). The stage list of the detail still shows it as history.
     */
    public static boolean hidesOpenStageFailure(Verdict channel) {
        return channel != null && (channel.situation() == CaptureSituation.NOT_CONFIGURED
                || channel.situation() == CaptureSituation.NOT_APPLICABLE
                || channel.situation() == CaptureSituation.INCOMPLETE_REGISTRATION
                || (channel.reason() != null && CERTIFICATE_RECEIVED.equals(channel.reason().key())));
    }

    private static Verdict failure(CaptureFailureCode code, Object arg) {
        return new Verdict(CaptureSituation.COM_ERRO, arg == null ? new Reason(code.messageKey()) : new Reason(code.messageKey(), arg), code);
    }

    /** O certificado vence nos próximos {@code days} dias (aviso - não muda a situação). */
    public static boolean expiresSoon(LocalDate validUntil, LocalDate today, int days) {
        return validUntil != null && !validUntil.isBefore(today) && !validUntil.isAfter(today.plusDays(days));
    }

    // ------------------------------------------------------------------ the company (CP-RN-08)

    /**
     * BLOQUEADA com o escritório bloqueado; senão a pior situação entre os canais com direito e configurados: COM_ERRO
     * &gt; NUNCA_TENTADA &gt; ATRASADA &gt; PENDENTE &gt; EM_DIA. Empate: a ordem dos canais (SIEG, SEFAZ, ADN, SEFAZ_CTE -
     * o CT-e entra na situação geral, CTD-RN-21). NOT_CONFIGURED fica de fora, como
     * FORA_DO_PLANO (CNC-RN-04). Sem nenhum canal sobrando: NOT_CONFIGURED se algum canal está sem certificado; senão
     * NOT_APPLICABLE se algum canal do plano não se aplica (pessoa física); senão FORA_DO_PLANO.
     */
    public static Verdict company(boolean firmAllowed, Verdict... channels) {
        if (!firmAllowed) {
            return Verdict.of(CaptureSituation.BLOQUEADA, new Reason("capture.reason.blocked"));
        }
        Verdict worst = null;
        Verdict notApplicable = null;
        boolean notConfigured = false;
        for (Verdict verdict : channels) {
            if (verdict.situation() == CaptureSituation.NOT_CONFIGURED) {
                notConfigured = true;
                continue;
            }
            if (verdict.situation() == CaptureSituation.NOT_APPLICABLE) {
                notApplicable = notApplicable == null ? verdict : notApplicable;
                continue;
            }
            if (verdict.situation() == CaptureSituation.FORA_DO_PLANO || verdict.situation() == CaptureSituation.BLOQUEADA) {
                continue;
            }
            if (worst == null || verdict.situation().severity() > worst.situation().severity()) {
                worst = verdict;
            }
        }
        if (worst == null) {
            if (notConfigured) {
                return Verdict.of(CaptureSituation.NOT_CONFIGURED, new Reason(NO_CHANNEL_CONFIGURED));
            }
            // pessoa física sem SIEG no plano: os canais do plano não se aplicam a ela, não é "fora do plano"
            return notApplicable != null ? notApplicable
                    : Verdict.of(CaptureSituation.FORA_DO_PLANO, new Reason("capture.reason.no.channel"));
        }
        return worst;
    }

    // ------------------------------------------------------------------ stages

    /** "O SIEG pediu para esperar em {0}. Nova tentativa por volta de {1}." (sem a hora: "na próxima volta da fila"). */
    static Reason transientReason(StageFacts stage, LocalDateTime nextAttemptAt) {
        String key = TRANSIENT_REASON + stage.failureCode().name();
        LocalDateTime failedAt = stage.lastFailureAt() != null ? stage.lastFailureAt() : stage.outcomeAt();
        return nextAttemptAt == null ? new Reason(key + ".notime", failedAt) : new Reason(key, failedAt, nextAttemptAt);
    }

    /** A etapa com falha (último resultado FAILURE) mais recente do canal; null = nenhuma. */
    public static StageFacts mostRecentFailure(Map<CaptureStage, StageFacts> stages, CaptureChannel channel) {
        return mostRecentFailure(stages, channel, stage -> true);
    }

    /** A etapa com falha mais recente do canal entre as que passam em {@code which}; null = nenhuma. */
    public static StageFacts mostRecentFailure(Map<CaptureStage, StageFacts> stages, CaptureChannel channel,
                                               Predicate<StageFacts> which) {
        if (stages == null) {
            return null;
        }
        return stages.values().stream()
                .filter(Objects::nonNull)
                .filter(stage -> stage.stage().channel() == channel && stage.failure())
                .filter(which)
                .max(Comparator.comparing(StageFacts::outcomeAt, Comparator.nullsFirst(Comparator.naturalOrder())))
                .orElse(null);
    }

    /** A última falha da empresa, de qualquer etapa (resolvida ou não): a de last_failure_at mais recente. */
    public static StageFacts lastFailure(Map<CaptureStage, StageFacts> stages) {
        if (stages == null) {
            return null;
        }
        Stream<StageFacts> withFailure = stages.values().stream().filter(Objects::nonNull).filter(stage -> stage.lastFailureAt() != null);
        List<StageFacts> unresolved = new ArrayList<>();
        List<StageFacts> all = new ArrayList<>();
        withFailure.forEach(stage -> {
            all.add(stage);
            if (stage.failure()) {
                unresolved.add(stage);
            }
        });
        Comparator<StageFacts> byTime = Comparator.comparing(StageFacts::lastFailureAt);
        // an open failure first - it is what the screen has to show; then the most recent resolved one
        return unresolved.stream().max(byTime).orElseGet(() -> all.stream().max(byTime).orElse(null));
    }

    /** Os códigos cuja mensagem leva o status HTTP / cStat ({0}). */
    static final Set<CaptureFailureCode> WITH_STATUS = EnumSet.of(CaptureFailureCode.SIEG_AUTH,
            CaptureFailureCode.SIEG_REJECTED, CaptureFailureCode.SIEG_UNAVAILABLE, CaptureFailureCode.SEFAZ_REJECTED,
            CaptureFailureCode.ADN_REJECTED);

    /**
     * A mensagem do código (CP-RN-11), a mesma em todo lugar (motivo, canal, última falha, etapas): o status entra nos
     * códigos que o usam e a validade do certificado (de company_certificates) no CERT_EXPIRED. Sem o valor - status
     * não informado, certificado sem data - sai a variante sem ele ({@code .nostatus} / {@code .nodate}), nunca "()".
     */
    public static Reason failureReason(StageFacts stage, LocalDate certificateValidUntil) {
        CaptureFailureCode code = stage.failureCode() == null ? CaptureFailureCode.INTERNAL_ERROR : stage.failureCode();
        if (code == CaptureFailureCode.CERT_EXPIRED) {
            return certificateValidUntil == null ? new Reason(code.messageKey() + ".nodate")
                    : new Reason(code.messageKey(), certificateValidUntil);
        }
        if (WITH_STATUS.contains(code)) {
            return stage.providerStatus() == null ? new Reason(code.messageKey() + ".nostatus")
                    : new Reason(code.messageKey(), stage.providerStatus());
        }
        return new Reason(code.messageKey());
    }

    public static Map<CaptureStage, StageFacts> index(List<StageFacts> stages) {
        Map<CaptureStage, StageFacts> map = new EnumMap<>(CaptureStage.class);
        for (StageFacts stage : stages) {
            map.put(stage.stage(), stage);
        }
        return map;
    }

    // ------------------------------------------------------------------ "tipo" filter (CP-RN-13)

    /** NF-e recebidas ou emitidas: a etapa do lado com falha, ou o lado pendente ou atrasado. */
    public static boolean sideNeedsAttention(SiegFacts facts, boolean issued, Clock clock) {
        return sideNeedsAttention(facts, issued, clock, null);
    }

    /** ATR-RN-07: the same by basis - the NSU problem and the ceiling with the NSU, the queue's limit with the period. */
    public static boolean sideNeedsAttention(SiegFacts facts, boolean issued, Clock clock, CaptureBasis basis) {
        if (!facts.firmAllowed() || !facts.entitled()) {
            return false;
        }
        StageFacts stage = facts.stages() == null ? null : facts.stages().get(CaptureStage.siegSide(issued));
        if (stage != null && stage.failure() || nsuBasisProblem(basis)) {
            return true;
        }
        LocalDateTime checkedAt = issued ? facts.issuedCheckedAt() : facts.receivedCheckedAt();
        Duration limit = limit(basis, clock);
        if (limit != null && (checkedAt == null || Duration.between(checkedAt, clock.now()).compareTo(limit) > 0)) {
            return true;
        }
        return issued ? missingThisMonth(checkedAt, facts.issuedTotalSieg(), facts.issuedImported(), clock) > 0
                : missingThisMonth(checkedAt, facts.receivedTotalSieg(), facts.receivedImported(), clock) > 0;
    }

    /** Eventos: as duas etapas de eventos - com falha, ou sem varredura desde antes de ontem. */
    public static boolean eventsNeedAttention(SiegFacts facts, Clock clock) {
        return eventsNeedAttention(facts, clock, null);
    }

    /** ATR-RN-07: with the NSU basis there is no sweep to wait for; the NSU problem counts instead. */
    public static boolean eventsNeedAttention(SiegFacts facts, Clock clock, CaptureBasis basis) {
        if (!facts.firmAllowed() || !facts.entitled()) {
            return false;
        }
        return stageFailed(facts, CaptureStage.SIEG_EVENTS_RECEIVED) || stageFailed(facts, CaptureStage.SIEG_EVENTS_ISSUED)
                || nsuBasisProblem(basis)
                || sweepApplies(basis) && (stale(facts.receivedEventsOn(), clock) || stale(facts.issuedEventsOn(), clock));
    }

    /** NFS-e: a etapa SIEG_NFSE (falha ou sem varredura) ou o canal ADN pendente, atrasado ou com erro. */
    public static boolean serviceInvoicesNeedAttention(SiegFacts facts, Verdict adn, Clock clock) {
        return serviceInvoicesNeedAttention(facts, adn, clock, null);
    }

    public static boolean serviceInvoicesNeedAttention(SiegFacts facts, Verdict adn, Clock clock, CaptureBasis basis) {
        boolean sieg = facts.firmAllowed() && facts.entitled()
                && (stageFailed(facts, CaptureStage.SIEG_NFSE) || nsuBasisProblem(basis)
                || sweepApplies(basis) && stale(facts.serviceInvoicesOn(), clock));
        return sieg || (adn != null && adn.situation().needsAttention());
    }

    private static boolean nsuBasisProblem(CaptureBasis basis) {
        return basis != null && basis.hasNsuProblem();
    }

    /** The sweep of events and NFS-e only matters outside the NSU basis (ATR-RN-07). */
    private static boolean sweepApplies(CaptureBasis basis) {
        return basis == null || !basis.isNsu();
    }

    private static boolean stageFailed(SiegFacts facts, CaptureStage stage) {
        StageFacts found = facts.stages() == null ? null : facts.stages().get(stage);
        return found != null && found.failure();
    }

    private static boolean stale(LocalDate day, Clock clock) {
        return day == null || day.isBefore(clock.today().minusDays(1));
    }
}
