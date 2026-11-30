package br.com.cshub.taxify.service.obligation;

import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.pendency.Pendency;
import br.com.cshub.taxify.enumerated.ObligationStatus;
import br.com.cshub.taxify.enumerated.PendencyType;
import br.com.cshub.taxify.service.pendency.PendencyFinder.Finding;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * The pendencies of the month closing (FM-RN-15), for the {@code PendencyFinder}: an obligation of the current or the
 * previous competence that is close to its deadline ({@code OBLIGATION_DUE_SOON}) or past it without a marking
 * ({@code OBLIGATION_OVERDUE}), one per (company, obligation, competence). They disappear on the next round when the line is
 * marked {@code DONE} or {@code NOT_APPLICABLE} (or paid at the source, for the Fronteira), because the finder no longer
 * reports them. Only for firms with the feature on (a blocked firm's routines do not run, so nothing is generated for it);
 * the same cap per type as the other findings. Titles and details carry the catalog name and the date, never a CNPJ or an amount.
 */
@Component
public class ObligationPendencies {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    /** The same cap per type and company as the other findings of the {@code PendencyFinder}. */
    static final int MAX_PER_TYPE = 200;

    private final MonthClosingAccess access;
    private final ObligationLineService lineService;
    private final Clock clock;

    public ObligationPendencies(MonthClosingAccess access, ObligationLineService lineService, Clock clock) {
        this.access = access;
        this.lineService = lineService;
        this.clock = clock;
    }

    public List<Finding> find(Company company) {
        if (company.getAccountingFirm() == null || !access.isEnabledForFirm(company.getAccountingFirm().getId())) {
            return List.of();
        }
        List<Finding> findings = new ArrayList<>();
        YearMonth current = YearMonth.now(clock);
        for (YearMonth competence : List.of(current.minusMonths(1), current)) {
            lineService.linesOf(List.of(company), competence).lines().getOrDefault(company.getId(), List.of()).stream()
                    .filter(line -> line.status() == ObligationStatus.OVERDUE || line.status() == ObligationStatus.DUE_SOON)
                    .limit(MAX_PER_TYPE)
                    .map(line -> finding(company, line))
                    .forEach(findings::add);
        }
        return findings;
    }

    private static Finding finding(Company company, ObligationLineService.Line line) {
        boolean overdue = line.status() == ObligationStatus.OVERDUE;
        PendencyType type = overdue ? PendencyType.OBLIGATION_OVERDUE : PendencyType.OBLIGATION_DUE_SOON;
        String key = type.name() + ":" + company.getId() + ":" + line.type().getCode() + ":" + line.competence();
        String due = line.dueDate().format(DAY);
        return new Finding(type, type.defaultSeverity, key, line.competence().toString(), Pendency.OBJECT_COMPANY,
                company.getId().toString(),
                (overdue ? "Obrigação vencida sem baixa" : "Obrigação perto do prazo") + " - " + line.type().getName(),
                (overdue ? "O prazo era " : "O prazo é ") + due + " (competência " + line.competence()
                        + "). Abra o Fechamento do mês e marque como feita, ou como não se aplica.");
    }
}
