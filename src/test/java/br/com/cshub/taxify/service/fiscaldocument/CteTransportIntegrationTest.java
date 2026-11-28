package br.com.cshub.taxify.service.fiscaldocument;

import br.com.cshub.taxify.dto.fiscalxml.FiscalXmlSummaryDTO;
import br.com.cshub.taxify.dto.fiscalxml.FiscalXmlTotalsDTO;
import br.com.cshub.taxify.dto.fiscalxml.XmlSearchFilterDTO;
import br.com.cshub.taxify.dto.sieg.XmlDownloadResultDTO;
import br.com.cshub.taxify.service.FiscalXmlQueryService;
import br.com.cshub.taxify.dto.transport.TransportDocumentDTOs;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.repository.FiscalDocumentReferenceRepository;
import br.com.cshub.taxify.service.FiscalXmlIntegrationService;
import br.com.cshub.taxify.support.NsuXmls;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Page;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static br.com.cshub.taxify.support.NsuXmls.E1;
import static br.com.cshub.taxify.support.NsuXmls.E2;
import static br.com.cshub.taxify.support.NsuXmls.E3;
import static br.com.cshub.taxify.support.NsuXmls.OTHER;
import static br.com.cshub.taxify.support.NsuXmls.OUTSIDER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The CT-e on the new model (section 5A): the full parser, the upload's refusals, the carried NF-e linked only inside the
 * company, the screens and the two routines (CT-NSU-31, 37 to 44; CA-NSU-37, 38). Against the local MySQL, fictitious
 * data only.
 */
@EnabledIfEnvironmentVariable(named = "DB_HOST", matches = "localhost|127\\.0\\.0\\.1",
        disabledReason = "integration test: only against a local MySQL (DB_HOST=localhost)")
@SpringBootTest(properties = {
        "taxify.saas.purge-enabled=false", "taxify.saas.trial-notice-enabled=false",
        "fiscal-xml.sync.storage-path=target/cte-it-xml",
        "fiscal-xml.sync.enabled=false", "fiscal-xml.rectification.enabled=false", "fiscal-xml.purge.enabled=false",
        "sefaz.dist.enabled=false", "nfse.adn.enabled=false", "audit.enabled=false", "pendencies.enabled=false",
        "acessorias.sync-enabled=false", "billing.sync-enabled=false", "efisco.sync.enabled=false",
        "efisco.certidao.enabled=false", "taxify.cte.reparse-enabled=false"
})
class CteTransportIntegrationTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 27, 10, 0);
    private static final String ISSUED = "2026-11-10T10:00:00-03:00";
    private static final String CPF = "12345678909";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FiscalXmlIntegrationService ingestion;
    @Autowired
    private TransportDocumentQueryService queries;
    @Autowired
    private CteMaintenance maintenance;
    @Autowired
    private FiscalDocumentReferenceRepository references;
    @Autowired
    private FiscalXmlQueryService noteQueries;

    private String firmId;
    private UUID e1;
    private UUID e2;
    private UUID e3;
    private final List<UUID> companies = new ArrayList<>();

    @BeforeEach
    void fixture() {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        Assumptions.assumeTrue(url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")),
                "only against a local MySQL - connected to " + url);
        firmId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounting_firms (id, deleted, created_date, created_by, name) VALUES (?, 0, ?, 'it', 'Escritorio CTe Ficticio')",
                firmId, Timestamp.valueOf(NOW));
        e1 = company(E1, "Industria Ficticia");
        e2 = company(E2, "Transportadora Ficticia");
        e3 = company(E3, "Tomadora Ficticia");
    }

    private UUID company(String cnpj, String name) {
        UUID id = UUID.randomUUID();
        String document = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO documents (id, deleted, created_date, created_by, number, type) VALUES (?, 0, ?, 'it', ?, 'CNPJ')",
                document, Timestamp.valueOf(NOW), cnpj);
        jdbc.update("INSERT INTO companies (id, deleted, created_date, created_by, accounting_firm_id, document_id, name, active, uf)"
                + " VALUES (?, 0, ?, 'it', ?, ?, ?, 1, 'PE')", id.toString(), Timestamp.valueOf(NOW), firmId, document, name);
        companies.add(id);
        return id;
    }

    @AfterEach
    void cleanUp() {
        if (firmId == null) {
            return;
        }
        for (UUID company : companies) {
            String id = company.toString();
            jdbc.update("DELETE r FROM fiscal_document_references r JOIN fiscal_documents d ON d.id = r.document_id WHERE d.company_id = ?", id);
            jdbc.update("DELETE s FROM cte_reparse_status s JOIN fiscal_documents d ON d.id = s.document_id WHERE d.company_id = ?", id);
            jdbc.update("DELETE i FROM fiscal_document_items i JOIN fiscal_documents d ON d.id = i.document_id WHERE d.company_id = ?", id);
            for (int pass = 0; pass < 3; pass++) {
                for (String table : jdbc.queryForList("SELECT DISTINCT table_name FROM information_schema.columns WHERE table_schema = DATABASE()"
                        + " AND column_name = 'company_id' AND table_name NOT IN ('companies')", String.class)) {
                    try {
                        jdbc.update("DELETE FROM `" + table + "` WHERE company_id = ?", id);
                    } catch (DataAccessException ignored) {
                        // a child table first - the next pass
                    }
                }
            }
            String document = jdbc.queryForObject("SELECT document_id FROM companies WHERE id = ?", String.class, id);
            jdbc.update("DELETE FROM companies WHERE id = ?", id);
            jdbc.update("DELETE FROM documents WHERE id = ?", document);
        }
        companies.clear();
        jdbc.update("DELETE FROM accounting_firms WHERE id = ?", firmId);
        firmId = null;
    }

    private XmlDownloadResultDTO upload(UUID company, byte[]... xmls) {
        return ingestion.importManual(company.toString(), xmls.length == 1 ? xmls[0] : NsuXmls.zip(List.of(xmls)));
    }

    private Page<TransportDocumentDTOs.Summary> list(UUID company, List<String> roles, String key, String search) {
        return queries.list(new TransportDocumentQueryService.Filter(company.toString(), LocalDate.of(2026, 11, 1),
                LocalDate.of(2026, 11, 30), roles, null, key, search, 0, 50, null));
    }

    @Test
    void theCteIsReadInFullAndItsNotesAreLinkedOnlyInsideTheCompany() {
        String keyA = NsuXmls.key(E1, "2611", "55", 501);
        String keyB = NsuXmls.key(E1, "2611", "55", 502);
        upload(e3, NsuXmls.nfe(E1, E3, ISSUED, 501));
        byte[] cte = NsuXmls.cte("57", E2, E1, E3, "3", null, ISSUED, 77, List.of(keyA, keyB));

        // CT-NSU-38: E3 is recipient and taker; one of the two notes is already in E3
        assertThat(upload(e3, cte).totalPersistedNew()).isEqualTo(1);
        TransportDocumentDTOs.Summary inE3 = list(e3, null, null, null).getContent().getFirst();
        assertThat(inE3.roles()).containsExactly("RECIPIENT", "TAKER");
        assertThat(inE3.primaryRole()).isEqualTo("TAKER");
        assertThat(inE3.nfeRefCount()).isEqualTo(2);
        assertThat(inE3.linkedNfeCount()).isEqualTo(1);

        // CT-NSU-37: the same CT-e in E2 (the carrier)
        upload(e2, cte);
        TransportDocumentDTOs.Detail inE2 = queries.detail(list(e2, null, null, null).getContent().getFirst().id());
        assertThat(inE2.roles()).containsExactly("ISSUER");
        assertThat(inE2.takerRole()).isEqualTo("RECIPIENT");
        assertThat(inE2.serviceTotal()).isEqualByComparingTo("1250.00");
        assertThat(inE2.amountReceivable()).isEqualByComparingTo("1250.00");
        assertThat(inE2.cargoValue()).isEqualByComparingTo("50000.00");
        assertThat(inE2.icms().group()).isEqualTo("ICMS00");
        assertThat(inE2.icms().base()).isEqualByComparingTo("1250.00");
        assertThat(inE2.icms().rate()).isEqualByComparingTo("12.0000");
        assertThat(inE2.icms().amount()).isEqualByComparingTo("150.00");
        assertThat(inE2.cfop()).isEqualTo("5353");
        // the layout codes as in the XML, with their description ready for the screen
        assertThat(inE2.cteType()).isEqualTo("0");
        assertThat(inE2.serviceType()).isEqualTo("0");
        assertThat(inE2.modal()).isEqualTo("01");
        assertThat(inE2.cteTypeLabel()).isIn("CT-e normal", "Regular CT-e");
        assertThat(inE2.serviceTypeLabel()).isIn("Normal", "Regular");
        assertThat(inE2.modalLabel()).isIn("Rodoviário", "Road");
        assertThat(inE2.takerRoleLabel()).isIn("Destinatário", "Recipient");
        assertThat(inE2.route().originUf()).isEqualTo("PE");
        assertThat(inE2.route().destinationUf()).isEqualTo("PB");
        assertThat(inE2.nfeRefs()).extracting(TransportDocumentDTOs.NfeRef::referencedDocumentId).containsOnlyNulls();
        assertThat(inE2.parsed()).isTrue();
        assertThat(inE2.xmlAvailable()).isTrue();

        // CA-NSU-38: the second note arrives - linked on the store
        upload(e3, NsuXmls.nfe(E1, E3, ISSUED, 502));
        assertThat(list(e3, null, null, null).getContent().getFirst().linkedNfeCount()).isEqualTo(2);

        // CT-NSU-44: the note's CT-e are only the company's own
        UUID noteB = UUID.fromString(jdbc.queryForObject("SELECT id FROM fiscal_documents WHERE company_id = ? AND access_key = ?",
                String.class, e3.toString(), keyB));
        assertThat(queries.ofNote(noteB)).extracting(TransportDocumentDTOs.Summary::id).containsExactly(inE3.id());

        // the filters
        assertThat(list(e3, List.of("ISSUER"), null, null).getTotalElements()).isZero();
        assertThat(list(e3, List.of("TAKER", "SENDER"), null, null).getTotalElements()).isEqualTo(1);
        assertThat(list(e3, null, keyB, null).getTotalElements()).isEqualTo(1);
        assertThat(list(e3, null, NsuXmls.key(E1, "2611", "55", 999), null).getTotalElements()).isZero();
        assertThat(list(e3, null, null, "transportadora").getTotalElements()).isEqualTo(1);
        assertThat(list(e3, null, null, E2.substring(0, 8)).getTotalElements()).isEqualTo(1);
        assertThat(list(e3, null, null, "nada-disso").getTotalElements()).isZero();
    }

    @Test
    void theUploadRefusesWhatTheModelCannotKeepAndGoesOn() {
        byte[] notMine = NsuXmls.cte("57", OUTSIDER, OTHER, OTHER, null, OTHER, ISSUED, 80, List.of());
        byte[] cteOs = NsuXmls.cte("67", E1, E2, E3, "3", null, ISSUED, 81, List.of());
        String shortKey = new String(NsuXmls.nfe("65", E1, null, ISSUED, 82, "5102", "10.00"), StandardCharsets.UTF_8)
                .replaceFirst("Id=\"NFe\\d{44}\"", "Id=\"NFe123\"");
        byte[] good = NsuXmls.nfe(E1, OUTSIDER, ISSUED, 83);

        XmlDownloadResultDTO result = upload(e1, notMine, cteOs, shortKey.getBytes(StandardCharsets.UTF_8), good);

        assertThat(result.totalPersistedNew()).isEqualTo(1);
        assertThat(result.totalParseErrors()).isEqualTo(3);
        assertThat(result.rejections()).extracting(XmlDownloadResultDTO.Rejection::reason)
                .containsExactly("COMPANY_NOT_IN_DOCUMENT", "UNSUPPORTED_TYPE", "MISSING_ACCESS_KEY");
        assertThat(result.rejections()).extracting(XmlDownloadResultDTO.Rejection::fileName)
                .containsExactly("doc-0.xml", "doc-1.xml", "doc-2.xml");
    }

    @Test
    void aCpfIsMaskedInTheDetailAndTheFilterIsChecked() {
        upload(e3, NsuXmls.cte("57", E2, CPF, E3, "3", null, ISSUED, 90, List.of()));
        TransportDocumentDTOs.Detail detail = queries.detail(list(e3, null, null, null).getContent().getFirst().id());
        assertThat(detail.sender().document()).isEqualTo("***.456.789-**");
        assertThat(detail.sender().documentType()).isEqualTo("CPF");

        // CT-NSU-41: 367 days
        assertThatThrownBy(() -> queries.list(new TransportDocumentQueryService.Filter(e3.toString(), LocalDate.of(2026, 1, 1),
                LocalDate.of(2027, 1, 2), null, null, null, null, 0, 50, null)))
                .isInstanceOf(BadRequestException.class)
                .satisfies(e -> assertThat(((BadRequestException) e).getExtras()).containsEntry("invalidField", "issuedTo"));
        assertThatThrownBy(() -> queries.list(new TransportDocumentQueryService.Filter(e3.toString(), LocalDate.of(2026, 11, 1),
                LocalDate.of(2026, 11, 30), List.of("XPTO"), null, null, null, 0, 50, null)))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void theRoutinesLinkWhatWasLeftAndReReadTheCopiedOnesOnce() {
        String keyA = NsuXmls.key(E1, "2611", "55", 601);
        upload(e3, NsuXmls.cte("57", E2, E1, E3, "3", null, ISSUED, 91, List.of(keyA)));
        upload(e3, NsuXmls.nfe(E1, E3, ISSUED, 601));
        // CT-NSU-42: the two stored at the same time in two instances - the link left open
        jdbc.update("UPDATE fiscal_document_references SET referenced_document_id = NULL WHERE company_id = ?", e3.toString());
        assertThat(maintenance.link()).isGreaterThanOrEqualTo(1);
        assertThat(maintenance.link()).isZero();
        assertThat(list(e3, null, null, null).getContent().getFirst().linkedNfeCount()).isEqualTo(1);

        // CT-NSU-43: one copied CT-e with its file, one purged
        String cteId = jdbc.queryForObject("SELECT id FROM fiscal_documents WHERE company_id = ? AND document_type = 'CTE'",
                String.class, e3.toString());
        jdbc.update("UPDATE fiscal_documents SET metadata_version = 0, cte_type = NULL, total_amount = NULL, cte_icms_group = NULL"
                + " WHERE id = ?", cteId);
        upload(e2, NsuXmls.cte("57", E2, E1, E3, "3", null, ISSUED, 92, List.of()));
        String purged = jdbc.queryForObject("SELECT id FROM fiscal_documents WHERE company_id = ? AND document_type = 'CTE'",
                String.class, e2.toString());
        jdbc.update("UPDATE fiscal_documents SET metadata_version = 0, xml_file_path = 'nao-existe/arquivo-ficticio.xml'"
                + " WHERE id = ?", purged);

        assertThat(maintenance.reparseAll()).containsEntry(CteMaintenance.Outcome.REPARSED, 1)
                .containsEntry(CteMaintenance.Outcome.WITHOUT_FILE, 1);
        // both left the sweep: the second run (the next boot, 05:40) reads nothing
        assertThat(maintenance.reparseAll()).isEmpty();

        assertThat(jdbc.queryForMap("SELECT metadata_version, cte_type, total_amount, cte_icms_group FROM fiscal_documents WHERE id = ?",
                cteId)).containsEntry("cte_type", "0").containsEntry("cte_icms_group", "ICMS00")
                .satisfies(row -> assertThat(((Number) row.get("metadata_version")).intValue()).isPositive());
        assertThat(jdbc.queryForObject("SELECT metadata_version FROM fiscal_documents WHERE id = ?", Integer.class, purged)).isZero();
        assertThat(queries.detail(UUID.fromString(purged)).parsed()).isFalse();
        assertThat(references.countPending()).isGreaterThanOrEqualTo(0);
    }

    @Test
    void theNotesListAndCardsFilterByDocumentType() {
        // CT-NSU-36 in small: 2 NF-e, 3 NFC-e and 1 CT-e of E1 in the month
        upload(e1, NsuXmls.nfe(E1, OUTSIDER, ISSUED, 701), NsuXmls.nfe(E1, OUTSIDER, ISSUED, 702),
                NsuXmls.nfe("65", E1, null, ISSUED, 703, "5102", "10.00"), NsuXmls.nfe("65", E1, null, ISSUED, 704, "5102", "10.00"),
                NsuXmls.nfe("65", E1, null, ISSUED, 705, "5102", "10.00"),
                NsuXmls.cte("57", OUTSIDER, E1, OUTSIDER, "0", null, ISSUED, 706, List.of()));
        assertThat(search(null).getTotalElements()).isEqualTo(6);
        assertThat(search(List.of("NFE")).getTotalElements()).isEqualTo(2);
        assertThat(search(List.of("NFCE")).getContent()).extracting(FiscalXmlSummaryDTO::fiscalDocumentType)
                .containsOnly("NFCE").hasSize(3);
        assertThat(search(List.of("nfe", "NFCE")).getTotalElements()).isEqualTo(5);
        assertThat(search(List.of("CTE")).getContent()).extracting(FiscalXmlSummaryDTO::fiscalDocumentType).containsExactly("CTE");
        // the cards sum the goods types of the filter only: CT-e alone = zeros
        FiscalXmlTotalsDTO cte = noteQueries.totals(filter(List.of("CTE")));
        assertThat(cte.outbound().count() + cte.inbound().count()).isZero();
        assertThat(cte.filtered()).isTrue();
        FiscalXmlTotalsDTO nfce = noteQueries.totals(filter(List.of("NFCE")));
        assertThat(nfce.outbound().count()).isEqualTo(3);
        assertThat(nfce.outbound().total()).isEqualByComparingTo("30.00");
        assertThatThrownBy(() -> search(List.of("XPTO"))).isInstanceOf(BadRequestException.class)
                .satisfies(e -> {
                    BadRequestException bad = (BadRequestException) e;
                    assertThat(bad.getCode()).isEqualTo("error.document.filter.invalid");
                    assertThat(bad.getExtras()).containsEntry("invalidField", "documentTypes");
                });
    }

    private XmlSearchFilterDTO filter(List<String> types) {
        return new XmlSearchFilterDTO(e1.toString(), LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), null, null, null, null,
                null, null, null, null, null, null, types);
    }

    private Page<FiscalXmlSummaryDTO> search(List<String> types) {
        return noteQueries.search(filter(types));
    }

    @Test
    void aCopiedCteShownOutboundAsRecipientGetsTheDerivedDirectionAndLeavesTheSweep() {
        // the old model showed it OUTBOUND, which no copy tolerance keeps: the re-read derives the direction (none)
        upload(e3, NsuXmls.cte("57", E2, E1, E3, "0", null, ISSUED, 95, List.of()));
        String cteId = jdbc.queryForObject("SELECT id FROM fiscal_documents WHERE company_id = ? AND document_type = 'CTE'",
                String.class, e3.toString());
        jdbc.update("UPDATE fiscal_documents SET metadata_version = 0, direction = 'OUTBOUND' WHERE id = ?", cteId);

        assertThat(maintenance.reparseAll()).containsEntry(CteMaintenance.Outcome.REPARSED, 1);

        assertThat(jdbc.queryForMap("SELECT direction, company_role, metadata_version FROM fiscal_documents WHERE id = ?", cteId))
                .containsEntry("company_role", "RECIPIENT").satisfies(row -> {
                    assertThat(row.get("direction")).isNull();
                    assertThat(((Number) row.get("metadata_version")).intValue()).isPositive();
                });
        assertThat(maintenance.reparseAll()).isEmpty();
    }

    @Test
    void aCopiedThirdPartyCteKeepsItsOldDirectionToo() {
        // a CT-e copied by V87 where E3 is in no group, shown INBOUND by the old model
        upload(e3, NsuXmls.cte("57", E2, E1, E3, "0", null, ISSUED, 94, List.of()));
        String cteId = jdbc.queryForObject("SELECT id FROM fiscal_documents WHERE company_id = ? AND document_type = 'CTE'",
                String.class, e3.toString());
        // the company's document no longer matches any group: the re-read finds no role (THIRD_PARTY)
        jdbc.update("UPDATE documents d JOIN companies c ON c.document_id = d.id SET d.number = ? WHERE c.id = ?",
                "44555666000110", e3.toString());
        jdbc.update("UPDATE fiscal_documents SET metadata_version = 0, direction = 'INBOUND', company_role = 'THIRD_PARTY'"
                + " WHERE id = ?", cteId);

        maintenance.reparseAll();

        assertThat(jdbc.queryForMap("SELECT direction, company_role, metadata_version FROM fiscal_documents WHERE id = ?", cteId))
                .containsEntry("direction", "INBOUND").containsEntry("company_role", "THIRD_PARTY");
    }

    @Test
    void aCopiedCteThatStaysRecipientKeepsTheDirectionOfTheOldModel() {
        // E3 only the recipient (the taker is the sender, toma3 = 0); the old model showed it INBOUND (D-03)
        upload(e3, NsuXmls.cte("57", E2, E1, E3, "0", null, ISSUED, 93, List.of()));
        String cteId = jdbc.queryForObject("SELECT id FROM fiscal_documents WHERE company_id = ? AND document_type = 'CTE'",
                String.class, e3.toString());
        jdbc.update("UPDATE fiscal_documents SET metadata_version = 0, direction = 'INBOUND', cte_type = NULL WHERE id = ?", cteId);

        maintenance.reparseAll();

        assertThat(jdbc.queryForMap("SELECT metadata_version, direction, company_role, cte_type FROM fiscal_documents WHERE id = ?",
                cteId)).containsEntry("direction", "INBOUND").containsEntry("company_role", "RECIPIENT")
                .containsEntry("cte_type", "0").satisfies(row -> assertThat(((Number) row.get("metadata_version")).intValue()).isZero());
        assertThat(jdbc.queryForObject("SELECT kept_legacy_direction FROM cte_reparse_status WHERE document_id = ?", Boolean.class,
                cteId)).isTrue();
        assertThat(queries.detail(UUID.fromString(cteId)).parsed()).isTrue();
        assertThat(maintenance.reparseAll()).isEmpty();
    }
}
