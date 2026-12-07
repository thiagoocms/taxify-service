package br.com.cshub.taxify.mapper;

import br.com.cshub.taxify.common.AbstractMapper;
import br.com.cshub.taxify.common.CurrentFirmService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.RequestIds;
import br.com.cshub.taxify.domain.accountingfirm.AccountingFirm;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.dominioexport.DominioAccumulatorMapping;
import br.com.cshub.taxify.dto.dominioexport.DominioExportDtos.Accumulator;
import br.com.cshub.taxify.validation.CompanyValidation;
import org.springframework.stereotype.Component;

/**
 * The accumulator mapping and its DTO. A company in the body is resolved through {@link CompanyValidation#checkExist}:
 * another firm's company, or one outside the portfolio, is a 404 before anything is built (DOM-RN-26).
 */
@Component
public class DominioAccumulatorMapper extends AbstractMapper<DominioAccumulatorMapping, Accumulator> {

    private final CompanyValidation companyValidation;
    private final CurrentFirmService currentFirm;
    private final MessageService messages;

    public DominioAccumulatorMapper(CompanyValidation companyValidation, CurrentFirmService currentFirm, MessageService messages) {
        this.companyValidation = companyValidation;
        this.currentFirm = currentFirm;
        this.messages = messages;
    }

    @Override
    protected DominioAccumulatorMapping toEntity(Accumulator source) {
        Company company = source.companyId() == null || source.companyId().isBlank() ? null
                : companyValidation.checkExist(RequestIds.parse(source.companyId(), messages));
        AccountingFirm firm = company == null ? currentFirm.require() : company.getAccountingFirm();
        return new DominioAccumulatorMapping(firm, company, strip(source.entryCfop()), strip(source.accumulatorCode()));
    }

    @Override
    protected Accumulator toModel(DominioAccumulatorMapping source) {
        return toModel(source, true);
    }

    /** {@code effective}: the one that applies to the company asked for (the company's own prevails over the firm's). */
    public Accumulator toModel(DominioAccumulatorMapping source, boolean effective) {
        return new Accumulator(source.getId().toString(), source.getCompany() == null ? null : source.getCompany().getId().toString(),
                source.getScope(), source.getEntryCfop(), source.getAccumulatorCode(), effective);
    }

    @Override
    public void merge(DominioAccumulatorMapping source, DominioAccumulatorMapping target) {
        target.changeCode(source.getAccumulatorCode());
    }

    private static String strip(String value) {
        return value == null ? null : value.strip();
    }
}
