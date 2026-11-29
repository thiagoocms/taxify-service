package br.com.cshub.taxify.service;

import br.com.cshub.taxify.config.SefazCteProperties;
import br.com.cshub.taxify.domain.capture.cte.CteTickOrder;
import br.com.cshub.taxify.domain.capture.cte.SefazCteDistControl;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.integration.sefaz.SefazProperties;
import br.com.cshub.taxify.repository.CompanyCertificateRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.SefazCteDistControlRepository;
import br.com.cshub.taxify.repository.SubscriptionRepository;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The hourly CT-e round of the SEFAZ (CTD-RN-16): the companies of CTD-RN-01 ({@link SefazCaptureCandidates}, routine
 * {@code sefaz-cte} for the {@code RoutineGate}) whose wait is over, in {@link CteTickOrder}, until the round's budget.
 * On a virtual thread, so the shared scheduler thread is never held by the SEFAZ calls; a round still going on this
 * instance when the next one fires is skipped. Between two instances each company is reserved before any call
 * ({@link SefazCteDistService}, CTD-RN-17); one company's failure never stops the round.
 */
@Component
public class SefazCteDistScheduler {

    private static final Logger log = LoggerFactory.getLogger(SefazCteDistScheduler.class);
    static final String ROUTINE = "sefaz-cte";

    private final SefazCaptureCandidates candidates;
    private final SefazCteDistService service;
    private final SefazCteDistControlRepository controlRepository;
    private final SefazCteProperties properties;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public SefazCteDistScheduler(CompanyCertificateRepository certificateRepository, CompanyRepository companyRepository,
                                 SubscriptionRepository subscriptionRepository, SefazProperties sefazProperties,
                                 FirmAccessService firmAccessService, SefazCteDistService service,
                                 SefazCteDistControlRepository controlRepository, SefazCteProperties properties, Clock clock) {
        this.candidates = new SefazCaptureCandidates(certificateRepository, companyRepository, subscriptionRepository,
                sefazProperties, firmAccessService);
        this.service = service;
        this.controlRepository = controlRepository;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(cron = "${taxify.sefaz-cte.cron:0 45 * * * *}", zone = "America/Recife")
    public void tick() {
        if (!properties.isEnabled()) {
            return;
        }
        if (!running.compareAndSet(false, true)) {
            log.info("sefaz.cte.round.skipped reason=PREVIOUS_STILL_RUNNING");
            return;
        }
        Thread.ofVirtual().name("sefaz-cte").start(() -> {
            try {
                captureAll();
            } catch (RuntimeException e) {
                log.warn("sefaz.cte.round.failed error={}", e.getClass().getSimpleName());
            } finally {
                running.set(false);
            }
        });
    }

    /** One round (CTD-RN-16): served, still waiting and left over by the budget, in the log - ids and counts only. */
    void captureAll() {
        if (!properties.isEnabled()) {
            return;
        }
        Instant start = clock.instant();
        Map<UUID, Company> eligible = candidates.of(ROUTINE, LocalDate.now(clock)).stream()
                .collect(Collectors.toMap(Company::getId, Function.identity(), (a, b) -> a, LinkedHashMap::new));
        if (eligible.isEmpty()) {
            return;
        }
        Map<UUID, SefazCteDistControl> controls = controlRepository.findByCompanies(eligible.keySet()).stream()
                .collect(Collectors.toMap(SefazCteDistControl::companyId, Function.identity(), (a, b) -> a));
        CteTickOrder.Plan plan = CteTickOrder.of(List.copyOf(eligible.keySet()), controls, start);
        Instant deadline = start.plus(Duration.ofMinutes(properties.getTickBudgetMinutes()));
        log.info("sefaz.cte.round.start eligible={} due={} waiting={} budgetMinutes={}", eligible.size(), plan.due().size(),
                plan.waiting(), properties.getTickBudgetMinutes());
        int served = 0;
        int notReserved = 0;
        int leftover = 0;
        for (UUID companyId : plan.due()) {
            if (!properties.isEnabled()) {
                leftover = plan.due().size() - served - notReserved;
                break;
            }
            if (!clock.instant().isBefore(deadline)) {
                leftover = plan.due().size() - served - notReserved;
                break;
            }
            try {
                SefazCteDistService.Outcome outcome = service.capture(eligible.get(companyId), properties.getMaxBatches());
                if (outcome.result() == SefazCteDistService.Result.RAN) {
                    served++;
                } else {
                    notReserved++;
                }
            } catch (RuntimeException e) {
                served++;
                log.warn("sefaz.cte.company.failed company={} error={}", companyId, e.getClass().getSimpleName());
            }
        }
        log.info("sefaz.cte.round.done served={} notReserved={} waiting={} leftover={} ms={}", served, notReserved,
                plan.waiting(), leftover, Duration.between(start, clock.instant()).toMillis());
    }
}
