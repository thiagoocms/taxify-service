package br.com.cshub.taxify.service;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.common.TenantAccessService;
import br.com.cshub.taxify.domain.fiscalrule.ProductFiscalRule;
import br.com.cshub.taxify.dto.fiscalrule.ProductFiscalRuleDTO;
import br.com.cshub.taxify.mapper.ProductFiscalRuleMapper;
import br.com.cshub.taxify.repository.ProductFiscalRuleRepository;
import br.com.cshub.taxify.search.ProductFiscalRuleSpecification;
import br.com.cshub.taxify.validation.ProductFiscalRuleValidation;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Every way of saving a rule (create and edit - the rules screen, the divergence shortcut and the import all post here) asks for the immediate rectification. */
class ProductFiscalRuleServiceEventTest {

    @Test
    void createAndUpdatePublishTheSavedEventForTheRulesCompanyAndProduct() {
        UUID company = UUID.randomUUID();
        ProductFiscalRuleMapper mapper = new ProductFiscalRuleMapper();
        // the update consistence check hands the entity back (what the real one does after loading the stored row)
        ProductFiscalRuleValidation validation = mock(ProductFiscalRuleValidation.class,
                invocation -> "checkUpdateConsistence".equals(invocation.getMethod().getName()) ? invocation.getArgument(1) : null);
        ProductFiscalRuleRepository repository = mock(ProductFiscalRuleRepository.class);
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        ProductFiscalRuleDTO dto = mock(ProductFiscalRuleDTO.class);
        when(dto.companyId()).thenReturn(company.toString());
        when(dto.codigoProduto()).thenReturn("P1");
        when(dto.documentoFornecedor()).thenReturn("15584967000135");
        when(repository.save(any())).thenAnswer(invocation -> {
            ProductFiscalRule saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(UUID.randomUUID());
            }
            return saved;
        });
        ProductFiscalRuleService service = new ProductFiscalRuleService(repository, mapper, validation, mock(MessageService.class),
                mock(ProductFiscalRuleSpecification.class), mock(TenantAccessService.class), events);

        service.create(dto);
        service.update(UUID.randomUUID(), dto);

        ArgumentCaptor<ProductFiscalRuleSavedEvent> captor = ArgumentCaptor.forClass(ProductFiscalRuleSavedEvent.class);
        verify(events, times(2)).publishEvent(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(event -> {
            assertThat(event.companyId()).isEqualTo(company);
            assertThat(event.codigoProduto()).isEqualTo("P1");
            assertThat(event.documentoFornecedor()).isEqualTo("15584967000135");
        });
    }
}
