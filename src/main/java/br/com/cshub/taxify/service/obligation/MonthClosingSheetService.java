package br.com.cshub.taxify.service.obligation;

import br.com.cshub.taxify.common.DocumentNumbers;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fronteira.EfiscoExtract;
import br.com.cshub.taxify.domain.obligation.ObligationType;
import br.com.cshub.taxify.dto.assessment.TaxAssessmentDTO;
import br.com.cshub.taxify.dto.assessment.TaxEstimateDTO;
import br.com.cshub.taxify.dto.fronteira.FronteiraDTOs;
import br.com.cshub.taxify.dto.obligation.MonthClosingDTOs;
import br.com.cshub.taxify.enumerated.TaxRegime;
import br.com.cshub.taxify.mapper.MonthClosingMapper;
import br.com.cshub.taxify.repository.EfiscoExtractRepository;
import br.com.cshub.taxify.service.assessment.TaxAssessmentService;
import br.com.cshub.taxify.service.fronteira.FronteiraService;
import br.com.cshub.taxify.service.retention.RetentionCalculator;
import br.com.cshub.taxify.service.retention.RetentionCalculator.Nature;
import br.com.cshub.taxify.service.retention.RetentionCalculator.Retention;
import br.com.cshub.taxify.service.retention.RetentionCalculator.Tax;
import br.com.cshub.taxify.validation.CompanyValidation;
import br.com.cshub.taxify.validation.MonthClosingValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The sheet of a company (FM-RN-10 to FM-RN-14): its obligations of the competence with the source and the rule in words,
 * and the blocks of values the analyst types in the official portals - each one only reads what Taxify already has
 * (the assessment, the retentions, the e-Fisco extract) and carries its origin and the calculation memory. Nothing is
 * calculated here that the origin does not already calculate. IRPJ and CSLL of the Presumido are not shown (P-FM-13) and the
 * revenue code of the Fronteira's DAE is not shown (P-FM-14).
 */
@Service
public class MonthClosingSheetService {

    private static final Logger log = LoggerFactory.getLogger(MonthClosingSheetService.class);

    static final String ORIGIN_ASSESSMENT = "ASSESSMENT";
    static final String ORIGIN_RETENTIONS = "RETENTIONS";
    static final String ORIGIN_EFISCO = "EFISCO_EXTRACT";
    private static final String STATE_WITH_FRONTEIRA = "PE";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final MonthClosingAccess access;
    private final MonthClosingValidation validation;
    private final CompanyValidation companyValidation;
    private final ObligationLineService lineService;
    private final TaxAssessmentService assessmentService;
    private final RetentionCalculator retentionCalculator;
    private final EfiscoExtractRepository extractRepository;
    private final FronteiraService fronteiraService;
    private final MonthClosingMapper mapper;
    private final MessageService messageService;

    public MonthClosingSheetService(MonthClosingAccess access, MonthClosingValidation validation, CompanyValidation companyValidation,
                                    ObligationLineService lineService, TaxAssessmentService assessmentService,
                                    RetentionCalculator retentionCalculator, EfiscoExtractRepository extractRepository,
                                    FronteiraService fronteiraService, MonthClosingMapper mapper, MessageService messageService) {
        this.access = access;
        this.validation = validation;
        this.companyValidation = companyValidation;
        this.lineService = lineService;
        this.assessmentService = assessmentService;
        this.retentionCalculator = retentionCalculator;
        this.extractRepository = extractRepository;
        this.fronteiraService = fronteiraService;
        this.mapper = mapper;
        this.messageService = messageService;
    }

    public MonthClosingDTOs.Sheet sheet(UUID companyId, String competenceText) {
        access.requireEnabled();
        YearMonth competence = validation.competenceOrPrevious(competenceText);
        Company company = companyValidation.checkExist(companyId);
        ObligationLineService.Result result = lineService.linesOf(List.of(company), competence);
        TaxAssessmentDTO assessment = assessmentService.assess(companyId, competence.toString());
        TaxRegime regime = assessment.taxRegime();

        MonthClosingDTOs.Blocks blocks = new MonthClosingDTOs.Blocks(
                regime == TaxRegime.SIMPLES_NACIONAL ? simples(company, assessment, competence) : null,
                retentions(company, competence),
                regime == TaxRegime.LUCRO_PRESUMIDO ? presumido(assessment, result) : null,
                hasStateRegistrationIn(company, STATE_WITH_FRONTEIRA) ? fronteira(company, competence) : null);
        return new MonthClosingDTOs.Sheet(competence.toString(), result.holidaysLoaded(), holidaysWarning(result), company.getId(),
                company.getName(), company.getDocument() == null ? null : DocumentNumbers.onlyDigits(company.getDocument().getNumber()),
                regime, assessment.alerts().stream().map(alert -> alert.code()).toList(),
                assessment.closing() == null ? null : assessment.closing().status(), MonthClosingDTOs.money(assessment.totalTaxes()),
                result.lines().getOrDefault(companyId, List.of()).stream().map(mapper::toSheetObligation).toList(), blocks);
    }

    // ------------------------------------------------------------------ blocks

    /** FM-RN-10: the assessment's DAS lines and the ISS withheld on the services provided, with the fixed preview warning. */
    private MonthClosingDTOs.Block simples(Company company, TaxAssessmentDTO assessment, YearMonth competence) {
        List<MonthClosingDTOs.BlockLine> lines = new ArrayList<>();
        String rbt12 = assessment.rbt12() == null ? "" : " RBT12 R$ " + MonthClosingDTOs.money(assessment.rbt12())
                + (assessment.rbt12Proportional() ? " (proporcional)." : ".");
        for (TaxEstimateDTO tax : assessment.taxes()) {
            if (tax.code().startsWith("DAS")) {
                lines.add(new MonthClosingDTOs.BlockLine(tax.label(), MonthClosingDTOs.money(tax.base()), MonthClosingDTOs.percent(tax.rate()),
                        MonthClosingDTOs.money(tax.amount()), (tax.note() == null ? "" : tax.note() + ".") + rbt12));
            }
        }
        List<Retention> iss = retentionCalculator.compute(List.of(company), competence).retentions().stream()
                .filter(retention -> retention.nature() == Nature.A_COMPENSAR && retention.tax() == Tax.ISS).toList();
        if (!iss.isEmpty()) {
            lines.add(new MonthClosingDTOs.BlockLine(messageService.getMessage("monthClosing.simples.iss.description"), null, null,
                    MonthClosingDTOs.money(total(iss)), messageService.getMessage("monthClosing.simples.iss.memo", String.valueOf(iss.size()))));
        }
        return new MonthClosingDTOs.Block(ORIGIN_ASSESSMENT, messageService.getMessage("monthClosing.simples.label"), lines,
                List.of(messageService.getMessage("monthClosing.simples.warning")));
    }

    /** FM-RN-11: the retentions to pay by DARF code, as the retentions screen calculates them; INSS without DARF. */
    private MonthClosingDTOs.Block retentions(Company company, YearMonth competence) {
        List<Retention> toPay = retentionCalculator.compute(List.of(company), competence).retentions().stream()
                .filter(retention -> retention.nature() == Nature.A_RECOLHER).toList();
        List<MonthClosingDTOs.BlockLine> lines = new ArrayList<>();
        addDarf(lines, "monthClosing.retentions.darf1708", toPay, Set.of(Tax.IRRF));
        addDarf(lines, "monthClosing.retentions.darf5952", toPay, Set.of(Tax.PIS, Tax.COFINS, Tax.CSLL));
        addDarf(lines, "monthClosing.retentions.inss", toPay, Set.of(Tax.INSS));
        if (lines.isEmpty()) {
            return null;
        }
        return new MonthClosingDTOs.Block(ORIGIN_RETENTIONS, messageService.getMessage("monthClosing.retentions.label"), lines,
                List.of(messageService.getMessage("monthClosing.retentions.warning")));
    }

    private void addDarf(List<MonthClosingDTOs.BlockLine> lines, String descriptionKey, List<Retention> toPay, Set<Tax> taxes) {
        List<Retention> group = toPay.stream().filter(retention -> taxes.contains(retention.tax())).toList();
        if (group.isEmpty()) {
            return;
        }
        LocalDate due = group.stream().map(Retention::dueDate).filter(Objects::nonNull).min(LocalDate::compareTo).orElse(null);
        String memo = messageService.getMessage("monthClosing.retentions.memo", String.valueOf(group.size()))
                + (due == null ? "" : " " + messageService.getMessage("monthClosing.dueOn", due.format(DAY)));
        lines.add(new MonthClosingDTOs.BlockLine(messageService.getMessage(descriptionKey), null, null, MonthClosingDTOs.money(total(group)),
                memo, due));
    }

    /** FM-RN-12: PIS and COFINS of the month as the assessment calculates them; IRPJ and CSLL stay out (P-FM-13). */
    private MonthClosingDTOs.Block presumido(TaxAssessmentDTO assessment, ObligationLineService.Result result) {
        List<MonthClosingDTOs.BlockLine> lines = assessment.taxes().stream()
                .filter(tax -> "PIS".equals(tax.code()) || "COFINS".equals(tax.code()))
                .map(tax -> new MonthClosingDTOs.BlockLine(tax.label() + revenueCodeText(result, tax.code()),
                        MonthClosingDTOs.money(tax.base()), MonthClosingDTOs.percent(tax.rate()), MonthClosingDTOs.money(tax.amount()),
                        tax.note() == null ? null : tax.note()))
                .toList();
        return new MonthClosingDTOs.Block(ORIGIN_ASSESSMENT, messageService.getMessage("monthClosing.presumido.label"), lines,
                List.of(messageService.getMessage("monthClosing.presumido.warning")));
    }

    /**
     * The revenue code of the catalog entry {@code DARF_<tax>} when the Fiscal confirmed it (FM-RN-12); nothing otherwise.
     */
    private static String revenueCodeText(ObligationLineService.Result result, String taxCode) {
        ObligationType type = result.typesInForce().get("DARF_" + taxCode);
        return type == null || type.getRevenueCode() == null ? "" : " (" + type.getRevenueCode() + ")";
    }

    /** FM-RN-13: the e-Fisco extract of the competence (due, paid, due date, number) and the adjusted guide; without it, the preview. */
    private MonthClosingDTOs.Block fronteira(Company company, YearMonth competence) {
        Optional<EfiscoExtract> extract = extractRepository.findByCompany_IdAndPeriodAndDeletedIsFalse(company.getId(), competence.toString());
        List<MonthClosingDTOs.BlockLine> lines = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        FronteiraDTOs.Report report = fronteiraReport(company, competence, warnings);
        if (extract.isPresent()) {
            EfiscoExtract found = extract.get();
            String memo = messageService.getMessage("monthClosing.fronteira.memo", String.valueOf(found.getExtractNumber()),
                    found.getDueDate() == null ? "-" : found.getDueDate().format(DAY));
            lines.add(new MonthClosingDTOs.BlockLine(messageService.getMessage("monthClosing.fronteira.aRecolher"), null, null,
                    MonthClosingDTOs.money(found.getIcmsARecolher()), memo, found.getDueDate()));
            lines.add(new MonthClosingDTOs.BlockLine(messageService.getMessage("monthClosing.fronteira.pago"), null, null,
                    MonthClosingDTOs.money(found.getIcmsPago()), memo, found.getDueDate()));
            if (report != null && report.summary() != null && report.summary().valorGuia() != null) {
                lines.add(new MonthClosingDTOs.BlockLine(messageService.getMessage("monthClosing.fronteira.guiaAjustada"), null, null,
                        MonthClosingDTOs.money(report.summary().valorGuia()), memo, found.getDueDate()));
            }
        } else {
            warnings.add(messageService.getMessage("monthClosing.fronteira.noExtract"));
            if (report != null && report.previaIcms() != null) {
                lines.add(new MonthClosingDTOs.BlockLine(messageService.getMessage("monthClosing.fronteira.previa"), null, null,
                        MonthClosingDTOs.money(report.previaIcms()), null));
            }
        }
        return new MonthClosingDTOs.Block(ORIGIN_EFISCO, messageService.getMessage("monthClosing.fronteira.label"), lines, warnings);
    }

    /** The Fronteira report is a secondary source: a failure in it leaves the extract's own numbers and a warning. */
    private FronteiraDTOs.Report fronteiraReport(Company company, YearMonth competence, List<String> warnings) {
        try {
            return fronteiraService.report(company.getId().toString(), competence.toString());
        } catch (RuntimeException e) {
            log.warn("month-closing.fronteira.unavailable company={} errorClass={}", company.getId(), e.getClass().getSimpleName());
            warnings.add(messageService.getMessage("monthClosing.fronteira.unavailable"));
            return null;
        }
    }

    // ------------------------------------------------------------------ helpers

    private String holidaysWarning(ObligationLineService.Result result) {
        if (result.holidaysLoaded()) {
            return null;
        }
        String years = result.holidayYears().stream().sorted().map(String::valueOf).collect(Collectors.joining(", "));
        return messageService.getMessage("monthClosing.holidays.notLoaded", years);
    }

    private static boolean hasStateRegistrationIn(Company company, String uf) {
        return company.getStateRegistrations().stream()
                .anyMatch(registration -> uf.equals(registration.getUf()) && !"ISENTO".equals(registration.getNumber()));
    }

    private static BigDecimal total(List<Retention> retentions) {
        return retentions.stream().map(Retention::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
