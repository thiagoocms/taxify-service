package br.com.cshub.taxify.domain.certificate;

import br.com.cshub.taxify.domain.certificate.CertificateImportClassifier.CompanyRef;
import br.com.cshub.taxify.domain.certificate.CertificateImportClassifier.Facts;
import br.com.cshub.taxify.domain.certificate.CertificateImportClassifier.Match;
import br.com.cshub.taxify.domain.certificate.CertificateImportClassifier.Own;
import br.com.cshub.taxify.enumerated.CertificateImportResult;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** CI-RN-07 (rows 5 to 14), CI-RN-08, CI-RN-09, CI-RN-10 and CI-RN-11 with the numbers of the spec (CT-03 to CT-27). */
class CertificateImportClassifierTest {

    private static final ZoneId RECIFE = ZoneId.of("America/Recife");
    /** "Now" of the spec: 2026-12-02 10:00 in Recife. */
    private static final Instant NOW = at(2026, 12, 2, 10, 0, 0);
    private static final String ALFA = "11222333000181";
    private static final String ALFA_BRANCH = "11222333000262";
    private static final String BETA = "77888999000181";

    private static Instant at(int year, int month, int day, int hour, int minute, int second) {
        return ZonedDateTime.of(year, month, day, hour, minute, second, 0, RECIFE).toInstant();
    }

    private static Facts facts(String cnpj, String fingerprint, Instant until) {
        return new Facts(cnpj, fingerprint, at(2026, 1, 1, 0, 0, 0), until);
    }

    private static Own own(String fingerprint, Instant until) {
        return new Own(fingerprint, ALFA, at(2026, 1, 1, 0, 0, 0), until);
    }

    private static CompanyRef company(String cnpj, boolean active) {
        return new CompanyRef(UUID.randomUUID(), "Empresa " + cnpj, cnpj, active);
    }

    // ------------------------------------------------------------------ rows 11 to 14

    @Test
    void ct01_noCertificateOfItsOwnIsLinked() {
        assertThat(CertificateImportClassifier.decide(facts(ALFA, "aa", at(2027, 11, 15, 10, 0, 0)), null))
                .isEqualTo(CertificateImportResult.LINKED);
    }

    @Test
    void ct02_theOneThatExpiresLaterReplaces() {
        assertThat(CertificateImportClassifier.decide(facts(ALFA, "new", at(2027, 11, 15, 10, 0, 0)), own("old", at(2027, 3, 10, 9, 0, 0))))
                .isEqualTo(CertificateImportResult.REPLACED);
    }

    @Test
    void ct03_theOneThatExpiresEarlierKeepsTheCurrent() {
        assertThat(CertificateImportClassifier.decide(facts(ALFA, "new", at(2027, 1, 5, 10, 0, 0)), own("old", at(2027, 3, 10, 9, 0, 0))))
                .isEqualTo(CertificateImportResult.KEPT_CURRENT);
    }

    @Test
    void ct04_theSameInstantKeepsTheCurrent() {
        Instant sameInstant = at(2027, 3, 10, 10, 0, 0);

        assertThat(CertificateImportClassifier.decide(facts(ALFA, "new", sameInstant), own("old", sameInstant)))
                .isEqualTo(CertificateImportResult.KEPT_CURRENT);
    }

    @Test
    void ca08_theComparisonIsByInstantNotByLocalDate() {
        // 2027-03-10 23:30 Recife (= 02:30 UTC of the 11th) against 2027-03-11 00:10 UTC (= 21:10 Recife of the 10th)
        Instant later = at(2027, 3, 10, 23, 30, 0);
        Instant earlier = Instant.parse("2027-03-11T00:10:00Z");

        assertThat(CertificateImportClassifier.decide(facts(ALFA, "new", later), own("old", earlier)))
                .isEqualTo(CertificateImportResult.REPLACED);
        assertThat(CertificateImportClassifier.decide(facts(ALFA, "new", earlier), own("old", later)))
                .isEqualTo(CertificateImportResult.KEPT_CURRENT);
    }

    @Test
    void ct05_theSameFingerprintIsAlreadyCurrent() {
        assertThat(CertificateImportClassifier.decide(facts(ALFA, "same", at(2027, 3, 10, 10, 0, 0)), own("same", at(2027, 3, 10, 10, 0, 0))))
                .isEqualTo(CertificateImportResult.ALREADY_CURRENT);
    }

    @Test
    void theFingerprintDecidesEvenWithDifferentDates() {
        assertThat(CertificateImportClassifier.decide(facts(ALFA, "same", at(2027, 11, 15, 10, 0, 0)), own("same", at(2027, 3, 10, 10, 0, 0))))
                .isEqualTo(CertificateImportResult.ALREADY_CURRENT);
    }

    @Test
    void ct06_anOldRecordWithoutFingerprintIsComparedByCnpjAndValidity() {
        Instant until = at(2027, 3, 10, 10, 0, 0);

        assertThat(CertificateImportClassifier.decide(facts(ALFA, "new", until), own(null, until)))
                .isEqualTo(CertificateImportResult.ALREADY_CURRENT);
        // another validity: not the same certificate, falls to the expiry comparison
        assertThat(CertificateImportClassifier.decide(facts(ALFA, "new", at(2027, 11, 15, 10, 0, 0)), own(null, until)))
                .isEqualTo(CertificateImportResult.REPLACED);
        // another CNPJ with the same dates: not the same certificate
        assertThat(CertificateImportClassifier.decide(facts(BETA, "new", until), own(null, until)))
                .isEqualTo(CertificateImportResult.KEPT_CURRENT);
    }

    // ------------------------------------------------------------------ expiry and warning

    @Test
    void ct11_expiredYesterdayIsExpiredAndExactlyNowIsNot() {
        assertThat(CertificateImportClassifier.expired(at(2026, 12, 1, 23, 59, 0), NOW)).isTrue();
        assertThat(CertificateImportClassifier.expired(NOW, NOW)).isFalse();
        assertThat(CertificateImportClassifier.expired(NOW.plusSeconds(1), NOW)).isFalse();
    }

    @Test
    void ct12_to_ct14_expiringSoonIsThirtyDaysFromNow() {
        assertThat(CertificateImportClassifier.expiringSoon(NOW, NOW, RECIFE)).as("exactly now").isTrue();
        assertThat(CertificateImportClassifier.expiringSoon(at(2027, 1, 1, 10, 0, 0), NOW, RECIFE)).as("30 days").isTrue();
        assertThat(CertificateImportClassifier.expiringSoon(at(2027, 1, 2, 10, 1, 0), NOW, RECIFE)).as("31 days").isFalse();
        assertThat(CertificateImportClassifier.expiringSoon(NOW.plusSeconds(18 * 86400L), NOW, RECIFE)).as("18 days").isTrue();
    }

    // ------------------------------------------------------------------ matching

    @Test
    void ct24_headOfficeAndBranchMatchByTheFullCnpj() {
        CompanyRef head = company(ALFA, true);
        CompanyRef branch = company(ALFA_BRANCH, true);

        Match match = CertificateImportClassifier.match(ALFA_BRANCH, null, List.of(head, branch));

        assertThat(match.found()).isTrue();
        assertThat(match.company()).isSameAs(branch);
    }

    @Test
    void ct23_onlyTheBranchRegisteredIsNotFoundAndOffersTheSameRoot() {
        CompanyRef branch = company(ALFA_BRANCH, true);
        List<CompanyRef> firm = List.of(branch, company(BETA, true));

        Match match = CertificateImportClassifier.match(ALFA, null, firm);

        assertThat(match.failure()).isEqualTo(CertificateImportResult.COMPANY_NOT_FOUND);
        assertThat(CertificateImportClassifier.sameRootCompanies(ALFA, firm)).containsExactly(branch);
    }

    @Test
    void ct23_theChosenBranchReceivesTheHeadOfficeCertificate() {
        CompanyRef branch = company(ALFA_BRANCH, true);

        Match match = CertificateImportClassifier.match(ALFA, branch.id(), List.of(branch, company(BETA, true)));

        assertThat(match.found()).isTrue();
        assertThat(match.company()).isSameAs(branch);
    }

    @Test
    void ct22_aTargetOfAnotherRootIsNotFound() {
        CompanyRef beta = company(BETA, true);

        assertThat(CertificateImportClassifier.match(ALFA, beta.id(), List.of(beta, company(ALFA, true))).failure())
                .isEqualTo(CertificateImportResult.COMPANY_NOT_FOUND);
    }

    @Test
    void ct21_aTargetOutsideTheFirmListIsNotFound() {
        // the list is the firm's: an id of another firm is simply not in it
        assertThat(CertificateImportClassifier.match(ALFA, UUID.randomUUID(), List.of(company(ALFA_BRANCH, true))).failure())
                .isEqualTo(CertificateImportResult.COMPANY_NOT_FOUND);
    }

    @Test
    void ct25_twoActiveCompaniesWithTheSameCnpjAreAmbiguous() {
        assertThat(CertificateImportClassifier.match(BETA, null, List.of(company(BETA, true), company(BETA, true))).failure())
                .isEqualTo(CertificateImportResult.COMPANY_AMBIGUOUS);
    }

    @Test
    void anInactiveDuplicateDoesNotMakeItAmbiguous() {
        CompanyRef active = company(BETA, true);

        Match match = CertificateImportClassifier.match(BETA, null, List.of(company(BETA, false), active));

        assertThat(match.company()).isSameAs(active);
    }

    @Test
    void ct26_anInactiveCompanyIsRefused() {
        Match match = CertificateImportClassifier.match(BETA, null, List.of(company(BETA, false)));

        assertThat(match.failure()).isEqualTo(CertificateImportResult.COMPANY_INACTIVE);
        assertThat(match.found()).isFalse();
    }

    @Test
    void ct19_noCompanyOfTheFirmWithThatCnpjIsNotFoundWithNoSameRoot() {
        List<CompanyRef> firm = List.of(company(ALFA, true));

        assertThat(CertificateImportClassifier.match("44555666000181", null, firm).failure())
                .isEqualTo(CertificateImportResult.COMPANY_NOT_FOUND);
        assertThat(CertificateImportClassifier.sameRootCompanies("44555666000181", firm)).isEmpty();
    }

    @Test
    void sameRootCompaniesAreFiveAtMostByCnpj() {
        List<CompanyRef> firm = new java.util.ArrayList<>();
        for (int i = 9; i >= 1; i--) {
            firm.add(company("11222333" + "000" + i + "00", true));
        }

        List<CompanyRef> found = CertificateImportClassifier.sameRootCompanies(ALFA, firm);

        assertThat(found).hasSize(5);
        assertThat(found).extracting(CompanyRef::cnpj).isSorted();
    }
}
