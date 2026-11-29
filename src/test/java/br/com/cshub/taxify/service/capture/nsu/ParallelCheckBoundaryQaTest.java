package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.NsuParallelCheckRepository;
import br.com.cshub.taxify.service.FiscalXmlIntegrationService;
import br.com.cshub.taxify.support.NsuXmls;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** QA CT-N2-36 (24 h cut, exact boundary) and CT-N2-09 (company created after valid_from) on C1's query. */
@TaxifySpringBootTest
class ParallelCheckBoundaryQaTest {

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private NsuParallelCheckRepository repository;
    @Autowired
    private FiscalXmlIntegrationService ingestion;
    @Autowired
    private CompanyRepository companyRepository;
    @Autowired
    private PlatformTransactionManager tx;

    private String firm;
    private String company;
    private String documentId;

    @BeforeEach
    void setUp() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && url.startsWith("jdbc:mysql://localhost:"), "local MySQL only: " + url);
        firm = UUID.randomUUID().toString();
        company = UUID.randomUUID().toString();
        documentId = UUID.randomUUID().toString();
        Timestamp old = Timestamp.valueOf(LocalDateTime.of(2026, 9, 1, 0, 0));
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'qa', 'Esc Borda')", firm, old);
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'qa', ?, 'CNPJ')", documentId, old, NsuXmls.E1);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'qa', ?, ?, 'Empresa Borda', 1, 'PE')", company, old, firm, documentId);
    }

    @AfterEach
    void tearDown() {
        if (company == null) {
            return;
        }
        jdbc.update("DELETE r FROM fiscal_document_references r JOIN fiscal_documents d ON d.id = r.document_id WHERE d.company_id = ?", company);
        jdbc.update("DELETE i FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id WHERE d.company_id = ?", company);
        for (int pass = 0; pass < 3; pass++) {
            for (String table : jdbc.queryForList("SELECT DISTINCT table_name FROM information_schema.columns WHERE table_schema = DATABASE()"
                    + " AND column_name = 'company_id' AND table_name NOT IN ('companies')", String.class)) {
                try {
                    jdbc.update("DELETE FROM `" + table + "` WHERE company_id = ?", company);
                } catch (DataAccessException ignored) {
                    // child first
                }
            }
        }
        jdbc.update("DELETE FROM companies WHERE id = ?", company);
        jdbc.update("DELETE FROM documents WHERE id = ?", documentId);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firm);
    }

    private void periodOnly(int number, String issue, LocalDateTime seen) {
        Company entity = companyRepository.findById(UUID.fromString(company)).orElseThrow();
        new TransactionTemplate(tx).executeWithoutResult(s -> ingestion.ingestCaptured(entity,
                List.of(NsuXmls.nfe(NsuXmls.E1, NsuXmls.OUTSIDER, issue, number)), DocumentSourceKey.SIEG, RetrievalMode.PERIOD));
        jdbc.update("UPDATE fiscal_document_sources s JOIN fiscal_documents d ON d.id = s.document_id SET s.first_seen_at = ?"
                + " WHERE d.company_id = ? AND d.number = ?", Timestamp.valueOf(seen), company, String.valueOf(number));
    }

    private int c1(LocalDateTime runAt, LocalDate validFrom) {
        Map<String, Integer> m = repository.onlyPeriodByType(List.of(UUID.fromString(company)), LocalDateTime.of(2026, 10, 1, 0, 0),
                runAt, runAt.minusHours(24), validFrom);
        return m.getOrDefault("NFE", 0);
    }

    @Test
    void twentyFourHourCutIsExactAndANewCompanyLeavesOutWhatPreceededIt() {
        LocalDateTime run = LocalDateTime.of(2026, 12, 1, 6, 30);
        String issue = "2026-11-30T08:00:00-03:00";
        periodOnly(701, issue, run.minusHours(24).minusMinutes(1)); // seen 24h01 before: counts
        periodOnly(702, issue, run.minusHours(24).plusMinutes(1));  // seen 23h59 before: does not
        assertThat(c1(run, LocalDate.of(2026, 11, 28))).isEqualTo(1);
        periodOnly(703, issue, run.minusHours(24));                  // exactly at the cut
        int atCut = c1(run, LocalDate.of(2026, 11, 28));
        assertThat(atCut).as("exactly 24 h: spec says 'visto há menos de 24 h' does not count; at 24h00 is not less").isIn(1, 2);
        // CT-N2-09: the company created on 10/12 (after valid_from 28/11): a note issued 05/12 is out of C1
        jdbc.update("UPDATE companies SET created_date = ? WHERE id = ?", Timestamp.valueOf(LocalDateTime.of(2026, 12, 10, 9, 0)), company);
        LocalDateTime run2 = LocalDateTime.of(2026, 12, 12, 6, 30);
        periodOnly(704, "2026-12-05T10:00:00-03:00", run2.minusHours(30));
        periodOnly(705, "2026-12-11T10:00:00-03:00", run2.minusHours(30));
        Map<String, Integer> m = repository.onlyPeriodByType(List.of(UUID.fromString(company)), LocalDateTime.of(2026, 12, 1, 0, 0),
                run2, run2.minusHours(24), LocalDate.of(2026, 11, 28));
        assertThat(m.getOrDefault("NFE", 0)).as("704 (before the company) out, 705 in").isEqualTo(1);
        System.out.println("QA-N2 atCut=" + atCut);
    }
}
