package br.com.cshub.taxify.service.assessment;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.dto.assessment.TaxAssessmentDTO;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.FiscalDocumentItemRepository;
import br.com.cshub.taxify.repository.FiscalPeriodClosingRepository;
import br.com.cshub.taxify.repository.GoodsInvoiceRepository;
import br.com.cshub.taxify.service.CompanyTaxRegimeService;
import br.com.cshub.taxify.validation.CompanyValidation;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The first sale note is only looked for when the company has no opening date (the opening date wins in the RBT12). */
class TaxAssessmentServiceFirstSaleTest {

    private final CompanyValidation companyValidation = mock(CompanyValidation.class);
    private final GoodsInvoiceRepository documentRepository = mock(GoodsInvoiceRepository.class);
    private final TaxAssessmentService service = new TaxAssessmentService(companyValidation, mock(CompanyRepository.class),
            new LiveAssessmentFigures(mock(FiscalDocumentItemRepository.class), documentRepository),
            mock(FiscalPeriodClosingRepository.class),
            mock(TenantAccessService.class), mock(MessageService.class), mock(CompanyTaxRegimeService.class), mock(ObjectMapper.class),
            new TaxAssessmentCache(), mock(org.springframework.transaction.PlatformTransactionManager.class));

    @Test
    void withAnOpeningDateTheHistoryIsNotScanned() {
        Company company = company(LocalDate.of(2026, 3, 10));

        TaxAssessmentDTO result = service.assess(company.getId(), "2026-10");

        verify(documentRepository, never()).firstOutboundByCompany(anyCollection());
        assertThat(result.rbt12Proportional()).isTrue();
    }

    @Test
    void withoutOneTheFirstSaleStartsTheActivity() {
        Company company = company(null);
        when(documentRepository.firstOutboundByCompany(List.of(company.getId())))
                .thenReturn(List.<Object[]>of(new Object[]{company.getId(), LocalDateTime.of(2026, 5, 2, 9, 0)}));

        TaxAssessmentDTO result = service.assess(company.getId(), "2026-10");

        verify(documentRepository).firstOutboundByCompany(List.of(company.getId()));
        assertThat(result.rbt12Proportional()).isTrue();
    }

    private Company company(LocalDate openingDate) {
        Company company = new Company(UUID.randomUUID());
        company.setName("Empresa Ficticia");
        company.setOpeningDate(openingDate);
        when(companyValidation.checkExist(company.getId())).thenReturn(company);
        return company;
    }
}
