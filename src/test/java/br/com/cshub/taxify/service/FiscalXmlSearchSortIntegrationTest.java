package br.com.cshub.taxify.service;

import br.com.cshub.taxify.common.SortProperties;
import br.com.cshub.taxify.domain.fiscaldocument.CfopFilter;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import br.com.cshub.taxify.repository.FiscalDocumentRepository;
import br.com.cshub.taxify.repository.FiscalDocumentSearchFilter;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Connection;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;

/**
 * The {@code sort=} of the notes screen by the old names (documentType, reviewStatus, issuerCnpj, ownIssue,
 * tipoOperacao and the earlier ones): each one translated runs in the real search query (a property of the goods
 * invoice included); an unknown name is refused before the query. Against the local MySQL only.
 */
@TaxifySpringBootTest
class FiscalXmlSearchSortIntegrationTest {

    @Autowired
    private FiscalDocumentRepository repository;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void everyOldSortNameRunsInTheSearch() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && url.startsWith("jdbc:mysql://localhost:"), "only against a local MySQL");
        for (String old : FiscalXmlQueryService.LEGACY_SORT.keySet()) {
            Pageable sorted = SortProperties.resolve(PageRequest.of(0, 5, Sort.by(Sort.Direction.DESC, old)), GoodsInvoice.class,
                    FiscalXmlQueryService.LEGACY_SORT).orElseThrow();
            assertThatNoException().as(old).isThrownBy(() -> repository.search(new FiscalDocumentSearchFilter(UUID.randomUUID(),
                    LocalDateTime.of(2026, 1, 1, 0, 0), LocalDateTime.of(2026, 12, 31, 23, 59), null, null, null, null, null,
                    null, null, CfopFilter.of(List.of("5102"))), sorted));
        }
    }

    @Test
    void anUnknownSortNameIsRefused() {
        assertThat(SortProperties.resolve(PageRequest.of(0, 5, Sort.by("naoExiste")), GoodsInvoice.class,
                FiscalXmlQueryService.LEGACY_SORT)).isEmpty();
    }
}
