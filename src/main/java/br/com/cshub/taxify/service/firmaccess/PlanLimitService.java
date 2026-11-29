package br.com.cshub.taxify.service.firmaccess;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.config.SaasProperties;
import br.com.cshub.taxify.domain.firmaccess.FirmSubscription;
import br.com.cshub.taxify.dto.firmaccess.FirmAccessLimitsDTO;
import br.com.cshub.taxify.enumerated.BlockedReason;
import br.com.cshub.taxify.enumerated.FirmSubscriptionStatus;
import br.com.cshub.taxify.enumerated.PlanLimitSource;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.FirmPlanAssignmentRepository;
import br.com.cshub.taxify.repository.FirmSubscriptionRepository;
import br.com.cshub.taxify.repository.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.HandlerMapping;

import java.sql.Date;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The company and user limits of a firm (F1-RN-10a, VP-RN-09), decided at each check:
 * <ul>
 *   <li>the exempt firm: none;</li>
 *   <li>TRIAL: {@code TAXIFY_TRIAL_MAX_COMPANIES} / {@code _USERS} (the ADMIN counts) - {@code limitSource = TRIAL};</li>
 *   <li>ACTIVE or PAST_DUE with a current plan assignment: its {@code max_companies} / {@code max_users} (null =
 *       unlimited) - {@code limitSource = PLAN}. Refused only with {@code TAXIFY_PLAN_LIMITS_ENFORCED}; off, the write
 *       goes through and the log has {@code plan.limit.would.block};</li>
 *   <li>ACTIVE or PAST_DUE without an assignment (legacy): none, as before.</li>
 * </ul>
 * <ul>
 *   <li>Company in use: not deleted and {@code active} null or true - an inactive one takes no slot. Each full CNPJ is a
 *       company: head office and branches count apart.</li>
 *   <li>User in use: not deleted, of any kind.</li>
 *   <li>Concurrency: the check runs in the writing transaction, after locking the firm's row
 *       ({@code SELECT ... FOR UPDATE}); the situation and the current assignment are read again under the lock and the
 *       counts are locking reads, which see what another transaction just wrote. A plan change locks the same row, so
 *       both are serialized. Lock wait above 5 s: 409 {@code error.plan.limit.busy}.</li>
 * </ul>
 */
@Service
public class PlanLimitService {

    public static final String TRIAL_PLAN_NAME = "Teste grátis";
    /** Espera máxima pela trava do escritório - estourou, 409 error.plan.limit.busy. */
    static final int LOCK_WAIT_SECONDS = 5;
    private static final Logger log = LoggerFactory.getLogger(PlanLimitService.class);

    public enum Kind { COMPANY, USER }

    /** The limits that apply to a firm now; a null max = unlimited for that kind. */
    record Limits(PlanLimitSource source, Integer maxCompanies, Integer maxUsers, String planName) {

        Integer of(Kind kind) {
            return kind == Kind.COMPANY ? maxCompanies : maxUsers;
        }
    }

    /** The outcome of a check that found a limit for the kind. */
    record Decision(boolean allowed, Limits limits, int limit, long inUse) {
    }

    private final AccountingFirmRepository firmRepository;
    private final CompanyRepository companyRepository;
    private final UserRepository userRepository;
    private final FirmSubscriptionRepository subscriptionRepository;
    private final FirmPlanAssignmentRepository assignmentRepository;
    private final FirmAccessService firmAccessService;
    private final SaasProperties properties;
    private final MessageService messageService;
    private final TransactionTemplate transaction;

    public PlanLimitService(AccountingFirmRepository firmRepository, CompanyRepository companyRepository,
                            UserRepository userRepository, FirmSubscriptionRepository subscriptionRepository,
                            FirmPlanAssignmentRepository assignmentRepository, FirmAccessService firmAccessService,
                            SaasProperties properties, MessageService messageService,
                            PlatformTransactionManager transactionManager) {
        this.firmRepository = firmRepository;
        this.companyRepository = companyRepository;
        this.userRepository = userRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.assignmentRepository = assignmentRepository;
        this.firmAccessService = firmAccessService;
        this.properties = properties;
        this.messageService = messageService;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /** TAXIFY_PLAN_LIMITS_ENFORCED (VP-RN-09): the plan's limits refuse, or only warn. */
    public boolean planLimitsEnforced() {
        return properties.isPlanLimitsEnforced();
    }

    /** The firm is subject to a company limit now (the trial's, or its plan's MAX_COMPANIES). */
    public boolean isLimited(UUID firmId) {
        if (firmId == null) {
            return false;
        }
        return limitsOf(firmAccessService.accessOf(firmId), () -> currentPlanLimits(firmId))
                .map(limits -> limits.maxCompanies() != null)
                .orElse(false);
    }

    /**
     * Antes de criar ou reativar uma empresa (POST /companies, PUT que reativa): 409 {@code error.plan.limit.companies}
     * sem vaga. Precisa rodar dentro da transação que grava a empresa - a trava vale até o commit.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void assertCompanySlot(UUID firmId) {
        assertSlot(firmId, Kind.COMPANY);
    }

    /** Antes de criar um usuário (POST /users): 409 {@code error.plan.limit.users} sem vaga. Dentro da transação que grava. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void assertUserSlot(UUID firmId) {
        assertSlot(firmId, Kind.USER);
    }

    /**
     * Para a importação da Acessórias: cria (ou reativa) uma empresa só se houver vaga, numa transação própria com a
     * trava do escritório - por empresa, nunca pelo job inteiro. Vazio = sem vaga (a empresa entra em
     * {@code skippedByLimit}). Sem limite, só executa.
     */
    public <T> Optional<T> withCompanySlot(UUID firmId, Supplier<T> write) {
        return transaction.execute(status -> {
            Decision decision = check(firmId, Kind.COMPANY, "acessorias-import");
            if (decision != null && !decision.allowed()) {
                return Optional.<T>empty();
            }
            return Optional.ofNullable(write.get());
        });
    }

    private void assertSlot(UUID firmId, Kind kind) {
        Decision decision = check(firmId, kind, currentPath());
        if (decision == null || decision.allowed()) {
            return;
        }
        Limits limits = decision.limits();
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("kind", kind.name());
        extras.put("limit", decision.limit());
        extras.put("inUse", decision.inUse());
        extras.put("planName", limits.planName());
        extras.put("limitSource", limits.source().name());
        String code = kind == Kind.COMPANY ? "error.plan.limit.companies" : "error.plan.limit.users";
        String message = limits.source() == PlanLimitSource.TRIAL
                ? messageService.getMessage(code, String.valueOf(decision.limit()), String.valueOf(decision.inUse()))
                : messageService.getMessage(code + ".plan", limits.planName(), String.valueOf(decision.limit()),
                String.valueOf(decision.inUse()));
        throw new ConflictException(code, message, extras);
    }

    /**
     * Locks the firm and checks the slot; null when no limit applies to the kind. With the limit reached it logs
     * {@code plan.limit.blocked} (or {@code plan.limit.would.block} with the plan limits off) - ids and counts only.
     */
    private Decision check(UUID firmId, Kind kind, String path) {
        if (firmId == null) {
            return null;
        }
        // no limit now (exempt, ACTIVE without a plan, a plan without this limit): no lock at all
        Optional<Limits> before = limitsOf(firmAccessService.accessOf(firmId), () -> currentPlanLimits(firmId));
        if (before.isEmpty() || before.get().of(kind) == null) {
            return null;
        }
        // wait at most LOCK_WAIT_SECONDS for the firm's lock (MySQL's default is 50 s), then the session's value is restored
        Integer previousWait = firmRepository.findLockWaitTimeout();
        firmRepository.setLockWaitTimeout(LOCK_WAIT_SECONDS);
        try {
            firmRepository.lock(firmId);
            // decided again under the lock: a release, conversion or plan change committed meanwhile wins
            Optional<Limits> locked = limitsOf(lockedAccess(firmId), () -> lockedPlanLimits(firmId));
            if (locked.isEmpty() || locked.get().of(kind) == null) {
                return null;
            }
            Limits limits = locked.get();
            int limit = limits.of(kind);
            long inUse = countInUse(firmId, kind);
            if (inUse < limit) {
                return new Decision(true, limits, limit, inUse);
            }
            if (limits.source() == PlanLimitSource.PLAN && !properties.isPlanLimitsEnforced()) {
                log.info("plan.limit.would.block firm={} kind={} limit={} inUse={}", firmId, kind, limit, inUse);
                return new Decision(true, limits, limit, inUse);
            }
            log.info("plan.limit.blocked firm={} kind={} limit={} inUse={} path={} source={}", firmId, kind, limit, inUse,
                    path, limits.source());
            return new Decision(false, limits, limit, inUse);
        } catch (PessimisticLockingFailureException | QueryTimeoutException e) {
            log.warn("plan.limit.busy firm={} kind={} path={}", firmId, kind, path);
            throw new ConflictException("error.plan.limit.busy", messageService.getMessage("error.plan.limit.busy"));
        } finally {
            firmRepository.setLockWaitTimeout(previousWait == null || previousWait < 1 ? 50 : previousWait);
        }
    }

    /**
     * VP-RN-09: which limits apply to a firm in this situation. The plan's row is read only for ACTIVE and PAST_DUE.
     *
     * @param planRow max_companies, max_users, plan name of the current assignment - empty without one
     */
    Optional<Limits> limitsOf(FirmAccess access, Supplier<Optional<Object[]>> planRow) {
        if (access == null || access.exempt()) {
            return Optional.empty();
        }
        if (access.trialLimited()) {
            return Optional.of(new Limits(PlanLimitSource.TRIAL, properties.getTrialMaxCompanies(),
                    properties.getTrialMaxUsers(), TRIAL_PLAN_NAME));
        }
        if (access.status() != FirmSubscriptionStatus.ACTIVE && access.status() != FirmSubscriptionStatus.PAST_DUE) {
            return Optional.empty();
        }
        return planRow.get().map(row -> new Limits(PlanLimitSource.PLAN, toInteger(row[0]), toInteger(row[1]), (String) row[2]));
    }

    private Optional<Object[]> currentPlanLimits(UUID firmId) {
        List<Object[]> rows = assignmentRepository.findCurrentLimits(firmId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    private Optional<Object[]> lockedPlanLimits(UUID firmId) {
        List<Object[]> rows = assignmentRepository.findCurrentLimitsLocking(firmId.toString());
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /** The firm's access read with the lock (FirmSubscriptionRepository#findAccessForUpdate); no row = SUSPENDED. */
    private FirmAccess lockedAccess(UUID firmId) {
        List<Object[]> rows = subscriptionRepository.findAccessForUpdate(firmId.toString());
        FirmSubscription subscription = null;
        if (!rows.isEmpty()) {
            Object[] row = rows.getFirst();
            subscription = new FirmSubscription();
            subscription.setAccountingFirmId(firmId);
            subscription.setStatus(FirmSubscriptionStatus.valueOf((String) row[0]));
            subscription.setTrialEndsOn(toDate(row[1]));
            subscription.setAccessUntil(toDate(row[2]));
            subscription.setBlockedSince(toDate(row[3]));
            subscription.setBlockedReason(row[4] == null ? null : BlockedReason.valueOf((String) row[4]));
        }
        return firmAccessService.evaluate(firmId, subscription);
    }

    private static LocalDate toDate(Object value) {
        if (value instanceof Date date) {
            return date.toLocalDate();
        }
        return (LocalDate) value;
    }

    private static Integer toInteger(Object value) {
        return value == null ? null : ((Number) value).intValue();
    }

    /**
     * Uso × limite para a tela (sem trava): o do teste ou o do plano vinculado; nulo quando o escritório não tem limite
     * (isento, ACTIVE sem plano, plano sem limite de empresas nem de usuários, bloqueado).
     */
    public FirmAccessLimitsDTO limitsFor(FirmAccess access) {
        if (access == null) {
            return null;
        }
        Optional<Limits> found = limitsOf(access, () -> currentPlanLimits(access.firmId()));
        if (found.isEmpty() || (found.get().maxCompanies() == null && found.get().maxUsers() == null)) {
            return null;
        }
        Limits limits = found.get();
        long companies = companyRepository.countInUseByFirm(access.firmId());
        long users = userRepository.countByAccountingFirm_IdAndDeletedIsFalse(access.firmId());
        boolean enforced = limits.source() == PlanLimitSource.TRIAL || properties.isPlanLimitsEnforced();
        return new FirmAccessLimitsDTO(limits.planName(), limits.maxCompanies(), companies, limits.maxUsers(), users,
                limits.source(), enforced);
    }

    /** Contagem com trava compartilhada: enxerga o que acabou de ser gravado por outra transação (F1-RN-10a). */
    long countInUse(UUID firmId, Kind kind) {
        Long count = kind == Kind.COMPANY
                ? companyRepository.countInUseLocking(firmId.toString())
                : userRepository.countInUseLocking(firmId.toString());
        return count == null ? 0 : count;
    }

    private static String currentPath() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            return request.getMethod() + " " + (pattern == null ? "?" : pattern);
        }
        return "system";
    }
}
