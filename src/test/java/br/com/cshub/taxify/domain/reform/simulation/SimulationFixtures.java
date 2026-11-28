package br.com.cshub.taxify.domain.reform.simulation;

import br.com.cshub.taxify.domain.reform.IbsCbsRateValues;
import br.com.cshub.taxify.enumerated.IbsCbsRateStatus;
import br.com.cshub.taxify.enumerated.OfficialTableSituation;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The fictitious cClassTrib table "TESTE v1" and the fictitious rates of section 10 of the spec 2026-11-28 (test
 * numbers, not the official table). 2026 is the real LAW row (CBS 0.9, IBS UF 0.1, IBS Mun 0).
 */
public final class SimulationFixtures {

    public static final ClassTableVersion TEST_V1 = new ClassTableVersion("TESTE v1", LocalDate.of(2026, 1, 1),
            "https://exemplo.test/tabela", OfficialTableSituation.OK, 10);
    public static final ClassTableVersion TEST_V1_STALE = new ClassTableVersion("TESTE v1", LocalDate.of(2026, 1, 1),
            "https://exemplo.test/tabela", OfficialTableSituation.STALE, 61);

    public static final IbsCbsRateValues RATE_2026 = rate(IbsCbsRateStatus.LAW, "0.9000", "0.1000", "0.0000");
    public static final IbsCbsRateValues RATE_2027 = rate(IbsCbsRateStatus.ESTIMATE, "8.8000", "0.1000", "0.0000");
    public static final IbsCbsRateValues RATE_2028 = rate(IbsCbsRateStatus.ESTIMATE, "8.0000", "1.0000", "0.5000");
    public static final IbsCbsRateValues RATE_2029 = rate(IbsCbsRateStatus.PENDING, "8.0000", null, null);

    private static final List<ClassCodeRow> ROWS = List.of(
            row("000", "000001", "2026-01-01", null, "0", "0", "Teste: integral"),
            row("000", "000002", "2026-01-01", null, "10", "10", "Teste: integral com redução indevida"),
            row("200", "200010", "2026-01-01", "2026-06-30", "40", "60", "Teste: redução A"),
            row("200", "200040", "2026-01-01", null, null, "60", "Teste: sem redução de IBS"),
            row("200", "200050", "2027-01-01", null, "40", "60", "Teste: começa em 2027"),
            row("410", "410001", "2026-01-01", null, null, null, "Teste: imunidade"));
    private static final Map<String, List<ClassCodeRow>> BY_CODE = ROWS.stream()
            .collect(Collectors.groupingBy(ClassCodeRow::classCode));

    private SimulationFixtures() {
    }

    /** The catalog with "TESTE v1" active (OK or STALE). */
    public static ClassCodeCatalog catalog(ClassTableVersion active) {
        return code -> BY_CODE.containsKey(code)
                ? ClassCodeLookup.found(active, active, BY_CODE.get(code))
                : ClassCodeLookup.unknown(active);
    }

    public static ClassCodeLookup lookup(String code) {
        return catalog(TEST_V1).lookup(code);
    }

    public static IbsCbsRateValues rate(IbsCbsRateStatus status, String cbs, String state, String municipal) {
        Function<String, BigDecimal> number = value -> value == null ? null : new BigDecimal(value);
        return new IbsCbsRateValues(status, number.apply(cbs), number.apply(state), number.apply(municipal),
                status == IbsCbsRateStatus.LAW ? "LC 214/2025: teste" : null,
                status == IbsCbsRateStatus.LAW ? "https://exemplo.test/lei" : null);
    }

    public static ClassCodeRow row(String cst, String code, String from, String to, String ibs, String cbs, String description) {
        return new ClassCodeRow(cst, "Teste: CST " + cst, code, description, LocalDate.parse(from),
                to == null ? null : LocalDate.parse(to), ibs == null ? null : new BigDecimal(ibs),
                cbs == null ? null : new BigDecimal(cbs));
    }
}
