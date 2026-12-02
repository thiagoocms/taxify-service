package br.com.cshub.taxify.service.certificate;

import br.com.cshub.taxify.domain.certificate.CertificateImportClassifier;
import br.com.cshub.taxify.domain.certificate.CertificateImportClassifier.Facts;
import br.com.cshub.taxify.domain.certificate.CertificateImportClassifier.Own;
import br.com.cshub.taxify.domain.certificate.CompanyCertificate;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.enumerated.CertificateImportResult;
import br.com.cshub.taxify.integration.sefaz.A1Certificate;
import br.com.cshub.taxify.repository.CompanyCertificateRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.service.CompanyCertificateService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;

/**
 * The write of one file of the bulk import, in <b>its own transaction</b> (CI-RN-06): the failure of one does not undo
 * the others. The company row is locked first ({@code SELECT ... FOR UPDATE}) and only then is its certificate read
 * and the decision taken (CI-RN-12): who arrives second sees what the first stored and decides again, so the one that
 * expires last is always the one that stays, whatever the order.
 */
@Component
public class CertificateImportItemWriter {

    /** What happened and the expiry of the certificate that was there (null when the company had none of its own). */
    public record Outcome(CertificateImportResult result, Instant currentValidUntil) {
    }

    private final CompanyRepository companyRepository;
    private final CompanyCertificateRepository certificateRepository;
    private final CompanyCertificateService certificateService;

    public CertificateImportItemWriter(CompanyRepository companyRepository, CompanyCertificateRepository certificateRepository,
                                       CompanyCertificateService certificateService) {
        this.companyRepository = companyRepository;
        this.certificateRepository = certificateRepository;
        this.certificateService = certificateService;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Outcome apply(UUID firmId, UUID companyId, Facts facts, A1Certificate certificate, byte[] pfx, String password,
                         UUID batchId) {
        Company company = companyRepository.lockOfFirm(companyId, firmId).orElse(null);
        if (company == null) {
            return new Outcome(CertificateImportResult.COMPANY_NOT_FOUND, null);
        }
        Own own = certificateRepository.findByCompany_Id(companyId).filter(stored -> !stored.isDeleted())
                .map(CertificateImportItemWriter::toOwn).orElse(null);
        CertificateImportResult result = CertificateImportClassifier.decide(facts, own);
        if (result.stores()) {
            certificateService.store(company, certificate, pfx, password, batchId);
        }
        return new Outcome(result, own == null ? null : own.validUntil());
    }

    /** The stored record as the classifier reads it; its {@code LocalDateTime}s are in the JVM's zone, as written. */
    static Own toOwn(CompanyCertificate stored) {
        ZoneId zone = ZoneId.systemDefault();
        return new Own(stored.getFingerprintSha256(), stored.getCnpj(),
                stored.getValidFrom() == null ? null : stored.getValidFrom().atZone(zone).toInstant(),
                stored.getValidUntil().atZone(zone).toInstant());
    }
}
