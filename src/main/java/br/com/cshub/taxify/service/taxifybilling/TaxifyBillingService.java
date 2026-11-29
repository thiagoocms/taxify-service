package br.com.cshub.taxify.service.taxifybilling;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.DuplicateKeys;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.config.SaasProperties;
import br.com.cshub.taxify.config.TaxifyBillingProperties;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.platformplan.FirmPlanAssignment;
import br.com.cshub.taxify.domain.platformplan.PlanQuote;
import br.com.cshub.taxify.domain.platformplan.PlanQuoteCalculator;
import br.com.cshub.taxify.domain.platformplan.PlanVersionTerms.Tier;
import br.com.cshub.taxify.dto.platformplan.FirmPlanDTO;
import br.com.cshub.taxify.dto.platformplan.PlanLimitsDTO;
import br.com.cshub.taxify.mapper.PlanAssignmentMapper;
import br.com.cshub.taxify.service.platformplan.PlatformFirmPlanService;
import br.com.cshub.taxify.domain.taxifybilling.BillingContactRequest;
import br.com.cshub.taxify.domain.taxifybilling.BillingContactRequest.Choice;
import br.com.cshub.taxify.domain.taxifybilling.BillingDataMasks;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.taxifybilling.ContactRequestDTO;
import br.com.cshub.taxify.dto.taxifybilling.PlanShowcaseDTO;
import br.com.cshub.taxify.dto.taxifybilling.TaxifyBillingDTO;
import br.com.cshub.taxify.enumerated.FirmSubscriptionStatus;
import br.com.cshub.taxify.enumerated.PlanCycle;
import br.com.cshub.taxify.enumerated.UserProfileEnum;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ForbiddenException;
import br.com.cshub.taxify.integration.mail.MailSender;
import br.com.cshub.taxify.mapper.PlatformPlanMapper;
import br.com.cshub.taxify.repository.AccountingFirmRepository;
import br.com.cshub.taxify.repository.BillingContactRequestRepository;
import br.com.cshub.taxify.service.firmaccess.FirmAccess;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import br.com.cshub.taxify.service.firmaccess.FirmEventService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The firm's side of contracting the Taxify (spec 2026-11-29, delivery 1, CC-RN-02 to CC-RN-04): the situation, the
 * showcase and the contracting request. Always the logged-in user's own firm - an id of another firm never enters
 * here. No gateway is called and no payment data is asked for or received: delivery 1 charges nothing.
 */
@Service
public class TaxifyBillingService {

    private static final Logger log = LoggerFactory.getLogger(TaxifyBillingService.class);
    private static final String ACCESS_DENIED = "error.access.denied";
    static final String ADMIN_ONLY = "error.billing.admin.only";
    static final String FIRM_SUSPENDED = "error.billing.firm.suspended";
    static final String FIRM_EXEMPT = "error.billing.firm.exempt";
    private static final int ACTOR_MAX = 50;

    private final CurrentUserService currentUserService;
    private final PlanShowcaseService showcaseService;
    private final FirmAccessService accessService;
    private final AccountingFirmRepository firmRepository;
    private final BillingContactRequestRepository requestRepository;
    private final ContactRequestWriter writer;
    private final MailSender mailSender;
    private final TaxifyBillingProperties properties;
    private final SaasProperties saasProperties;
    private final MessageService messageService;
    private final Clock clock;
    private final PlatformFirmPlanService planService;
    private final PlanAssignmentMapper assignmentMapper;

    public TaxifyBillingService(CurrentUserService currentUserService, PlanShowcaseService showcaseService,
                                FirmAccessService accessService, AccountingFirmRepository firmRepository,
                                BillingContactRequestRepository requestRepository, ContactRequestWriter writer,
                                MailSender mailSender, TaxifyBillingProperties properties, SaasProperties saasProperties,
                                MessageService messageService, Clock clock, PlatformFirmPlanService planService,
                                PlanAssignmentMapper assignmentMapper) {
        this.planService = planService;
        this.assignmentMapper = assignmentMapper;
        this.currentUserService = currentUserService;
        this.showcaseService = showcaseService;
        this.accessService = accessService;
        this.firmRepository = firmRepository;
        this.requestRepository = requestRepository;
        this.writer = writer;
        this.mailSender = mailSender;
        this.properties = properties;
        this.saasProperties = saasProperties;
        this.messageService = messageService;
        this.clock = clock;
        if (blank(properties.getPlatformSalesEmail())) {
            log.warn("billing.sales.email.missing - TAXIFY_PLATFORM_SALES_EMAIL is empty: contracting requests only in the console");
        }
        if (properties.isCheckoutEnabled()) {
            log.warn("billing.checkout.unavailable - TAXIFY_BILLING_CHECKOUT_ENABLED is on, but this version has no checkout:"
                    + " contracting requests only");
        }
    }

    /** {@code GET /billing-taxify}: every profile of the firm. */
    public TaxifyBillingDTO status() {
        User user = currentUser();
        UUID firmId = firmOf(user);
        FirmAccess access = accessService.accessOf(firmId);
        AccountingFirm firm = firmRepository.findFirstByIdAndDeletedIsFalse(firmId).orElseThrow(this::accessDenied);
        boolean admin = user.getProfile() == UserProfileEnum.ADMIN;
        TaxifyBillingDTO.OpenContactRequest open = requestRepository.findByOpenFirmId(firmId)
                .map(request -> new TaxifyBillingDTO.OpenContactRequest(request.getId(), request.getPlanId(), request.getCycle(),
                        PlatformPlanMapper.recife(request.getRequestedAt())))
                .orElse(null);
        return new TaxifyBillingDTO(access.status(), access.readOnly(), access.reason(), admin, properties.isCheckoutActive(),
                properties.offeredMethods(), null, open, billingData(firm), admin && contractable(access),
                currentPlan(firmId, admin));
    }

    /**
     * VP-RN-15: the firm's own plan (never another firm's: only the logged-in user's firm reaches here). Amounts and
     * memory only for the ADMIN (P-VP-07); the internal note never.
     */
    private TaxifyBillingDTO.CurrentPlan currentPlan(UUID firmId, boolean admin) {
        PlatformFirmPlanService.PlanState state = planService.state(firmId);
        FirmPlanAssignment current = state.current();
        if (current == null) {
            return null;
        }
        Tier mismatch = state.mismatch();
        FirmPlanDTO.TierMismatch tierMismatch = mismatch == null ? null : new FirmPlanDTO.TierMismatch(mismatch.fromCompanies(),
                mismatch.toCompanies(), admin ? mismatch.monthlyAmount().setScale(PlanQuoteCalculator.MONEY_SCALE,
                PlanQuoteCalculator.ROUNDING) : null);
        return new TaxifyBillingDTO.CurrentPlan(state.currentPlanName(), current.getVersionNumber(), current.getPriceStatus(),
                current.getCycle(), current.getStartsOn(), PlanAssignmentMapper.range(current.getTierFrom(), current.getTierTo()),
                new PlanLimitsDTO(current.getMaxCompanies(), current.getMaxUsers()),
                new FirmPlanDTO.Usage(state.companiesInUse(), state.usersInUse()),
                new FirmPlanDTO.OverLimit(state.companiesOver(), state.usersOver()), tierMismatch,
                assignmentMapper.modules(current),
                admin ? current.getCycleAmount() : null, admin ? current.getMonthlyAmount() : null,
                admin ? PlatformFirmPlanService.monthlyEquivalent(current) : null,
                admin ? current.memoryLines() : null, saasProperties.isPlanLimitsEnforced());
    }

    /** {@code GET /billing-taxify/plans} (CC-RN-03): every profile sees the same showcase. */
    public PlanShowcaseDTO plans(Integer companies) {
        return showcaseService.forFirm(firmOf(currentUser()), companies);
    }

    /**
     * {@code POST /billing-taxify/contact-request} (CC-RN-04): ADMIN only (403 {@code error.billing.admin.only}); a
     * SUSPENDED firm is 409 {@code error.billing.firm.suspended} and the CS Hub's own firm 409
     * {@code error.billing.firm.exempt}. One open request per firm: asking again updates it ({@code alreadyOpen=true})
     * and sends no e-mail. The e-mail to the CS Hub leaves after the commit and its failure never undoes the request.
     */
    public ContactRequestDTO.Response contactRequest(ContactRequestDTO.Request body) {
        User user = currentUser();
        if (user.getProfile() != UserProfileEnum.ADMIN) {
            throw new ForbiddenException(ADMIN_ONLY, messageService.getMessage(ADMIN_ONLY));
        }
        UUID firmId = firmOf(user);
        FirmAccess access = accessService.accessOf(firmId);
        if (access.exempt()) {
            throw new ConflictException(FIRM_EXEMPT, messageService.getMessage(FIRM_EXEMPT));
        }
        if (access.status() == FirmSubscriptionStatus.SUSPENDED) {
            throw new ConflictException(FIRM_SUSPENDED, messageService.getMessage(FIRM_SUSPENDED));
        }
        ContactRequestDTO.Request request = body == null ? new ContactRequestDTO.Request(null, null) : body;
        PlanShowcaseService.Offer offer = request.planId() == null ? null : showcaseService.offerFor(firmId, request.planId());
        Choice choice = choiceOf(firmId, offer, request.cycle());
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        String actor = actor(user);
        ContactRequestWriter.Opened opened;
        try {
            opened = writer.open(firmId, user.getId(), choice, access.status(), now, actor);
        } catch (DataIntegrityViolationException e) {
            if (!DuplicateKeys.isDuplicateKey(e)) {
                throw e;
            }
            // the other instance opened it at the same moment, without the lock: now it is found and updated
            opened = writer.open(firmId, user.getId(), choice, access.status(), now, actor);
        }
        BillingContactRequest saved = opened.request();
        if (opened.created()) {
            log.info("billing.contact.requested firm={} plan={}", firmId, choice.planId());
            notifySales(saved, offer, firmId);
        } else {
            log.info("billing.contact.updated firm={} plan={}", firmId, choice.planId());
        }
        return new ContactRequestDTO.Response(saved.getId(), PlatformPlanMapper.recife(saved.getRequestedAt()), !opened.created());
    }

    /** The plan, its published version, the cycle (MONTHLY by default) and the amount shown for the usage now. */
    private Choice choiceOf(UUID firmId, PlanShowcaseService.Offer offer, PlanCycle requestedCycle) {
        if (offer == null) {
            return Choice.NONE;
        }
        PlanCycle cycle = requestedCycle == null ? PlanCycle.MONTHLY : requestedCycle;
        if (cycle == PlanCycle.ANNUAL && !offer.version().terms().annualEnabled()) {
            throw showcaseService.unavailable();
        }
        long companies = showcaseService.usageOf(firmId, null).companiesInUse();
        PlanQuote quote = showcaseService.quote(offer, companies).orElse(null);
        return new Choice(offer.plan().getId(), offer.version().getId(), cycle,
                quote == null ? null : quote.amountFor(cycle == PlanCycle.ANNUAL));
    }

    /** CC-RN-04: the e-mail to TAXIFY_PLATFORM_SALES_EMAIL - only the firm's and plan's names; the log only ids. */
    private void notifySales(BillingContactRequest request, PlanShowcaseService.Offer offer, UUID firmId) {
        String to = properties.getPlatformSalesEmail();
        if (blank(to)) {
            return;
        }
        try {
            String firmName = firmRepository.findFirstByIdAndDeletedIsFalse(firmId).map(AccountingFirm::getName).orElse("-");
            mailSender.send(BillingMailTemplates.contactRequest(to.strip(), firmName, offer == null ? null : offer.plan().getName(),
                    request.getCycle(), request.getFirmStatus(), saasProperties.getPublicUrl()));
        } catch (RuntimeException e) {
            log.warn("billing.contact.mail.failed firm={} request={} error={}", firmId, request.getId(), e.getClass().getSimpleName());
        }
    }

    private TaxifyBillingDTO.BillingData billingData(AccountingFirm firm) {
        List<String> missing = new ArrayList<>();
        if (blank(firm.getDocumentNumber())) {
            missing.add("documentNumber");
        }
        if (blank(firm.getBillingEmail())) {
            missing.add("billingEmail");
        }
        if (blank(firm.getContactPhone())) {
            missing.add("contactPhone");
        }
        return new TaxifyBillingDTO.BillingData(BillingDataMasks.cnpj(firm.getDocumentNumber()),
                blank(firm.getBillingEmail()) ? null : firm.getBillingEmail(), BillingDataMasks.phone(firm.getContactPhone()),
                List.copyOf(missing));
    }

    /** CC-RN-03: who may press the button - not the CS Hub's firm, not a manual suspension. */
    private static boolean contractable(FirmAccess access) {
        return !access.exempt() && access.status() != FirmSubscriptionStatus.SUSPENDED
                && access.status() != FirmSubscriptionStatus.PENDING_VERIFICATION;
    }

    User currentUser() {
        return currentUserService.getCurrentUser()
                .filter(user -> user.getAccountingFirm() != null)
                .orElseThrow(this::accessDenied);
    }

    private ForbiddenException accessDenied() {
        return new ForbiddenException(ACCESS_DENIED, messageService.getMessage(ACCESS_DENIED));
    }

    static UUID firmOf(User user) {
        return user.getAccountingFirm().getId();
    }

    private static String actor(User user) {
        String login = user.getLogin() == null ? FirmEventService.SYSTEM : user.getLogin();
        return login.length() > ACTOR_MAX ? login.substring(0, ACTOR_MAX) : login;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
