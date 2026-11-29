package br.com.cshub.taxify.service;

import br.com.cshub.taxify.domain.certificate.CompanyCertificate;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.enumerated.CaptureFailureCode;
import br.com.cshub.taxify.integration.sefaz.A1Certificate;
import br.com.cshub.taxify.integration.sefaz.SefazDistClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.security.GeneralSecurityException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

/**
 * What a company needs before any SEFAZ distribution is asked (RN-19 of the capture; CTD-RN-09), shared by the NF-e
 * ({@link SefazDistService}) and the CT-e ({@link SefazCteDistService}) captures: a CNPJ, a UF with an IBGE code, the A1
 * of its CNPJ root in the firm, still valid, whose file opens. Nothing here calls SEFAZ. The messages are the NF-e's
 * {@code last_detail} of before (the CT-e keeps only the code).
 */
public class SefazCertificatePreconditions {

    private static final Logger log = LoggerFactory.getLogger(SefazCertificatePreconditions.class);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final CompanyCertificateService certificateService;

    public SefazCertificatePreconditions(CompanyCertificateService certificateService) {
        this.certificateService = certificateService;
    }

    /** Ready to ask SEFAZ ({@code certificate} and {@code cnpj}), or why not ({@code code} and {@code message}). */
    public record Outcome(A1Certificate certificate, String cnpj, CaptureFailureCode code, String message) {

        static Outcome ready(A1Certificate certificate, String cnpj) {
            return new Outcome(certificate, cnpj, null, null);
        }

        static Outcome refused(CaptureFailureCode code, String message) {
            return new Outcome(null, null, code, message);
        }

        public boolean ready() {
            return certificate != null;
        }
    }

    /**
     * @param jvmNow now in the JVM's zone - the one {@code company_certificates.valid_until} is stored in
     */
    public Outcome check(Company company, LocalDateTime jvmNow) {
        String cnpj = CompanyCertificateService.cnpjOf(company);
        if (cnpj == null) {
            return Outcome.refused(CaptureFailureCode.COMPANY_WITHOUT_CNPJ, "A empresa não tem CNPJ.");
        }
        if (SefazDistClient.ufCode(company.getUf()) == null) {
            return Outcome.refused(CaptureFailureCode.COMPANY_WITHOUT_UF, "UF da empresa não informada.");
        }
        Optional<CompanyCertificate> stored = certificateService.resolve(company);
        if (stored.isEmpty()) {
            return Outcome.refused(CaptureFailureCode.CERT_MISSING, "Sem certificado A1.");
        }
        if (stored.get().getValidUntil().isBefore(jvmNow)) {
            return Outcome.refused(CaptureFailureCode.CERT_EXPIRED,
                    "Certificado vencido em " + stored.get().getValidUntil().format(DATE) + ".");
        }
        try {
            return Outcome.ready(certificateService.open(stored.get()), cnpj);
        } catch (NoSuchFileException e) {
            // e.g. uploaded by a backend with another storage (a local run on disk) - not a SEFAZ problem
            log.warn("Certificate file of company {} not found in the storage", company.getId());
            return Outcome.refused(CaptureFailureCode.CERT_FILE_MISSING,
                    "Arquivo do certificado não encontrado no armazenamento - envie o certificado novamente.");
        } catch (IOException e) {
            log.warn("Could not read the certificate file of company {}: {}", company.getId(), e.getClass().getSimpleName());
            return Outcome.refused(CaptureFailureCode.INTERNAL_ERROR, "Não foi possível ler o arquivo do certificado: " + e.getMessage());
        } catch (GeneralSecurityException | IllegalStateException e) {
            return Outcome.refused(CaptureFailureCode.CERT_INVALID, "Não foi possível abrir o certificado: " + e.getMessage());
        }
    }
}
