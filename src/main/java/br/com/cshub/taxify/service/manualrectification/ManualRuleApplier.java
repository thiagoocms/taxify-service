package br.com.cshub.taxify.service.manualrectification;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.fiscalrule.ProductFiscalRule;
import br.com.cshub.taxify.domain.manualrectification.RectifiableField;
import br.com.cshub.taxify.dto.fiscalrule.ProductFiscalRuleDTO;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.repository.ProductFiscalRuleRepository;
import br.com.cshub.taxify.service.ProductFiscalRuleService;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * MR-RN-28: "aplicar também às próximas notas deste produto" - the fields corrected by hand on one item go to the product
 * rule <em>of the note's supplier</em> (P-03), through the rule service that already exists (same validation, same event
 * that rectifies the other notes after the commit). An existing rule is updated only in the fields corrected now; a new one
 * needs the entry CFOP (P-04). Runs in the transaction of the manual rectification: a rule error undoes everything.
 */
@Component
public class ManualRuleApplier {

    static final String CFOP_REQUIRED = "error.fiscalXml.manualRectification.rule.cfop.required";
    private static final int DESCRIPTION_MAX = 500;

    private final ProductFiscalRuleService ruleService;
    private final ProductFiscalRuleRepository ruleRepository;
    private final MessageService messages;

    public ManualRuleApplier(ProductFiscalRuleService ruleService, ProductFiscalRuleRepository ruleRepository, MessageService messages) {
        this.ruleService = ruleService;
        this.ruleRepository = ruleRepository;
        this.messages = messages;
    }

    /**
     * @param changed   the fields of the item corrected in this operation, with their manual values
     * @param activeCfop the CFOP manual of the item after this operation (this one or an earlier one); null = none
     * @param supplier  the digits of the CNPJ/CPF of the note's issuer
     * @return the rule as saved (read after the flush, so the instant of its last change is the stored one)
     */
    public ProductFiscalRule apply(UUID companyId, int itemNumber, String productCode, String productDescription, String supplier,
                                   Map<RectifiableField, String> changed, String activeCfop, String observation) {
        List<ProductFiscalRule> existing = ruleRepository.findOfSupplier(companyId, productCode, supplier);
        ProductFiscalRuleDTO saved;
        if (existing.isEmpty()) {
            String cfop = changed.getOrDefault(RectifiableField.CFOP, activeCfop);
            if (cfop == null || cfop.isBlank()) {
                Map<String, Object> extras = new LinkedHashMap<>();
                extras.put("numeroItem", itemNumber);
                throw new BadRequestException(CFOP_REQUIRED, messages.getMessage(CFOP_REQUIRED), extras);
            }
            Map<RectifiableField, String> fields = new LinkedHashMap<>(changed);
            fields.put(RectifiableField.CFOP, cfop);
            saved = ruleService.create(withFields(blank(companyId, productCode, productDescription, supplier, observation), fields));
        } else {
            ProductFiscalRuleDTO current = ruleService.findById(existing.get(0).getId());
            saved = ruleService.update(existing.get(0).getId(), withFields(current, changed));
        }
        ruleRepository.flush();
        return ruleRepository.findById(UUID.fromString(saved.id())).orElseThrow();
    }

    private static ProductFiscalRuleDTO blank(UUID companyId, String productCode, String description, String supplier, String observation) {
        String shortDescription = description == null ? null
                : description.length() > DESCRIPTION_MAX ? description.substring(0, DESCRIPTION_MAX) : description;
        return new ProductFiscalRuleDTO(null, companyId.toString(), productCode, shortDescription, null, "", observation, false,
                null, null, null, null, null, null, null, null, null, null, null, null, null, supplier);
    }

    /** The rule with the corrected fields replaced and every other field as it was. */
    static ProductFiscalRuleDTO withFields(ProductFiscalRuleDTO base, Map<RectifiableField, String> changed) {
        return new ProductFiscalRuleDTO(base.id(), base.companyId(), base.codigoProduto(), base.descricaoProduto(),
                pick(changed, RectifiableField.NCM, base.ncmCorreto()), pick(changed, RectifiableField.CFOP, base.cfopCorreto()),
                base.observacoes(), base.deleted(),
                pick(changed, RectifiableField.ORIGEM, base.origemMercadoria()),
                pick(changed, RectifiableField.CST_ICMS, base.cstIcms()),
                pick(changed, RectifiableField.CSOSN, base.csosn()),
                base.aliquotaIcms(),
                pick(changed, RectifiableField.CEST, base.cest()),
                pick(changed, RectifiableField.CST_IPI, base.cstIpi()),
                base.aliquotaIpi(),
                pick(changed, RectifiableField.CST_PIS, base.cstPis()),
                base.aliquotaPis(),
                pick(changed, RectifiableField.CST_COFINS, base.cstCofins()),
                base.aliquotaCofins(),
                pick(changed, RectifiableField.CST_IBSCBS, base.cstIbsCbs()),
                pick(changed, RectifiableField.CLASS_TRIB, base.classificacaoTributaria()),
                base.documentoFornecedor());
    }

    private static String pick(Map<RectifiableField, String> changed, RectifiableField field, String current) {
        return changed.containsKey(field) ? changed.get(field) : current;
    }
}
