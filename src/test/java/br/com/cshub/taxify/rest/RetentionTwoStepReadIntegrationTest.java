package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import br.com.cshub.taxify.domain.fiscaldocument.Nfse;
import br.com.cshub.taxify.repository.GoodsInvoiceRepository;
import br.com.cshub.taxify.repository.NfseRepository;
import br.com.cshub.taxify.support.TaxifySpringBootTest;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * perf/retencoes-2: the retentions' notes are read in two steps (the keys from the covering indexes of V91_20, then
 * the notes by primary key) and the "conferida" marks by the exact pairs (company, key). Same notes, same marks and the
 * same number of statements whatever the number of notes with a retention. Fictitious data, local MySQL only.
 */
@TaxifySpringBootTest
class RetentionTwoStepReadIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 20, 9, 0);
    private static final LocalDate OCTOBER = LocalDate.of(2026, 10, 1);

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private NfseRepository nfseRepository;
    @Autowired
    private GoodsInvoiceRepository goodsInvoiceRepository;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private ReformItSupport it;
    private String token;
    private String companyA;
    private String companyB;
    private final Map<String, String> ids = new HashMap<>();

    @BeforeEach
    void scenario() throws Exception {
        it = new ReformItSupport(mvc, json, jdbc, passwordEncoder, NOW, "it.ret2");
        it.assumeLocalDatabase();
        String firm = it.firm("Escritorio Retencoes Dois Passos", "ACTIVE");
        String admin = "it.ret2" + UUID.randomUUID().toString().substring(0, 8);
        it.user(firm, admin, "ADMIN", null);
        token = it.token(admin);
        companyA = it.company(firm, "Empresa Ficticia A Ltda", ReformItSupport.cnpj("41222333", "0001"), "LUCRO_PRESUMIDO");
        companyB = it.company(firm, "Empresa Ficticia B Ltda", ReformItSupport.cnpj("41222444", "0001"), "LUCRO_PRESUMIDO");
        // NFS-e of company A: only a1 gives a retention (ISS withheld in the competence, active)
        nfse("a1", companyA, "TAKER", "AUTHORIZED", 0, OCTOBER.plusDays(14), true, "12.34", null);
        nfse("a2", companyA, "TAKER", "AUTHORIZED", 0, OCTOBER.plusDays(14), false, null, null);
        nfse("a3", companyA, "TAKER", "CANCELED", 0, OCTOBER.plusDays(14), true, "12.34", null);
        nfse("a4", companyA, "TAKER", "AUTHORIZED", 1, OCTOBER.plusDays(14), true, "12.34", null);
        nfse("a5", companyA, "TAKER", "AUTHORIZED", 0, OCTOBER.minusDays(10), true, "12.34", null);
        nfse("b1", companyB, "ISSUER", "AUTHORIZED", 0, OCTOBER.plusDays(3), false, null, "20.00");
        // goods notes of company A: a6 purchase with ICMS-ST (informative), a8 purchase with IRRF withheld
        goods("a6", companyA, "NFE", "RECIPIENT", OCTOBER.plusDays(9), "40.00", null);
        goods("a7", companyA, "NFE", "ISSUER", OCTOBER.plusDays(9), "40.00", null);
        goods("a8", companyA, "NFE", "RECIPIENT", OCTOBER.plusDays(11), null, "15.00");
        goods("a9", companyA, "NFCE", "ISSUER", OCTOBER.plusDays(11), null, null);
    }

    @AfterEach
    void cleanUp() {
        if (it != null) {
            it.removeAll();
        }
    }

    @Test
    void theTwoStepsGiveOnlyTheNotesWithARetention() {
        List<UUID> companies = List.of(UUID.fromString(companyA), UUID.fromString(companyB));
        List<String> services = transactionTemplate.execute(status -> nfseRepository
                .findForRetentions(companies, OCTOBER, OCTOBER.withDayOfMonth(31)).stream().map(Nfse::getNumber).sorted().toList());
        List<String> goods = transactionTemplate.execute(status -> goodsInvoiceRepository
                .findForRetentions(companies, OCTOBER.atStartOfDay(), OCTOBER.plusMonths(1).atStartOfDay()).stream()
                .map(GoodsInvoice::getNumber).sorted().toList());

        assertThat(services).containsExactly("a1", "b1");
        assertThat(goods).containsExactly("a6", "a8");
    }

    @Test
    void theMarksComeOnlyForThePairsOfTheScreen() throws Exception {
        String a1 = companyA + "|NFSE:" + ids.get("a1") + ":ISS:A_RECOLHER";
        assertThat(review(a1, true)).isEqualTo(1);
        // a mark of company B with company A's key is never A's mark (and B has no such retention)
        jdbc.update("INSERT INTO retention_reviews (id, company_id, natural_key, reviewed_by, reviewed_at, deleted, created_by, created_date)"
                        + " VALUES (?, ?, ?, 'outro', ?, 0, 'it', ?)", UUID.randomUUID().toString(), companyB,
                "NFE:" + ids.get("a8") + ":IRRF:A_RECOLHER", Timestamp.valueOf(NOW), Timestamp.valueOf(NOW));

        Map<String, JsonNode> rows = rows(it.ok(get(ReformItSupport.BASE + "/retencoes?competencia=2026-10"), token));

        assertThat(rows).containsOnlyKeys(a1, companyB + "|NFSE:" + ids.get("b1") + ":IRRF:A_COMPENSAR",
                companyA + "|NFE:" + ids.get("a6") + ":ICMS_ST:INFORMATIVO", companyA + "|NFE:" + ids.get("a8") + ":IRRF:A_RECOLHER");
        assertThat(rows.get(a1).get("reviewed").asBoolean()).isTrue();
        assertThat(rows.get(a1).get("reviewedBy").asText()).isNotBlank();
        assertThat(rows.get(a1).get("reviewedAt").isNull()).isFalse();
        assertThat(rows.values().stream().filter(row -> row.get("reviewed").asBoolean())).hasSize(1);
        assertThat(rows.get(companyA + "|NFE:" + ids.get("a8") + ":IRRF:A_RECOLHER").get("reviewedBy").isNull()).isTrue();

        assertThat(review(a1, false)).isEqualTo(1);
        rows = rows(it.ok(get(ReformItSupport.BASE + "/retencoes?competencia=2026-10"), token));
        assertThat(rows.values().stream().filter(row -> row.get("reviewed").asBoolean())).isEmpty();
    }

    /** No statement per note: more notes with a retention, the same statements. */
    @Test
    void theStatementsDoNotGrowWithTheNotes() throws Exception {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        boolean enabled = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        try {
            it.ok(get(ReformItSupport.BASE + "/retencoes?competencia=2026-10"), token);
            statistics.clear();
            JsonNode few = it.ok(get(ReformItSupport.BASE + "/retencoes?competencia=2026-10"), token);
            long fewStatements = statistics.getPrepareStatementCount();
            for (int i = 0; i < 12; i++) {
                nfse("m" + i, i % 2 == 0 ? companyA : companyB, "TAKER", "AUTHORIZED", 0, OCTOBER.plusDays(i), true, "1.00", "2.00");
                goods("g" + i, i % 2 == 0 ? companyA : companyB, "NFE", "RECIPIENT", OCTOBER.plusDays(i), "3.00", null);
            }
            statistics.clear();
            JsonNode many = it.ok(get(ReformItSupport.BASE + "/retencoes?competencia=2026-10"), token);

            assertThat(many.get("rows").size()).isEqualTo(few.get("rows").size() + 12 * 3);
            assertThat(statistics.getPrepareStatementCount()).isEqualTo(fewStatements);
        } finally {
            statistics.setStatisticsEnabled(enabled);
        }
    }

    private int review(String key, boolean reviewed) throws Exception {
        String body = json.writeValueAsString(Map.of("keys", List.of(key), "reviewed", reviewed));
        return it.ok(post(ReformItSupport.BASE + "/retencoes/conferencia").contentType(MediaType.APPLICATION_JSON).content(body), token)
                .asInt();
    }

    private static Map<String, JsonNode> rows(JsonNode screen) {
        Map<String, JsonNode> rows = new HashMap<>();
        screen.get("rows").forEach(row -> rows.put(row.get("key").asText(), row));
        return rows;
    }

    private void nfse(String number, String company, String role, String status, int deleted, LocalDate competence,
                      boolean issWithheld, String iss, String irrf) {
        String id = UUID.randomUUID().toString();
        ids.put(number, id);
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                        + " access_key, model, number, xml_file_path, direction, status, issue_date, company_role, metadata_version,"
                        + " issuer_document, issuer_document_type, issuer_name, recipient_document, recipient_document_type,"
                        + " recipient_name, total_amount, nfse_competence, iss_withheld, withheld_iss_amount, nfse_pis_cofins_withheld,"
                        + " withheld_irrf_amount)"
                        + " VALUES (?, ?, ?, 'it', 'NFSE', 'SIEG', ?, ?, NULL, ?, 'xml/it.xml', ?, ?, ?, ?, 6, '11222333000181', 'CNPJ',"
                        + " 'Prestador Ficticio', '44555666000199', 'CNPJ', 'Tomador Ficticio', 1000.00, ?, ?, ?, 0, ?)",
                id, deleted, Timestamp.valueOf(NOW), company, "NFSE-" + number + "-" + id, number,
                "TAKER".equals(role) ? "INBOUND" : "OUTBOUND", status, Timestamp.valueOf(competence.atTime(10, 0)), role,
                Date.valueOf(competence), issWithheld, iss == null ? null : new BigDecimal(iss), irrf == null ? null : new BigDecimal(irrf));
    }

    private void goods(String number, String company, String type, String role, LocalDate issued, String icmsSt, String irrf) {
        String id = UUID.randomUUID().toString();
        ids.put(number, id);
        jdbc.update("INSERT INTO fiscal_documents (id, deleted, created_date, created_by, document_type, source_system, company_id,"
                        + " access_key, model, number, xml_file_path, direction, status, issue_date, company_role, metadata_version,"
                        + " issuer_document, issuer_document_type, issuer_name, recipient_document, recipient_document_type,"
                        + " recipient_name, total_amount, icms_st_amount, withheld_irrf_amount)"
                        + " VALUES (?, 0, ?, 'it', ?, 'SIEG', ?, ?, ?, ?, 'xml/it.xml', ?, 'AUTHORIZED', ?, ?, 6, '11222333000181', 'CNPJ',"
                        + " 'Fornecedor Ficticio', '44555666000199', 'CNPJ', 'Cliente Ficticio', 500.00, ?, ?)",
                id, Timestamp.valueOf(NOW), type, company, ReformItSupport.digits(44), "NFCE".equals(type) ? "65" : "55", number,
                "ISSUER".equals(role) ? "OUTBOUND" : "INBOUND", Timestamp.valueOf(issued.atTime(9, 0)), role,
                icmsSt == null ? null : new BigDecimal(icmsSt), irrf == null ? null : new BigDecimal(irrf));
    }
}
