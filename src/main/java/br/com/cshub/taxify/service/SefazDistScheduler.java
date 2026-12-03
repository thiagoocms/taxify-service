package br.com.cshub.taxify.service;

import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.integration.sefaz.SefazProperties;
import br.com.cshub.taxify.repository.CompanyCertificateRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.SubscriptionRepository;
import br.com.cshub.taxify.service.firmaccess.FirmAccessService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hourly SEFAZ capture, alongside SIEG: every company of the configured UFs
 * ({@code sefaz.dist.ufs}, every UF by default) with an A1 certificate (its own or one of the same
 * CNPJ root in the firm) and, on its current plan, the fiscal XML import service with
 * SEFAZ as a source (SEFAZ_INTEGRATION; with SIEG_INTEGRATION too, both sources run). Runs on a
 * virtual thread so the shared scheduler thread (the SIEG sync ticks every minute) is
 * never held by the SEFAZ calls; a run still going when the next one fires is not doubled.
 * Each company decides itself whether SEFAZ's waiting hour is over (SefazDistService).
 */
@Component
public class SefazDistScheduler {

    private static final Logger log = LoggerFactory.getLogger(SefazDistScheduler.class);

    private final SefazCaptureCandidates candidates;
    private final SefazDistService service;
    private final SefazProperties properties;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public SefazDistScheduler(CompanyCertificateRepository certificateRepository, CompanyRepository companyRepository,
                              SubscriptionRepository subscriptionRepository, SefazDistService service,
                              SefazProperties properties, FirmAccessService firmAccessService) {
        this.candidates = new SefazCaptureCandidates(certificateRepository, companyRepository, subscriptionRepository, properties,
                firmAccessService);
        this.service = service;
        this.properties = properties;
    }

    @Scheduled(cron = "${sefaz.dist.cron:0 15 * * * *}")
    public void tick() {
        if (!properties.isEnabled()) {
            return;
        }
        if (!running.compareAndSet(false, true)) {
            log.info("SEFAZ capture still running from the previous tick - skipped");
            return;
        }
        Thread.ofVirtual().name("sefaz-dist").start(() -> {
            try {
                captureAll();
            } catch (RuntimeException e) {
                log.warn("SEFAZ capture run failed", e);
            } finally {
                running.set(false);
            }
        });
    }

    void captureAll() {
        List<Company> companies = candidates();
        if (companies.isEmpty()) {
            return;
        }
        log.info("SEFAZ capture: {} companies with certificate and the XML import service", companies.size());
        int notReserved = 0;
        for (Company company : companies) {
            try {
                SefazDistService.Attempt attempt = service.attempt(company);
                if (attempt != null && attempt.result() == SefazDistService.Result.NOT_RESERVED) {
                    notReserved++;
                }
            } catch (RuntimeException e) {
                log.warn("SEFAZ capture failed for company {}", company.getId(), e);
            }
        }
        if (notReserved > 0) {
            // SNA-RN-06: held by "Capturar agora", the panel's button or another instance
            log.info("capture.lease.skipped routine=sefaz count={}", notReserved);
        }
    }

    /** CTD-RN-01: the shared rule ({@link SefazCaptureCandidates}) with the routine {@code sefaz}. */
    List<Company> candidates() {
        return candidates.of("sefaz", LocalDate.now());
    }
}
