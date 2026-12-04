package br.com.cshub.taxify.service.stateportal;

import br.com.cshub.taxify.config.StatePortalProperties;
import br.com.cshub.taxify.domain.certificate.FirmCertificate;
import br.com.cshub.taxify.integration.efisco.EfiscoClient;
import br.com.cshub.taxify.integration.efisco.EfiscoException;
import br.com.cshub.taxify.service.FirmCertificateService;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Reads "Empresas sob Responsabilidade" in the e-Fisco with the Fronteira's login (spec 2026-12-04, PES-RN-22): the
 * accountant's e-CPF of {@code firm_certificates}, {@link EfiscoClient#login()} and the list's page. Nothing is worked
 * around: a Cloudflare challenge or a refused login stops with the reason. Until the LEV-PE-3 maps the navigation
 * ({@code TAXIFY_STATE_PORTAL_LINKED_PATH}/{@code _MENU} empty) it never calls the e-Fisco.
 */
@Component
public class LinkedCompaniesReader {

    /** Why the read did not happen, as a closed code (never the portal's text). */
    public static final class ReadFailure extends RuntimeException {
        private final String code;
        private final boolean blocked;

        public ReadFailure(String code, boolean blocked) {
            super(code);
            this.code = code;
            this.blocked = blocked;
        }

        public String code() {
            return code;
        }

        public boolean blocked() {
            return blocked;
        }
    }

    private final FirmCertificateService certificateService;
    private final StatePortalProperties properties;

    public LinkedCompaniesReader(FirmCertificateService certificateService, StatePortalProperties properties) {
        this.certificateService = certificateService;
        this.properties = properties;
    }

    public boolean hasCredential(UUID firmId) {
        return certificateService.find(firmId).isPresent();
    }

    /** @return the CNPJs of the list, only digits */
    public Set<String> read(UUID firmId) {
        String path = properties.getLinked().getPath();
        String menu = properties.getLinked().getMenu();
        if (path == null || path.isBlank() || menu == null || menu.isBlank()) {
            throw new ReadFailure("NOT_MAPPED", false);
        }
        Optional<FirmCertificate> certificate = certificateService.find(firmId);
        if (certificate.isEmpty()) {
            throw new ReadFailure("CREDENTIAL_MISSING", false);
        }
        if (certificate.get().getValidUntil().isBefore(LocalDateTime.now())) {
            throw new ReadFailure("CERT_EXPIRED", false);
        }
        try {
            EfiscoClient client = new EfiscoClient(certificateService.open(certificate.get()));
            client.login();
            return client.responsibleCompanyDocuments(path.strip(), menu.strip());
        } catch (EfiscoException e) {
            boolean blocked = e.reason() == EfiscoException.Reason.BLOQUEADO || e.reason() == EfiscoException.Reason.LOGIN_RECUSADO
                    || e.reason() == EfiscoException.Reason.CAPTCHA;
            throw new ReadFailure(e.reason().name(), blocked);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ReadFailure("INTERRUPTED", false);
        } catch (ReadFailure e) {
            throw e;
        } catch (Exception e) {
            throw new ReadFailure("CONNECTION", false);
        }
    }
}
