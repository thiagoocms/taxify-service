package br.com.cshub.taxify.domain.certificate;

import br.com.cshub.taxify.enumerated.CertificateImportResult;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The decision table of the bulk A1 import (CI-RN-07, from row 5 on) and the matching of the certificate's CNPJ with
 * the firm's companies (CI-RN-09). Pure: no I/O, no clock of its own - the caller gives the instant, and every
 * comparison is by instant ({@code notAfter} in UTC), never by local date (CI-RN-08).
 */
public final class CertificateImportClassifier {

    /** The same 30 days of the certificate pendency ({@code PendencyFinder.CERTIFICATE_WARNING_DAYS}) - CI-RN-11. */
    public static final int EXPIRING_WARNING_DAYS = 30;

    private CertificateImportClassifier() {
    }

    /** What is read from the .pfx: the CNPJ is null for an e-CPF or a layout outside the e-CNPJ. */
    public record Facts(String cnpj, String fingerprint, Instant validFrom, Instant validUntil) {
    }

    /** A company of the firm, as the matching needs it. */
    public record CompanyRef(UUID id, String name, String cnpj, boolean active) {
    }

    /** The company's own certificate, as stored ({@code fingerprint} is null for the old records). */
    public record Own(String fingerprint, String cnpj, Instant validFrom, Instant validUntil) {
    }

    /** The company the certificate goes to, or why none does. */
    public record Match(CertificateImportResult failure, CompanyRef company) {
        public boolean found() {
            return failure == null && company != null;
        }
    }

    /**
     * CI-RN-09 and CI-RN-07 rows 8 to 10. {@code firmCompanies} are the non-deleted companies of the firm;
     * {@code targetCompanyId} (optional) picks one of the same CNPJ root when the certificate's own is not registered.
     */
    public static Match match(String cnpj, UUID targetCompanyId, List<CompanyRef> firmCompanies) {
        if (targetCompanyId != null) {
            return firmCompanies.stream()
                    .filter(company -> company.id().equals(targetCompanyId) && sameRoot(company.cnpj(), cnpj))
                    .findFirst().map(CertificateImportClassifier::byActivity).orElse(notFound());
        }
        List<CompanyRef> found = firmCompanies.stream().filter(company -> cnpj.equals(company.cnpj())).collect(Collectors.toList());
        if (found.isEmpty()) {
            return notFound();
        }
        List<CompanyRef> active = found.stream().filter(CompanyRef::active).toList();
        if (active.size() > 1) {
            return new Match(CertificateImportResult.COMPANY_AMBIGUOUS, null);
        }
        return active.isEmpty() ? new Match(CertificateImportResult.COMPANY_INACTIVE, found.getFirst())
                : new Match(null, active.getFirst());
    }

    /** CI-RN-10: up to 5 companies of the same root, by CNPJ. */
    public static List<CompanyRef> sameRootCompanies(String cnpj, List<CompanyRef> firmCompanies) {
        return firmCompanies.stream().filter(company -> sameRoot(company.cnpj(), cnpj))
                .sorted(Comparator.comparing(CompanyRef::cnpj)).limit(5).toList();
    }

    /** CI-RN-07 rows 11 to 14: what to do with the certificate for a company that is active and found. */
    public static CertificateImportResult decide(Facts facts, Own own) {
        if (own == null) {
            return CertificateImportResult.LINKED;
        }
        if (sameCertificate(facts, own)) {
            return CertificateImportResult.ALREADY_CURRENT;
        }
        return own.validUntil().isBefore(facts.validUntil()) ? CertificateImportResult.REPLACED : CertificateImportResult.KEPT_CURRENT;
    }

    /** Same SHA-256; for an old record without it, the same CNPJ, {@code valid_from} and {@code valid_until}. */
    static boolean sameCertificate(Facts facts, Own own) {
        if (own.fingerprint() != null) {
            return own.fingerprint().equals(facts.fingerprint());
        }
        return facts.cnpj() != null && facts.cnpj().equals(own.cnpj()) && facts.validFrom().equals(own.validFrom())
                && facts.validUntil().equals(own.validUntil());
    }

    /** Row 6: {@code notAfter} before now (exactly now is not expired). */
    public static boolean expired(Instant validUntil, Instant now) {
        return validUntil.isBefore(now);
    }

    /** CI-RN-11: {@code notAfter} within 30 days from now. */
    public static boolean expiringSoon(Instant validUntil, Instant now, ZoneId zone) {
        ZonedDateTime limit = now.atZone(zone).plusDays(EXPIRING_WARNING_DAYS);
        return !validUntil.isAfter(limit.toInstant());
    }

    static boolean sameRoot(String a, String b) {
        return a != null && b != null && a.length() == 14 && b.length() == 14 && a.regionMatches(0, b, 0, 8);
    }

    private static Match notFound() {
        return new Match(CertificateImportResult.COMPANY_NOT_FOUND, null);
    }

    /** An inactive company is refused the same way whether it came by CNPJ or as the chosen target. */
    private static Match byActivity(CompanyRef company) {
        return company.active() ? new Match(null, company) : new Match(CertificateImportResult.COMPANY_INACTIVE, company);
    }
}
