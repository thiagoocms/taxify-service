package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.IssuePeriod;
import br.com.cshub.taxify.domain.capture.CaptureCompletenessRules;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.mapper.fiscaldocument.LegacySourceNames;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * As consultas de leitura do painel da captura (CP-RN-14): projeções sem entidade, um número fixo de consultas por
 * requisição, que não cresce com o número de empresas. Todas parametrizadas. As consultas "da página" recebem só os ids
 * das empresas da página. Nunca lê {@code last_detail}.
 */
@Repository
public class CapturePanelRepository {

    private final NamedParameterJdbcTemplate jdbc;

    private final FiscalDocumentReads reads;

    public CapturePanelRepository(DataSource dataSource, FiscalDocumentReads reads) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
        this.reads = reads;
    }

    /** Uma empresa do escopo com o controle da SIEG, da SEFAZ (NF-e e CT-e; o do CT-e em UTC) e do ADN (passo 1). */
    public record CompanyRow(UUID companyId, String name, boolean active, String uf, UUID firmId, String firmName,
                             String document, boolean siegRow, LocalDateTime lastAttemptAt, int receivedTotalSieg,
                             int receivedImported, LocalDateTime receivedCheckedAt, Integer issuedTotalSieg,
                             Integer issuedImported, LocalDateTime issuedCheckedAt, LocalDate windowFrom, LocalDate windowTo,
                             LocalDate receivedEventsOn, LocalDate issuedEventsOn, LocalDate serviceInvoicesOn,
                             String receivedPrevMonth, Integer receivedPrevTotalSieg, Integer receivedPrevImported,
                             String issuedPrevMonth, Integer issuedPrevTotalSieg, Integer issuedPrevImported,
                             boolean sefazRow, LocalDateTime sefazLastRunAt, String sefazLastStatus, LocalDateTime sefazNextQueryAt,
                             boolean adnRow, LocalDateTime adnLastRunAt, String adnLastStatus, LocalDateTime adnNextQueryAt,
                             Integer receivedStoredAnySource, Integer issuedStoredAnySource,
                             boolean cteRow, Instant cteLastRunAt, String cteLastStatus, Instant cteNextQueryAt,
                             Long sefazUltNsu, Long sefazMaxNsu, Long cteUltNsu, Long cteMaxNsu) {
    }

    /** Uma linha da fila SIEG da plataforma (passo 3): o que a ordem do agendador usa. */
    public record QueueRow(UUID controlId, UUID companyId, UUID firmId, LocalDateTime lastAttemptAt,
                           LocalDateTime receivedCheckedAt, LocalDateTime issuedCheckedAt) {

        /** A verificação real: a mais antiga das duas; nula enquanto um dos lados nunca foi verificado. */
        public LocalDateTime verifiedAt() {
            if (issuedCheckedAt == null || receivedCheckedAt == null) {
                return null;
            }
            return issuedCheckedAt.isBefore(receivedCheckedAt) ? issuedCheckedAt : receivedCheckedAt;
        }
    }

    public record CertificateRow(UUID companyId, UUID firmId, String document, LocalDateTime validUntil) {
    }

    public record StageRow(UUID companyId, String stage, String lastOutcome, LocalDateTime lastOutcomeAt,
                           LocalDateTime lastSuccessAt, LocalDateTime lastFailureAt, String failureCode, String providerStatus,
                           String warningCode, Integer warningCount, int consecutiveFailures) {
    }

    /**
     * {@code service}: an NFS-e (otherwise an NF-e, NFC-e or CT-e); {@code source}: the legacy name (SEFAZ_DIST, ADN);
     * {@code cte}/{@code sourceKey}: a CT-e and its origin as stored (SIEG, SEFAZ_DFE, UPLOAD - CTD-RN-21).
     */
    public record LastNoteRow(UUID companyId, boolean service, String source, LocalDateTime at, boolean cte, String sourceKey) {
    }

    public record RecoveryRow(UUID companyId, LocalDate periodStart) {
    }

    private static final String COMPANY_SELECT = "SELECT c.id, c.name, c.active, c.uf, c.accounting_firm_id, af.name AS firm_name,"
            + " d.number AS document,"
            + " x.id AS x_id, x.last_attempt_at,"
            + " x.received_events_checked_on, x.issued_events_checked_on, x.service_invoices_checked_on,"
            + " sd.id AS sd_id, sd.last_run_at AS sd_last_run_at, sd.last_status AS sd_last_status, sd.next_query_at AS sd_next_query_at,"
            + " na.id AS na_id, na.last_run_at AS na_last_run_at, na.last_status AS na_last_status, na.next_query_at AS na_next_query_at,"
            + " sc.id AS sc_id, sc.last_run_at AS sc_last_run_at, sc.last_status AS sc_last_status, sc.next_query_at AS sc_next_query_at,"
            + " sd.ult_nsu AS sd_ult_nsu, sd.max_nsu AS sd_max_nsu, sc.ult_nsu AS sc_ult_nsu, sc.max_nsu AS sc_max_nsu"
            + " FROM companies c"
            + " JOIN accounting_firms af ON af.id = c.accounting_firm_id"
            + " LEFT JOIN documents d ON d.id = c.document_id"
            + " LEFT JOIN fiscal_xml_sync_control x ON x.company_id = c.id AND x.deleted = 0"
            + " LEFT JOIN sefaz_dist_control sd ON sd.company_id = c.id AND sd.deleted = 0"
            + " LEFT JOIN nfse_adn_control na ON na.company_id = c.id AND na.deleted = 0"
            + " LEFT JOIN sefaz_cte_dist_control sc ON sc.company_id = c.id AND sc.deleted = 0"
            + " WHERE c.deleted = 0";

    /** The SIEG NF-e counts per side and month (FD-RN-32) of the companies of the same scope - one query. */
    private static final String COUNTS_SELECT = "SELECT p.company_id, p.side, p.period_month, p.window_start, p.window_end,"
            + " p.provider_total, p.imported_total, p.imported_counted_at, p.stored_any_source_total, p.closed_at"
            + " FROM capture_period_counts p JOIN companies c ON c.id = p.company_id"
            + " JOIN fiscal_xml_sync_control x ON x.company_id = c.id AND x.deleted = 0"
            + " WHERE c.deleted = 0 AND p.deleted = 0 AND p.channel = 'SIEG' AND p.document_type = 'NFE'";

    /** One row of {@code capture_period_counts} as the panel reads it. */
    record CountRow(String side, YearMonth month, LocalDate windowStart, LocalDate windowEnd, Integer providerTotal,
                    int importedTotal, LocalDateTime importedCountedAt, Integer storedAnySource, LocalDateTime closedAt) {

        boolean hasWindow() {
            return windowStart != null;
        }
    }

    /**
     * As empresas não excluídas do escopo: do escritório {@code firmId} (null = todos), da carteira do usuário
     * {@code portfolioUserId} (null = sem carteira - o filtro vai na consulta, CP-RN-01), ou só {@code companyId}. Os
     * contadores da SIEG vêm de {@code capture_period_counts} (uma consulta a mais, no mesmo escopo), lidos como as
     * colunas antigas de {@code fiscal_xml_sync_control}: o mês mais recente verificado de cada lado, a janela do mês
     * mais recente e o último mês fechado (CaptureCounts).
     */
    public List<CompanyRow> companies(UUID firmId, UUID portfolioUserId, UUID companyId) {
        ScopeSql scopeSql = scope(firmId, portfolioUserId, companyId);
        String scope = scopeSql.sql();
        MapSqlParameterSource params = scopeSql.params();
        Map<UUID, List<CountRow>> counts = new HashMap<>();
        jdbc.query(COUNTS_SELECT + scope, params, (ResultSet rs) -> {
            String month = rs.getString("period_month");
            counts.computeIfAbsent(uuid(rs, "company_id"), id -> new ArrayList<>()).add(new CountRow(rs.getString("side"),
                    month == null ? null : YearMonth.parse(month.strip()), date(rs, "window_start"), date(rs, "window_end"),
                    integer(rs, "provider_total"), intOf(rs, "imported_total"), time(rs, "imported_counted_at"),
                    integer(rs, "stored_any_source_total"), time(rs, "closed_at")));
        });
        return jdbc.query(COMPANY_SELECT + scope, params, (rs, i) -> {
            UUID id = uuid(rs, "id");
            boolean siegRow = rs.getString("x_id") != null;
            List<CountRow> rows = siegRow ? counts.getOrDefault(id, List.of()) : List.of();
            CountRow received = current(rows, "RECEIVED");
            CountRow issued = current(rows, "ISSUED");
            CountRow receivedPrev = previous(rows, "RECEIVED");
            CountRow issuedPrev = previous(rows, "ISSUED");
            CountRow window = rows.stream().filter(CountRow::hasWindow).max(Comparator.comparing(CountRow::month)).orElse(null);
            return new CompanyRow(
                    id, rs.getString("name"), !Boolean.FALSE.equals(bool(rs, "active")), rs.getString("uf"),
                    uuid(rs, "accounting_firm_id"), rs.getString("firm_name"), rs.getString("document"),
                    siegRow, time(rs, "last_attempt_at"),
                    received == null || received.providerTotal() == null ? 0 : received.providerTotal(),
                    received == null ? 0 : received.importedTotal(), received == null ? null : received.importedCountedAt(),
                    issued == null ? null : issued.providerTotal(), issued == null ? null : issued.importedTotal(),
                    issued == null ? null : issued.importedCountedAt(),
                    window == null ? null : window.windowStart(), window == null ? null : window.windowEnd(),
                    date(rs, "received_events_checked_on"), date(rs, "issued_events_checked_on"), date(rs, "service_invoices_checked_on"),
                    monthOf(receivedPrev), receivedPrev == null ? null : receivedPrev.providerTotal(),
                    receivedPrev == null ? null : receivedPrev.importedTotal(),
                    monthOf(issuedPrev), issuedPrev == null ? null : issuedPrev.providerTotal(),
                    issuedPrev == null ? null : issuedPrev.importedTotal(),
                    rs.getString("sd_id") != null, time(rs, "sd_last_run_at"), rs.getString("sd_last_status"), time(rs, "sd_next_query_at"),
                    rs.getString("na_id") != null, time(rs, "na_last_run_at"), rs.getString("na_last_status"), time(rs, "na_next_query_at"),
                    received == null ? null : received.storedAnySource(), issued == null ? null : issued.storedAnySource(),
                    rs.getString("sc_id") != null, utcInstant(rs, "sc_last_run_at"), rs.getString("sc_last_status"),
                    utcInstant(rs, "sc_next_query_at"), nsu(rs, "sd_ult_nsu"), nsu(rs, "sd_max_nsu"), nsu(rs, "sc_ult_nsu"),
                    nsu(rs, "sc_max_nsu"));
        });
    }

    /** The scope's {@code AND ...} clauses over {@code companies c} and their parameters. */
    private record ScopeSql(String sql, MapSqlParameterSource params) {
    }

    private static ScopeSql scope(UUID firmId, UUID portfolioUserId, UUID companyId) {
        StringBuilder scope = new StringBuilder();
        MapSqlParameterSource params = new MapSqlParameterSource();
        if (firmId != null) {
            scope.append(" AND c.accounting_firm_id = :firmId");
            params.addValue("firmId", firmId.toString());
        }
        if (portfolioUserId != null) {
            scope.append(" AND EXISTS (SELECT 1 FROM users_companies uc WHERE uc.company_id = c.id AND uc.user_id = :userId"
                    + " AND uc.deleted = 0)");
            params.addValue("userId", portfolioUserId.toString());
        }
        if (companyId != null) {
            scope.append(" AND c.id = :companyId");
            params.addValue("companyId", companyId.toString());
        }
        return new ScopeSql(scope.toString(), params);
    }

    // ------------------------------------------------------------------ completeness (spec 2026-11-30)

    /**
     * The window of a month of the NF-e row (CMP-RN-02): its own, or - a closed month without one - the whole month. A
     * month still open without a window has none (CMP-RN-14).
     */
    private static final String WINDOW_START = "COALESCE(p.window_start, CASE WHEN p.closed_at IS NOT NULL"
            + " THEN STR_TO_DATE(CONCAT(p.period_month, '-01'), '%Y-%m-%d') END)";
    private static final String WINDOW_END = "COALESCE(p.window_end, CASE WHEN p.closed_at IS NOT NULL"
            + " THEN LAST_DAY(STR_TO_DATE(CONCAT(p.period_month, '-01'), '%Y-%m-%d')) END)";
    private static final String TYPES = "('NFE', 'NFCE', 'CTE', 'NFSE')";
    /** V91_23: (company_id, document_type, issue_date, company_role, deleted) - the completeness counts. */
    private static final String COMPLETENESS_INDEX = "idx_fd_company_type_issue_role";

    /**
     * The SIEG counts of the types NF-e, NFC-e, CT-e and NFS-e of the given months of the scope's companies (one query):
     * the totals to compare with and the windows they were counted in.
     */
    public ProviderCounts providerCounts(UUID firmId, UUID portfolioUserId, UUID companyId, Collection<YearMonth> months) {
        ScopeSql scope = scope(firmId, portfolioUserId, companyId);
        scope.params().addValue("months", months.stream().map(YearMonth::toString).toList());
        Map<UUID, List<CaptureCompletenessRules.ProviderCount>> result = new HashMap<>();
        LocalDateTime[] countersAt = new LocalDateTime[1];
        jdbc.query("SELECT p.company_id, p.document_type, p.side, p.period_month, " + WINDOW_START + " AS win_from, " + WINDOW_END
                        + " AS win_to, p.provider_total, p.provider_counted_at, p.closed_at,"
                        + " (SELECT MAX(built_at) FROM capture_count_state) AS counters_at"
                        + " FROM capture_period_counts p JOIN companies c ON c.id = p.company_id"
                        + " JOIN fiscal_xml_sync_control x ON x.company_id = c.id AND x.deleted = 0"
                        + " WHERE c.deleted = 0 AND p.deleted = 0 AND p.channel = 'SIEG' AND p.period_month IN (:months)"
                        + " AND p.document_type IN " + TYPES + scope.sql(),
                scope.params(), (ResultSet rs) -> {
                    CaptureCompletenessRules.ProviderCount count = new CaptureCompletenessRules.ProviderCount(
                            CaptureCompletenessRules.Type.valueOf(rs.getString("document_type")), sideOf(rs.getString("side")),
                            YearMonth.parse(rs.getString("period_month").strip()), date(rs, "win_from"), date(rs, "win_to"),
                            integer(rs, "provider_total"), time(rs, "provider_counted_at"), time(rs, "closed_at") != null);
                    result.computeIfAbsent(uuid(rs, "company_id"), id -> new ArrayList<>()).add(count);
                    countersAt[0] = time(rs, "counters_at");
                });
        return new ProviderCounts(result, countersAt[0]);
    }

    /** The counts per company and when the day counters were last built (null = never; they are not read then). */
    public record ProviderCounts(Map<UUID, List<CaptureCompletenessRules.ProviderCount>> byCompany, LocalDateTime countersAt) {
    }

    /** What the day counters hold for the windows, and the companies whose counters could not be rebuilt (counted live by the caller). */
    public record CounterRead(List<WindowCount> counts, Set<UUID> stale) {
    }

    /**
     * The same counts as {@link #presents} from {@code fiscal_document_day_counts} (CMP-RN-12): a sum of a few day rows per company, and in
     * the same statement the companies in {@code capture_count_stale}. One statement, whatever the number of companies.
     */
    public CounterRead presentsFromCounters(List<WindowCompanies> windows) {
        StringBuilder sql = new StringBuilder("(SELECT -1 AS w, company_id, 'NFE' AS document_type, 'X' AS company_role, 0 AS n"
                + " FROM capture_count_stale)");
        MapSqlParameterSource params = new MapSqlParameterSource();
        for (int i = 0; i < windows.size(); i++) {
            CaptureCompletenessRules.Span span = windows.get(i).span();
            sql.append(" UNION ALL (SELECT ").append(i).append(" AS w, company_id, document_type, company_role, SUM(total) AS n"
                    + " FROM fiscal_document_day_counts WHERE company_id IN (:ids").append(i).append(") AND sieg_day >= :from").append(i)
                    .append(" AND sieg_day <= :to").append(i).append(" GROUP BY company_id, document_type, company_role)");
            params.addValue("ids" + i, ids(windows.get(i).companyIds()));
            params.addValue("from" + i, span.from());
            params.addValue("to" + i, span.to());
        }
        List<WindowCount> counts = new ArrayList<>();
        Set<UUID> stale = new HashSet<>();
        jdbc.query(sql.toString(), params, (ResultSet rs) -> {
            if (rs.getInt("w") < 0) {
                stale.add(uuid(rs, "company_id"));
                return;
            }
            counts.add(new WindowCount(rs.getInt("w"), uuid(rs, "company_id"),
                    CaptureCompletenessRules.Type.valueOf(rs.getString("document_type")), roleOf(rs.getString("company_role")),
                    rs.getLong("n")));
        });
        return new CounterRead(counts, stale);
    }

    /** One window of SIEG days and the companies whose count was made in it (CMP-RN-02). */
    public record WindowCompanies(CaptureCompletenessRules.Span span, Collection<UUID> companyIds) {
    }

    /** What one company holds in a window: the documents of a type and role (any origin and status, not deleted). */
    public record WindowCount(int window, UUID companyId, CaptureCompletenessRules.Type type, CaptureCompletenessRules.Role role,
                              long count) {
    }

    /**
     * What Taxify holds (CMP-RN-01, 02, 12): per window of SIEG days - from SIEG's day start to the end of the covered day, in
     * the notes' own local time ({@link IssuePeriod}) - and company, the documents counted by type and role. One grouped count
     * per window (in practice the month's and the closed month's) and group of at most 40 companies, each over
     * {@code idx_fd_company_type_issue_role} (forced) with the whole window as a range: the cost follows the notes of the
     * months, never the history of each company (incident of 04/12: the whole portfolio in one IN made the optimizer pick
     * the unique key and read every company's history).
     */
    public List<WindowCount> presents(List<WindowCompanies> windows) {
        // incident of 04/12: one statement per window and group of at most 40 companies (FiscalDocumentReads), with the
        // index forced when it exists and the statement timeout - never the whole portfolio in one IN
        String hint = reads.forceIndex(COMPLETENESS_INDEX);
        return reads.read(call -> {
            List<WindowCount> result = new ArrayList<>();
            for (int i = 0; i < windows.size(); i++) {
                CaptureCompletenessRules.Span span = windows.get(i).span();
                int window = i;
                for (List<UUID> batch : FiscalDocumentReads.batches(windows.get(i).companyIds())) {
                    result.addAll(call.jdbc().query("SELECT company_id, document_type, company_role, COUNT(*) AS n FROM fiscal_documents"
                                    + hint + " WHERE company_id IN (:ids) AND document_type IN " + TYPES + " AND deleted = 0"
                                    + " AND issue_date >= :from AND issue_date < :to GROUP BY company_id, document_type, company_role",
                            new MapSqlParameterSource("ids", ids(batch)).addValue("from", IssuePeriod.siegStart(span.from()))
                                    .addValue("to", IssuePeriod.siegEndExclusive(span.to())),
                            (rs, row) -> new WindowCount(window, uuid(rs, "company_id"),
                                    CaptureCompletenessRules.Type.valueOf(rs.getString("document_type")),
                                    roleOf(rs.getString("company_role")), rs.getLong("n"))));
                }
            }
            return result;
        });
    }

    /** What the detail knows of one window: the distinct documents of each origin and those SIEG delivered in any mode. */
    public record WindowOrigins(int window, CaptureCompletenessRules.Type type, CaptureCompletenessRules.Role role,
                                Map<CaptureCompletenessRules.Origin, Integer> byOrigin, int siegAny) {
    }

    /**
     * The detail's quebra por origem (CMP-RN-13) of one company, one statement for its windows: per type and role, the distinct
     * documents of each origin (a note with two origins counts in both) and those SIEG delivered in any mode (CMP-RN-09).
     */
    public List<WindowOrigins> origins(UUID companyId, List<CaptureCompletenessRules.Span> windows) {
        if (windows.isEmpty()) {
            return List.of();
        }
        StringBuilder sql = new StringBuilder();
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("companyId", companyId.toString());
        String hint = reads.forceIndex(COMPLETENESS_INDEX);
        for (int i = 0; i < windows.size(); i++) {
            sql.append(i == 0 ? "" : " UNION ALL ").append("(SELECT ").append(i).append(" AS w, d.document_type, d.company_role,")
                    .append(distinct("s.source = 'SIEG' AND s.retrieval_mode = 'PERIOD'", "sieg_period"))
                    .append(distinct("s.source = 'SIEG' AND s.retrieval_mode = 'NSU'", "sieg_nsu"))
                    .append(distinct("s.source = 'SEFAZ_DFE'", "sefaz")).append(distinct("s.source = 'NFSE_ADN'", "adn"))
                    .append(distinct("s.source = 'UPLOAD'", "upload"))
                    .append(distinct("s.source = 'STATE_PORTAL_PE'", "state_portal_pe"))
                    .append(distinct("s.source NOT IN ('SIEG', 'SEFAZ_DFE', 'NFSE_ADN', 'UPLOAD', 'STATE_PORTAL_PE')"
                            + " OR (s.source = 'SIEG' AND (s.retrieval_mode IS NULL OR s.retrieval_mode NOT IN ('PERIOD', 'NSU')))", "other"))
                    .append(" COUNT(DISTINCT CASE WHEN s.source = 'SIEG' THEN d.id END) AS sieg_any FROM fiscal_documents d")
                    .append(hint).append(" LEFT JOIN fiscal_document_sources s ON s.document_id = d.id WHERE d.company_id = :companyId"
                            + " AND d.document_type IN ").append(TYPES).append(" AND d.deleted = 0 AND d.issue_date >= :from").append(i)
                    .append(" AND d.issue_date < :to").append(i).append(" GROUP BY d.document_type, d.company_role)");
            params.addValue("from" + i, IssuePeriod.siegStart(windows.get(i).from()));
            params.addValue("to" + i, IssuePeriod.siegEndExclusive(windows.get(i).to()));
        }
        return reads.read(call -> call.jdbc().query(sql.toString(), params, (rs, i) -> {
            Map<CaptureCompletenessRules.Origin, Integer> by = new EnumMap<>(CaptureCompletenessRules.Origin.class);
            by.put(CaptureCompletenessRules.Origin.SIEG_PERIOD, rs.getInt("sieg_period"));
            by.put(CaptureCompletenessRules.Origin.SIEG_NSU, rs.getInt("sieg_nsu"));
            by.put(CaptureCompletenessRules.Origin.SEFAZ, rs.getInt("sefaz"));
            by.put(CaptureCompletenessRules.Origin.ADN, rs.getInt("adn"));
            by.put(CaptureCompletenessRules.Origin.UPLOAD, rs.getInt("upload"));
            by.put(CaptureCompletenessRules.Origin.STATE_PORTAL_PE, rs.getInt("state_portal_pe"));
            by.put(CaptureCompletenessRules.Origin.OTHER, rs.getInt("other"));
            return new WindowOrigins(rs.getInt("w"), CaptureCompletenessRules.Type.valueOf(rs.getString("document_type")),
                    roleOf(rs.getString("company_role")), by, rs.getInt("sieg_any"));
        }));
    }

    /** CMP-RN-14: the civil months' counts of one company (a month without a SIEG window) - the detail only. */
    public List<CaptureCompletenessRules.Present> civilMonthPresents(UUID companyId, Collection<YearMonth> months) {
        YearMonth first = months.stream().min(Comparator.naturalOrder()).orElseThrow();
        YearMonth last = months.stream().max(Comparator.naturalOrder()).orElseThrow();
        String hint = reads.forceIndex(COMPLETENESS_INDEX);
        return reads.read(call -> call.jdbc().query("SELECT DATE_FORMAT(issue_date, '%Y-%m') AS month, document_type, company_role, COUNT(*) AS n"
                        + " FROM fiscal_documents" + hint + " WHERE company_id = :companyId AND document_type IN " + TYPES
                        + " AND deleted = 0 AND issue_date >= :from AND issue_date < :to"
                        + " GROUP BY DATE_FORMAT(issue_date, '%Y-%m'), document_type, company_role",
                new MapSqlParameterSource().addValue("companyId", companyId.toString())
                        .addValue("from", first.atDay(1).atStartOfDay()).addValue("to", last.plusMonths(1).atDay(1).atStartOfDay()),
                (rs, i) -> new CaptureCompletenessRules.Present(
                        CaptureCompletenessRules.Type.valueOf(rs.getString("document_type")), null,
                        YearMonth.parse(rs.getString("month")), roleOf(rs.getString("company_role")), rs.getLong("n"))));
    }

    private static String distinct(String condition, String alias) {
        return " COUNT(DISTINCT CASE WHEN " + condition + " THEN d.id END) AS " + alias + ",";
    }

    private static CaptureCompletenessRules.Side sideOf(String side) {
        return "ISSUED".equals(side) ? CaptureCompletenessRules.Side.ISSUED : CaptureCompletenessRules.Side.RECEIVED;
    }

    private static CaptureCompletenessRules.Role roleOf(String role) {
        return switch (role == null ? "" : role) {
            case "ISSUER" -> CaptureCompletenessRules.Role.ISSUER;
            case "RECIPIENT" -> CaptureCompletenessRules.Role.RECIPIENT;
            default -> CaptureCompletenessRules.Role.OTHER;
        };
    }

    /** The side's latest month written by a sync (CaptureCounts#current). */
    private static CountRow current(List<CountRow> rows, String side) {
        return rows.stream().filter(row -> side.equals(row.side()) && row.hasWindow())
                .max(Comparator.comparing(CountRow::month)).orElse(null);
    }

    /** The side's latest closed month with a count (CaptureCounts#previous). */
    private static CountRow previous(List<CountRow> rows, String side) {
        return rows.stream().filter(row -> side.equals(row.side()) && row.closedAt() != null && row.providerTotal() != null)
                .max(Comparator.comparing(CountRow::month)).orElse(null);
    }

    private static String monthOf(CountRow row) {
        return row == null ? null : row.month().toString();
    }

    /**
     * A fila SIEG da plataforma inteira (passo 3), como o agendador a lê ({@code findAllWithCompany}: linhas de controle
     * não excluídas, de qualquer empresa) - quem tem direito e passa pelo bloqueio é filtrado em memória. A última
     * verificação de cada lado vem de {@code capture_period_counts}.
     */
    public List<QueueRow> queue() {
        return jdbc.query("SELECT x.id, x.company_id, c.accounting_firm_id, x.last_attempt_at, r.checked_at AS received_checked_at,"
                        + " i.checked_at AS issued_checked_at FROM fiscal_xml_sync_control x JOIN companies c ON c.id = x.company_id"
                        + " LEFT JOIN (SELECT company_id, MAX(imported_counted_at) AS checked_at FROM capture_period_counts"
                        + "            WHERE deleted = 0 AND channel = 'SIEG' AND document_type = 'NFE' AND side = 'RECEIVED' GROUP BY company_id) r"
                        + "        ON r.company_id = x.company_id"
                        + " LEFT JOIN (SELECT company_id, MAX(imported_counted_at) AS checked_at FROM capture_period_counts"
                        + "            WHERE deleted = 0 AND channel = 'SIEG' AND document_type = 'NFE' AND side = 'ISSUED' GROUP BY company_id) i"
                        + "        ON i.company_id = x.company_id"
                        + " WHERE x.deleted = 0",
                new MapSqlParameterSource(), (rs, i) -> new QueueRow(uuid(rs, "id"), uuid(rs, "company_id"),
                        uuid(rs, "accounting_firm_id"), time(rs, "last_attempt_at"), time(rs, "received_checked_at"),
                        time(rs, "issued_checked_at")));
    }

    /** Os certificados A1 (não excluídos) do escritório, ou de todos - a raiz do CNPJ é casada em memória. */
    public List<CertificateRow> certificates(UUID firmId) {
        StringBuilder sql = new StringBuilder("SELECT cc.company_id, c.accounting_firm_id, d.number, cc.valid_until"
                + " FROM company_certificates cc JOIN companies c ON c.id = cc.company_id"
                + " LEFT JOIN documents d ON d.id = c.document_id WHERE cc.deleted = 0");
        MapSqlParameterSource params = new MapSqlParameterSource();
        if (firmId != null) {
            sql.append(" AND c.accounting_firm_id = :firmId");
            params.addValue("firmId", firmId.toString());
        }
        return jdbc.query(sql.toString(), params, (rs, i) -> new CertificateRow(uuid(rs, "company_id"),
                uuid(rs, "accounting_firm_id"), rs.getString("number"), time(rs, "valid_until")));
    }

    /** O resultado das etapas das empresas do escritório, ou de todas. */
    public List<StageRow> stages(UUID firmId) {
        StringBuilder sql = new StringBuilder("SELECT s.company_id, s.stage, s.last_outcome, s.last_outcome_at, s.last_success_at,"
                + " s.last_failure_at, s.failure_code, s.provider_status, s.warning_code, s.warning_count, s.consecutive_failures"
                + " FROM capture_stage_status s");
        MapSqlParameterSource params = new MapSqlParameterSource();
        if (firmId != null) {
            sql.append(" JOIN companies c ON c.id = s.company_id WHERE s.deleted = 0 AND c.accounting_firm_id = :firmId");
            params.addValue("firmId", firmId.toString());
        } else {
            sql.append(" WHERE s.deleted = 0");
        }
        return jdbc.query(sql.toString(), params, (rs, i) -> new StageRow(uuid(rs, "company_id"), rs.getString("stage"),
                rs.getString("last_outcome"), time(rs, "last_outcome_at"), time(rs, "last_success_at"),
                time(rs, "last_failure_at"), rs.getString("failure_code"), rs.getString("provider_status"),
                rs.getString("warning_code"), integer(rs, "warning_count"), intOf(rs, "consecutive_failures")));
    }

    /**
     * Último documento gravado por origem, só das empresas da página - uma consulta em {@code fiscal_documents}
     * (índice idx_fd_company_type_source_created): NF-e, NFC-e e CT-e de um lado, NFS-e do outro, como as duas tabelas
     * antigas; a origem com o nome de antes (SEFAZ_DIST, ADN).
     */
    public List<LastNoteRow> lastDocuments(Collection<UUID> companyIds) {
        if (companyIds.isEmpty()) {
            return List.of();
        }
        return reads.read(call -> {
            List<LastNoteRow> result = new ArrayList<>();
            for (List<UUID> batch : FiscalDocumentReads.batches(companyIds)) {
                result.addAll(call.jdbc().query("SELECT company_id, document_type, source_system, MAX(created_date) AS at FROM fiscal_documents"
                                + " WHERE company_id IN (:ids) AND document_type IN ('NFE', 'NFCE', 'CTE', 'NFSE')"
                                + " GROUP BY company_id, document_type, source_system",
                        new MapSqlParameterSource("ids", ids(batch)),
                        (rs, i) -> new LastNoteRow(uuid(rs, "company_id"), "NFSE".equals(rs.getString("document_type")),
                                LegacySourceNames.toLegacyName(DocumentSourceKey.of(rs.getString("source_system"))), time(rs, "at"),
                                "CTE".equals(rs.getString("document_type")), rs.getString("source_system"))));
            }
            return result;
        });
    }

    /** Meses bloqueados ainda em recuperação (tarefas PENDING) das empresas da página. */
    public List<RecoveryRow> openRecoveries(Collection<UUID> companyIds) {
        if (companyIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query("SELECT company_id, period_start FROM recovery_tasks WHERE deleted = 0 AND status = 'PENDING'"
                        + " AND company_id IN (:ids)",
                new MapSqlParameterSource("ids", ids(companyIds)),
                (rs, i) -> new RecoveryRow(uuid(rs, "company_id"), date(rs, "period_start")));
    }

    /** Nome dos usuários (de um escritório) que pediram "Sincronizar agora" - só para quem é do mesmo escritório. */
    public List<Object[]> userNames(Collection<String> userIds, UUID firmId) {
        if (userIds.isEmpty() || firmId == null) {
            return List.of();
        }
        return jdbc.query("SELECT id, name FROM users WHERE id IN (:ids) AND accounting_firm_id = :firmId",
                new MapSqlParameterSource("ids", userIds).addValue("firmId", firmId.toString()),
                (rs, i) -> new Object[]{rs.getString("id"), rs.getString("name")});
    }

    private static List<String> ids(Collection<UUID> companyIds) {
        return companyIds.stream().map(UUID::toString).toList();
    }

    private static UUID uuid(ResultSet rs, String column) throws SQLException {
        String value = rs.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    private static LocalDateTime time(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, LocalDateTime.class);
    }

    /** An instant kept in UTC ({@code sefaz_cte_dist_control}, CTD-RN-17). */
    private static Instant utcInstant(ResultSet rs, String column) throws SQLException {
        LocalDateTime value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static LocalDate date(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, LocalDate.class);
    }

    /** A NSU kept as the digits the authority sent (15 characters); null when absent or not a number. */
    private static Long nsu(ResultSet rs, String column) throws SQLException {
        String value = rs.getString(column);
        if (value == null || !value.strip().matches("\\d{1,18}")) {
            return null;
        }
        return Long.parseLong(value.strip());
    }

    private static Integer integer(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static int intOf(ResultSet rs, String column) throws SQLException {
        return rs.getInt(column);
    }

    private static Boolean bool(ResultSet rs, String column) throws SQLException {
        boolean value = rs.getBoolean(column);
        return rs.wasNull() ? null : value;
    }
}
