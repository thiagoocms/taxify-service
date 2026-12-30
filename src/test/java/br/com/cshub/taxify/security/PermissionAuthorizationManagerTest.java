package br.com.cshub.taxify.security;

import br.com.cshub.taxify.enumerated.Permission;
import br.com.cshub.taxify.rest.BillingResource;
import br.com.cshub.taxify.rest.CompanyResource;
import br.com.cshub.taxify.rest.FiscalXmlResource;
import br.com.cshub.taxify.rest.SubscriptionResource;
import br.com.cshub.taxify.rest.UserResource;
import br.com.cshub.taxify.security.PermissionAuthorizationManager.Requirement;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authorization.method.AuthorizationManagerBeforeMethodInterceptor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PermissionAuthorizationManagerTest {

    /**
     * Endpoints any logged-in user may call on purpose (the firm, the team list, integration
     * status...). Anything else without @RequiresPermission / @AdminOnly fails the guard test -
     * a new endpoint has to state its rule or be added here consciously.
     */
    private static final Set<String> OPEN_TO_LOGGED_IN_USERS = Set.of(
            "AuthResource#auth",
            "UserResource#getAll", "UserResource#getById", "UserResource#create",
            "UserCompanyResource#getAll", "UserCompanyResource#getById",
            "AccountingFirmResource#getAll", "AccountingFirmResource#getById",
            "FirmIntegrationResource#list",
            // the confirmed obligation catalog (FM-RN-16): any logged-in user, 404 while the month closing is off
            "ObligationTypeResource#list",
            // the accountant's e-CPF status - open to the firm's users on purpose (see its Javadoc)
            "FirmCertificateResource#status",
            // the logged-in user's own firm access situation (F1-RN-07) - every user sees the banners
            "FirmAccessResource#current",
            // the new acceptance of the terms (NSU-RN-38): every user sees whether the firm is held; only the ADMIN accepts
            "TermsAcceptanceResource#current",
            // public signup: anonymous on purpose, see SecurityConfig (F1-RN-01, F1-RN-03, F1-RN-11)
            "SignupResource#config", "SignupResource#signup", "SignupResource#verify", "SignupResource#resend",
            // "Esqueci a senha": anonymous on purpose, see SecurityConfig (SN-RN-01 a SN-RN-06, SN-RN-14)
            "PasswordResetResource#config", "PasswordResetResource#forgot", "PasswordResetResource#check",
            "PasswordResetResource#reset",
            // the logged-in user's own account: password change and e-mail notices (SN-RN-09, AV-RN-08) - any profile
            "MyAccountResource#changePassword", "MyAccountResource#notificationSettings",
            "MyAccountResource#updateNotificationSettings",
            // Reforma Tributária: the features on (CE-RN-15) and the IBS/CBS reference rates (AL-RN-06) - law text, any profile
            "ReformResource#features", "ReformResource#ibsCbsRates",
            // the session's feature map (ROM-RN-12): every profile, a blocked firm included - only key → boolean
            "FeatureResource#me",
            // the showcase of Taxify plans (CC-RN-03): every profile of the firm sees it, only the ADMIN contracts
            "TaxifyBillingResource#plans", "TaxifyBillingResource#status",
            // any profile reaches it; the service answers 403 error.billing.admin.only to all but the ADMIN (CA-05)
            "TaxifyBillingResource#contactRequest");

    /**
     * F1-RN-08 / CA1-10: every POST/PUT/PATCH/DELETE is a write - blocked for a read-only firm - unless it is one of
     * these, reviewed one by one: POSTs that only read (@ReadOnlyOperation) and the routes always allowed
     * (@AllowedWhenBlocked, F1-RN-09). A new one fails the guard until it is reviewed and added here.
     */
    private static final Set<String> WRITES_ALLOWED_WHEN_BLOCKED = Set.of(
            // @ReadOnlyOperation
            "FiscalXmlResource#buscarXmls", "FiscalXmlResource#totais",
            "FiscalXmlResource#exportarXmls", "FiscalXmlResource#exportarXmlsZip",
            "FronteiraResource#fetchEfiscoMemory", "FronteiraResource#check", "FronteiraResource#ruleItems",
            "ServiceInvoiceResource#search", "ServiceInvoiceResource#totals",
            "XmlExportResource#exportNotes", "XmlExportResource#exportServiceInvoices",
            // the Domínio export reads and builds a file; its history line is technical (spec 2026-12-07)
            "DominioExportResource#preview", "DominioExportResource#export", "DominioExportResource#xmlPreview", "DominioExportResource#exportXml",
            // the IBS/CBS calculator only computes and writes nothing (spec 2026-11-28, CA-RN-10 and CA-RN-12)
            "ReformResource#simulateIbsCbs",
            // @AllowedWhenBlocked
            "AuthResource#auth",
            "SignupResource#signup", "SignupResource#verify", "SignupResource#resend",
            "PlatformFirmResource#apply", "PlatformFirmResource#updateContact",
            // @AllowedWhenBlocked - /platform/** is always allowed for the platform admin (F1-RN-09); capture panel CP-RN-16
            "PlatformCapturePanelResource#syncNow",
            // @AllowedWhenBlocked - disconnecting the e-Fisco collector only revokes its token (spec 2026-12-04, PES-RN-23)
            "StatePortalCollectorResource#revokeToken",
            // @AllowedWhenBlocked - /platform/** (F1-RN-09): the IBS/CBS rates per year (F1a-0)
            "PlatformIbsCbsRateResource#save",
            // @AllowedWhenBlocked - /platform/** (F1-RN-09): the capture mode of a firm (SIEG NSU, FD-RN-43)
            "PlatformNsuResource#configure",
            // @AllowedWhenBlocked - /platform/** (F1-RN-09): the exit of a firm's NSU parallel (N2-RN-02)
            "PlatformNsuResource#exitParallel",
            // @AllowedWhenBlocked - /platform/** (F1-RN-09): queues the run of the exit criterion (N2-RN-09)
            "PlatformNsuResource#runParallelCheck",
            // @AllowedWhenBlocked - /platform/** (F1-RN-09): the Taxify plan catalog (spec 2026-11-29, CC-RN-01)
            "PlatformPlanResource#create", "PlatformPlanResource#update", "PlatformPlanResource#replaceFirms",
            "PlatformPlanResource#delete", "PlatformPlanResource#createVersion", "PlatformPlanResource#updateVersion",
            "PlatformPlanResource#publishVersion", "PlatformContactRequestResource#handle",
            // @AllowedWhenBlocked - /platform/** (F1-RN-09): the firm's plan (spec 2026-11-29-vinculo-escritorio-plano)
            "PlatformFirmPlanResource#quote", "PlatformFirmPlanResource#assign", "PlatformFirmPlanResource#end",
            // @AllowedWhenBlocked - /platform/** (F1-RN-09): the feature console (spec 2026-11-29-rollout-funcionalidades-mvp)
            "PlatformFeatureResource#changeStage", "PlatformFeatureResource#changeKillSwitch",
            "PlatformFeatureResource#replaceFirms",
            // @AllowedWhenBlocked - /billing-taxify/** is always allowed (F1-RN-09, CC-RN-04)
            "TaxifyBillingResource#contactRequest",
            // @AllowedWhenBlocked - /platform/** (F1-RN-09): marks read failures to be tried again, writes no fiscal data (N2-RN-32)
            "PlatformNsuResource#reprocessReadFailures",
            // @AllowedWhenBlocked - /platform/** (F1-RN-09): the obligation catalog and the holidays (spec 2026-11-30, FM-RN-16)
            "PlatformObligationTypeResource#create", "PlatformObligationTypeResource#update",
            "PlatformObligationTypeResource#confirm", "PlatformHolidayResource#create", "PlatformHolidayResource#delete",
            // @AllowedWhenBlocked - accepting the new terms writes no fiscal data (NSU-RN-38)
            "TermsAcceptanceResource#accept",
            // @AllowedWhenBlocked - password is a credential, the notice a personal preference (P-SN-05, AV-RN-08)
            "PasswordResetResource#forgot", "PasswordResetResource#check", "PasswordResetResource#reset",
            "MyAccountResource#changePassword", "MyAccountResource#updateNotificationSettings");

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    // ------------------------------------------------------------------ rules declared on real controllers

    @Test
    void classRuleSplitsReadsAndWrites() {
        assertThat(rule(CompanyResource.class, "getAll")).contains(Requirement.anyOf(Permission.COMPANIES_VIEW));
        assertThat(rule(CompanyResource.class, "create")).contains(Requirement.admin());
        assertThat(rule(CompanyResource.class, "delete")).contains(Requirement.admin());

        assertThat(rule(SubscriptionResource.class, "getById")).contains(Requirement.anyOf(Permission.SUBSCRIPTIONS_VIEW));
        assertThat(rule(SubscriptionResource.class, "update")).contains(Requirement.anyOf(Permission.SUBSCRIPTIONS_MANAGE));
    }

    /** Spec 2026-12-30 (section 6.1): reading is INVOICES_VIEW, every write INVOICES_RECTIFY (and none is a read-only operation). */
    @Test
    void manualRectificationRoutesDeclareTheirRule() {
        for (String read : java.util.List.of("estado", "historico")) {
            assertThat(rule(br.com.cshub.taxify.rest.ManualRectificationResource.class, read))
                    .contains(Requirement.anyOf(Permission.INVOICES_VIEW));
        }
        for (String write : java.util.List.of("salvar", "desfazer", "resolverConflitos")) {
            assertThat(rule(br.com.cshub.taxify.rest.ManualRectificationResource.class, write))
                    .contains(Requirement.anyOf(Permission.INVOICES_RECTIFY));
        }
    }

    @Test
    void methodRuleBeatsTheClassRule() {
        assertThat(rule(FiscalXmlResource.class, "buscarXmls")).as("POST search is a read")
                .contains(Requirement.anyOf(Permission.INVOICES_VIEW));
        assertThat(rule(FiscalXmlResource.class, "sincronizarComSieg")).contains(Requirement.anyOf(Permission.INVOICES_SYNC));
        assertThat(rule(FiscalXmlResource.class, "retificar")).contains(Requirement.anyOf(Permission.INVOICES_RECTIFY));

        assertThat(rule(BillingResource.class, "companyBilling")).contains(Requirement.anyOf(Permission.BILLING_VIEW));
        assertThat(rule(BillingResource.class, "startSync")).contains(Requirement.anyOf(Permission.BILLING_SYNC));
        assertThat(rule(BillingResource.class, "updateSettings")).contains(Requirement.admin());

        assertThat(rule(UserResource.class, "update")).contains(Requirement.admin());
        assertThat(rule(UserResource.class, "getAll")).isEmpty();
    }

    /** Guard: every endpoint either declares its rule on the controller or is consciously open. */
    @Test
    void noEndpointIsLeftWithoutAnAccessRule() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<String> unguarded = new ArrayList<>();
        for (BeanDefinition candidate : scanner.findCandidateComponents("br.com.cshub.taxify.rest")) {
            Class<?> controller = Class.forName(candidate.getBeanClassName());
            for (Method method : controller.getMethods()) {
                boolean endpoint = AnnotatedElementUtils.hasAnnotation(method, RequestMapping.class)
                        && !Modifier.isStatic(method.getModifiers()) && !method.isBridge();
                String name = controller.getSimpleName() + "#" + method.getName();
                if (endpoint && PermissionAuthorizationManager.requirementFor(method, controller).isEmpty()
                        && !OPEN_TO_LOGGED_IN_USERS.contains(name)) {
                    unguarded.add(name);
                }
            }
        }
        assertThat(unguarded).as("endpoints without @RequiresPermission / @AdminOnly").isEmpty();
    }

    /** Spec 2026-12-07 (DOM-RN-30): reading is INVOICES_VIEW; the accumulators are FISCAL_RULES_VIEW / FISCAL_RULES_MANAGE. */
    @Test
    void dominioExportRoutesDeclareTheirRule() {
        for (String endpoint : java.util.List.of("settings", "preview", "export", "history")) {
            assertThat(rule(br.com.cshub.taxify.rest.DominioExportResource.class, endpoint))
                    .contains(Requirement.anyOf(Permission.INVOICES_VIEW));
        }
        assertThat(rule(br.com.cshub.taxify.rest.DominioExportResource.class, "accumulators"))
                .contains(Requirement.anyOf(Permission.FISCAL_RULES_VIEW));
        for (String endpoint : java.util.List.of("createAccumulator", "updateAccumulator", "deleteAccumulator")) {
            assertThat(rule(br.com.cshub.taxify.rest.DominioExportResource.class, endpoint))
                    .contains(Requirement.anyOf(Permission.FISCAL_RULES_MANAGE));
        }
    }

    /** Spec 2026-12-30: the NFS-e PDF of a note and the period report are reads of the NFS-e screen (INVOICES_VIEW), never platform routes. */
    @Test
    void nfsePdfAndReportRoutesDeclareTheirRule() {
        for (String endpoint : java.util.List.of("pdf", "report")) {
            assertThat(rule(br.com.cshub.taxify.rest.ServiceInvoiceResource.class, endpoint))
                    .contains(Requirement.anyOf(Permission.INVOICES_VIEW));
        }
    }

    /** Guard: the list of writes that still go through for a read-only firm is exactly the reviewed one. */
    @Test
    void everyWriteIsBlockedForAReadOnlyFirmUnlessReviewed() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<String> allowed = new ArrayList<>();
        for (BeanDefinition candidate : scanner.findCandidateComponents("br.com.cshub.taxify.rest")) {
            Class<?> controller = Class.forName(candidate.getBeanClassName());
            for (Method method : controller.getMethods()) {
                boolean endpoint = AnnotatedElementUtils.hasAnnotation(method, RequestMapping.class)
                        && !Modifier.isStatic(method.getModifiers()) && !method.isBridge();
                if (!endpoint || !PermissionAuthorizationManager.isWrite(method)) {
                    continue;
                }
                if (FirmAccessInterceptor.isAlwaysAllowed("POST", method, controller)) {
                    allowed.add(controller.getSimpleName() + "#" + method.getName());
                }
            }
        }
        assertThat(allowed).as("writes allowed for a read-only firm").containsExactlyInAnyOrderElementsOf(WRITES_ALLOWED_WHEN_BLOCKED);
    }

    /** CI-RN-02: every route of the bulk certificate import is the firm's ADMIN only; none is allowed to a read-only firm. */
    @Test
    void certificateImportRoutesAreAdminOnly() {
        for (String endpoint : java.util.List.of("settings", "preview", "start", "importItems", "finish", "history")) {
            assertThat(rule(br.com.cshub.taxify.rest.CertificateImportResource.class, endpoint)).contains(Requirement.admin());
        }
        for (String endpoint : java.util.List.of("preview", "start", "importItems", "finish")) {
            java.lang.reflect.Method method = Arrays.stream(br.com.cshub.taxify.rest.CertificateImportResource.class.getMethods())
                    .filter(m -> m.getName().equals(endpoint)).findFirst().orElseThrow();
            assertThat(FirmAccessInterceptor.isAlwaysAllowed("POST", method, br.com.cshub.taxify.rest.CertificateImportResource.class)).isFalse();
        }
    }

    /** FM-RN-16: reading the board needs TAX_ASSESSMENT_VIEW, marking TAX_ASSESSMENT_CLOSE, the setting is the ADMIN's. */
    @Test
    void monthClosingRoutesDeclareTheirRule() {
        assertThat(rule(br.com.cshub.taxify.rest.MonthClosingResource.class, "board"))
                .contains(Requirement.anyOf(Permission.TAX_ASSESSMENT_VIEW));
        assertThat(rule(br.com.cshub.taxify.rest.MonthClosingResource.class, "sheet"))
                .contains(Requirement.anyOf(Permission.TAX_ASSESSMENT_VIEW));
        assertThat(rule(br.com.cshub.taxify.rest.MonthClosingResource.class, "mark"))
                .contains(Requirement.anyOf(Permission.TAX_ASSESSMENT_CLOSE));
        assertThat(rule(br.com.cshub.taxify.rest.CompanyObligationSettingResource.class, "list"))
                .contains(Requirement.anyOf(Permission.COMPANIES_VIEW));
        assertThat(rule(br.com.cshub.taxify.rest.CompanyObligationSettingResource.class, "put")).contains(Requirement.admin());
        assertThat(rule(br.com.cshub.taxify.rest.ObligationTypeResource.class, "list")).isEmpty();
        for (String endpoint : java.util.List.of("list", "get", "create", "update", "confirm")) {
            assertThat(rule(br.com.cshub.taxify.rest.PlatformObligationTypeResource.class, endpoint))
                    .hasValueSatisfying(r -> assertThat(r.platformAdmin()).isTrue());
        }
        for (String endpoint : java.util.List.of("list", "create", "delete")) {
            assertThat(rule(br.com.cshub.taxify.rest.PlatformHolidayResource.class, endpoint))
                    .hasValueSatisfying(r -> assertThat(r.platformAdmin()).isTrue());
        }
    }

    /** F1-RN-15: the console is the platform admin's only - a firm's ADMIN gets 403. */
    @Test
    void theConsoleIsForThePlatformAdminOnly() {
        assertThat(rule(br.com.cshub.taxify.rest.PlatformFirmResource.class, "list")).hasValueSatisfying(r -> assertThat(r.platformAdmin()).isTrue());
        assertThat(rule(br.com.cshub.taxify.rest.PlatformFirmResource.class, "apply")).hasValueSatisfying(r -> assertThat(r.platformAdmin()).isTrue());
        assertThat(rule(br.com.cshub.taxify.rest.PlatformFirmResource.class, "events")).hasValueSatisfying(r -> assertThat(r.platformAdmin()).isTrue());
        assertThat(rule(br.com.cshub.taxify.rest.PlatformFirmResource.class, "updateContact")).hasValueSatisfying(r -> assertThat(r.platformAdmin()).isTrue());
        // capture panel (CP-RN-02, CP-RN-16): the platform view is the platform admin's only; the firm view needs
        // INVOICES_SYNC (ADMIN always passes) and its sync-now is the firm ADMIN's only
        for (String endpoint : java.util.List.of("panel", "company", "syncNow")) {
            assertThat(rule(br.com.cshub.taxify.rest.PlatformCapturePanelResource.class, endpoint))
                    .hasValueSatisfying(r -> assertThat(r.platformAdmin()).isTrue());
        }
        assertThat(rule(br.com.cshub.taxify.rest.CapturePanelResource.class, "panel")).contains(Requirement.anyOf(Permission.INVOICES_SYNC));
        assertThat(rule(br.com.cshub.taxify.rest.CapturePanelResource.class, "company")).contains(Requirement.anyOf(Permission.INVOICES_SYNC));
        assertThat(rule(br.com.cshub.taxify.rest.CapturePanelResource.class, "syncNow")).contains(Requirement.admin());
        // state portal capture (spec 2026-12-04): ADMIN and FISCAL (INVOICES_SYNC); the linked list refresh is the ADMIN's
        for (String endpoint : java.util.List.of("importFiles", "coverage", "imports", "linked")) {
            assertThat(rule(br.com.cshub.taxify.rest.StatePortalResource.class, endpoint))
                    .contains(Requirement.anyOf(Permission.INVOICES_SYNC));
        }
        assertThat(rule(br.com.cshub.taxify.rest.StatePortalResource.class, "refreshLinked")).contains(Requirement.admin());
        for (String endpoint : java.util.List.of("plan", "runs", "quota", "missingKeys", "days", "finish", "sessionStats",
                "sessionStatsSummary", "issueToken", "revokeToken")) {
            assertThat(rule(br.com.cshub.taxify.rest.StatePortalCollectorResource.class, endpoint))
                    .contains(Requirement.anyOf(Permission.INVOICES_SYNC));
        }

        // capture mode of a firm and the exit of its NSU parallel (FD-RN-43, N2-RN-02): the platform admin's only
        for (String endpoint : java.util.List.of("provider", "configure", "exitParallel", "parallelReport", "runParallelCheck",
                "readFailures", "readFailuresSummary", "reprocessReadFailures", "firms")) {
            assertThat(rule(br.com.cshub.taxify.rest.PlatformNsuResource.class, endpoint))
                    .hasValueSatisfying(r -> assertThat(r.platformAdmin()).isTrue());
        }
        // the firm's parallel report is the whole firm's: the ADMIN only (FISCAL gets 403)
        assertThat(rule(br.com.cshub.taxify.rest.CaptureNsuResource.class, "parallelReport")).contains(Requirement.admin());
        // IBS/CBS rates per year (F1a-0, P-AL-02): the console is the platform admin's only
        for (String endpoint : java.util.List.of("list", "save", "history")) {
            assertThat(rule(br.com.cshub.taxify.rest.PlatformIbsCbsRateResource.class, endpoint))
                    .hasValueSatisfying(r -> assertThat(r.platformAdmin()).isTrue());
        }
        // Taxify plan catalog (spec 2026-11-29, CC-RN-01, CC-RN-22): the platform admin's only
        for (String endpoint : java.util.List.of("list", "modules", "detail", "create", "update", "replaceFirms", "delete",
                "createVersion", "updateVersion", "publishVersion", "preview",
                "history")) {
            assertThat(rule(br.com.cshub.taxify.rest.PlatformPlanResource.class, endpoint))
                    .hasValueSatisfying(r -> assertThat(r.platformAdmin()).isTrue());
        }
        for (String endpoint : java.util.List.of("list", "handle")) {
            assertThat(rule(br.com.cshub.taxify.rest.PlatformContactRequestResource.class, endpoint))
                    .hasValueSatisfying(r -> assertThat(r.platformAdmin()).isTrue());
        }
        // the firm's plan (spec 2026-11-29-vinculo-escritorio-plano, CA-VP-17): the platform admin's only
        for (String endpoint : java.util.List.of("current", "history", "quote", "assign", "end")) {
            assertThat(rule(br.com.cshub.taxify.rest.PlatformFirmPlanResource.class, endpoint))
                    .hasValueSatisfying(r -> assertThat(r.platformAdmin()).isTrue());
        }
        // the feature console (spec 2026-11-29-rollout-funcionalidades-mvp, CA-13): the platform admin's only
        for (String endpoint : java.util.List.of("list", "detail", "events", "changeStage", "changeKillSwitch", "replaceFirms")) {
            assertThat(rule(br.com.cshub.taxify.rest.PlatformFeatureResource.class, endpoint))
                    .hasValueSatisfying(r -> assertThat(r.platformAdmin()).isTrue());
        }
        // IBS/CBS calculator (spec 2026-11-28, CA-RN-12, P-CA-07): INVOICES_VIEW or TAX_ASSESSMENT_VIEW
        assertThat(rule(br.com.cshub.taxify.rest.ReformResource.class, "simulateIbsCbs"))
                .contains(Requirement.anyOf(Permission.INVOICES_VIEW, Permission.TAX_ASSESSMENT_VIEW));
        // stock credit survey (F5a, P-03): reads TAX_ASSESSMENT_VIEW, writes TAX_ASSESSMENT_CLOSE
        for (String endpoint : java.util.List.of("list", "export", "detail", "history")) {
            assertThat(rule(br.com.cshub.taxify.rest.StockCreditSurveyResource.class, endpoint))
                    .contains(Requirement.anyOf(Permission.TAX_ASSESSMENT_VIEW));
        }
        for (String endpoint : java.util.List.of("refresh", "changeStatus")) {
            assertThat(rule(br.com.cshub.taxify.rest.StockCreditSurveyResource.class, endpoint))
                    .contains(Requirement.anyOf(Permission.TAX_ASSESSMENT_CLOSE));
        }

        PlatformController denied = proxied(new PlatformController(), new PermissionAuthorizationManager(auth -> false));
        authenticateAs("ADMIN");
        assertThatThrownBy(denied::console).isInstanceOf(AccessDeniedException.class);

        PlatformController allowedProxy = proxied(new PlatformController(), new PermissionAuthorizationManager(auth -> true));
        assertThat(allowedProxy.console()).isEqualTo("console");
    }

    @PlatformAdminOnly
    static class PlatformController {
        @GetMapping
        public String console() {
            return "console";
        }
    }

    // ------------------------------------------------------------------ decision + interceptor wiring

    @RequiresPermission(value = Permission.INVOICES_VIEW, write = Permission.INVOICES_AUDIT)
    static class SampleController {
        @GetMapping
        public String read() {
            return "read";
        }

        @PostMapping
        public String write() {
            return "write";
        }

        @AdminOnly
        @GetMapping("/admin")
        public String admin() {
            return "admin";
        }
    }

    @Test
    void interceptorAllowsOrDeniesBeforeTheMethodRuns() {
        SampleController proxy = proxied(new SampleController());

        authenticateAs("EMPLOYEE", "INVOICES_VIEW");
        assertThat(proxy.read()).isEqualTo("read");
        assertThatThrownBy(proxy::write).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(proxy::admin).isInstanceOf(AccessDeniedException.class);

        authenticateAs("EMPLOYEE", "INVOICES_AUDIT");
        assertThat(proxy.write()).isEqualTo("write");

        authenticateAs("ADMIN");
        assertThat(proxy.read()).isEqualTo("read");
        assertThat(proxy.write()).isEqualTo("write");
        assertThat(proxy.admin()).isEqualTo("admin");
    }

    @Test
    void userWithoutPermissionsIsDenied() {
        SampleController proxy = proxied(new SampleController());

        authenticateAs("EMPLOYEE");

        assertThatThrownBy(proxy::read).isInstanceOf(AccessDeniedException.class);
    }

    // ------------------------------------------------------------------ helpers

    private static Optional<Requirement> rule(Class<?> controller, String methodName) {
        Method method = Arrays.stream(controller.getMethods())
                .filter(m -> m.getName().equals(methodName) && !m.isBridge())
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(controller.getSimpleName() + " has no " + methodName));
        return PermissionAuthorizationManager.requirementFor(method, controller);
    }

    private static <T> T proxied(T target) {
        return proxied(target, new PermissionAuthorizationManager());
    }

    private static <T> T proxied(T target, PermissionAuthorizationManager manager) {
        MethodInterceptor interceptor = AuthorizationManagerBeforeMethodInterceptor.preAuthorize(manager);
        ProxyFactory factory = new ProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAdvice(interceptor);
        @SuppressWarnings("unchecked")
        T proxy = (T) factory.getProxy();
        return proxy;
    }

    private static void authenticateAs(String... authorities) {
        TestingAuthenticationToken authentication = new TestingAuthenticationToken("user", null, authorities);
        authentication.setAuthenticated(true);
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }
}
