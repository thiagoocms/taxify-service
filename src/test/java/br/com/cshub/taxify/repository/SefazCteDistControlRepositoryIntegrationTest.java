package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.domain.capture.cte.CteNsu;
import br.com.cshub.taxify.domain.capture.cte.CteRunCounters;
import br.com.cshub.taxify.domain.capture.cte.SefazCteDistControl;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * B-CTD-01 against the local MySQL: the V91_14 table, the row created once, the reservation between instances (CT-13),
 * SEFAZ's wait (CTD-RN-07), the conditional NSU advance (CT-14) and the end of the run. Fictitious data only.
 */
@TaxifySpringBootTest
class SefazCteDistControlRepositoryIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-11-29T13:45:00Z");

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SefazCteDistControlRepository repository;

    private String firmId;
    private UUID company;
    private String document;

    @BeforeEach
    void fixture() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        firmId = UUID.randomUUID().toString();
        Timestamp at = Timestamp.valueOf(LocalDateTime.of(2026, 11, 29, 10, 0));
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', 'Escritorio Ficticio')",
                firmId, at);
        company = UUID.randomUUID();
        document = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CNPJ')",
                document, at, "11222333000181");
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'it', ?, ?, 'Empresa Ficticia', 1, 'PE')", company.toString(), at, firmId, document);
    }

    @AfterEach
    void cleanUp() {
        if (firmId == null) {
            return;
        }
        jdbc.update("DELETE FROM sefaz_cte_dist_control WHERE company_id = ?", company.toString());
        jdbc.update("DELETE FROM companies WHERE id = ?", company.toString());
        jdbc.update("DELETE FROM documents WHERE id = ?", document);
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firmId);
    }

    @Test
    void theRowIsCreatedOnceAndStartsAtZero() {
        repository.ensure(company, NOW);
        repository.ensure(company, NOW.plusSeconds(60));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sefaz_cte_dist_control WHERE company_id = ?", Integer.class,
                company.toString())).isEqualTo(1);
        SefazCteDistControl control = repository.find(company).orElseThrow();
        assertThat(control.ultNsu()).isEqualTo(CteNsu.ZERO);
        assertThat(control.nextQueryAt()).isNull();
        assertThat(control.leaseOwner()).isNull();
    }

    @Test
    void onlyOneOfTwoInstancesReservesTheCompany() throws Exception {
        repository.ensure(company, NOW);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (String owner : List.of("instance-a", "instance-b")) {
                Callable<Integer> reserve = () -> {
                    start.await();
                    return repository.reserve(company, owner, NOW, NOW.plus(Duration.ofMinutes(30)));
                };
                results.add(pool.submit(reserve));
            }
            start.countDown();
            int total = 0;
            for (Future<Integer> result : results) {
                total += result.get();
            }
            assertThat(total).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void anExpiredLeaseCanBeTakenAndTheOldOwnerCannotAdvance() {
        // CT-14: A reserves at 10:45 (until 11:15), B takes it at 11:16 and stores; A writes with the old NSU
        repository.ensure(company, NOW);
        assertThat(repository.reserve(company, "a", NOW, NOW.plus(Duration.ofMinutes(30)))).isEqualTo(1);
        Instant later = NOW.plus(Duration.ofMinutes(31));
        assertThat(repository.reserve(company, "b", NOW.plus(Duration.ofMinutes(10)), later)).isZero();
        assertThat(repository.reserve(company, "b", later, later.plus(Duration.ofMinutes(30)))).isEqualTo(1);
        assertThat(repository.advance(company, "b", CteNsu.ZERO, new CteNsu(50), new CteNsu(120), later,
                later.plus(Duration.ofMinutes(30)))).isEqualTo(1);

        assertThat(repository.advance(company, "a", CteNsu.ZERO, new CteNsu(50), new CteNsu(120), later, later)).isZero();
        assertThat(repository.advance(company, "b", CteNsu.ZERO, new CteNsu(100), new CteNsu(120), later, later)).isZero();
        SefazCteDistControl control = repository.find(company).orElseThrow();
        assertThat(control.ultNsu()).isEqualTo(new CteNsu(50));
        // the advance renews the reservation (long runs keep it)
        assertThat(control.leaseUntil()).isEqualTo(later.plus(Duration.ofMinutes(30)));
        assertThat(control.maxNsu()).isEqualTo(new CteNsu(120));
    }

    @Test
    void sefazWaitBlocksTheReservationUntilItIsOver() {
        // CT-03: caught up at 10:46:10 (Recife) -> next query at 11:51:10; the 11:45 round skips, the 12:45 one serves
        repository.ensure(company, NOW);
        Instant end = Instant.parse("2026-11-29T13:46:10Z");
        Instant next = end.plus(Duration.ofMinutes(65));
        assertThat(repository.reserve(company, "a", NOW, NOW.plus(Duration.ofMinutes(30)))).isEqualTo(1);
        assertThat(repository.finish(company, "a", SefazCteDistControl.Status.SEM_MOVIMENTO, CteRunCounters.NONE, next, end))
                .isEqualTo(1);

        SefazCteDistControl control = repository.find(company).orElseThrow();
        assertThat(control.nextQueryAt()).isEqualTo(Instant.parse("2026-11-29T14:51:10Z"));
        assertThat(control.leaseOwner()).isNull();
        assertThat(control.leaseUntil()).isNull();
        assertThat(control.lastStatus()).isEqualTo(SefazCteDistControl.Status.SEM_MOVIMENTO);

        Instant at1145 = Instant.parse("2026-11-29T14:45:00Z");
        assertThat(repository.reserve(company, "b", at1145, at1145.plus(Duration.ofMinutes(30)))).isZero();
        Instant at1245 = Instant.parse("2026-11-29T15:45:00Z");
        assertThat(repository.reserve(company, "b", at1245, at1245.plus(Duration.ofMinutes(30)))).isEqualTo(1);
    }

    @Test
    void theEndOfTheRunKeepsTheWaitWhenNoneIsGivenAndRecordsOnlyCounters() {
        repository.ensure(company, NOW);
        repository.reserve(company, "a", NOW, NOW.plus(Duration.ofMinutes(30)));
        CteRunCounters counters = new CteRunCounters(3, 1, 2, 2, 1, 0, true, 0);

        assertThat(repository.finish(company, "other", SefazCteDistControl.Status.OK, counters, null, NOW)).isZero();
        assertThat(repository.finish(company, "a", SefazCteDistControl.Status.OK, counters, null, NOW)).isEqualTo(1);

        SefazCteDistControl control = repository.find(company).orElseThrow();
        assertThat(control.nextQueryAt()).isNull();
        assertThat(control.lastRunAt()).isEqualTo(NOW);
        assertThat(control.lastNewDocuments()).isEqualTo(3);
        assertThat(control.lastKnownDocuments()).isEqualTo(1);
        assertThat(control.lastEvents()).isEqualTo(2);
        assertThat(control.lastUnsupported()).isEqualTo(2);
        assertThat(control.lastNotParticipant()).isEqualTo(1);
        assertThat(control.lastParseErrors()).isZero();
        assertThat(control.lastNsuJumped()).isTrue();
        assertThat(repository.findByCompanies(List.of(company))).hasSize(1);
    }
}
