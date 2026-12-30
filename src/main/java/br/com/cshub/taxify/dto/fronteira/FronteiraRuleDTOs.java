package br.com.cshub.taxify.dto.fronteira;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import br.com.cshub.taxify.enumerated.FronteiraRuleKind;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Fronteira PE: the ICMS table of the standard calculation and the accountant's own formulas. */
public final class FronteiraRuleDTOs {

    private FronteiraRuleDTOs() {
    }

    /** Rates in percent (20.5 = 20,5%); {@code companyId} null = every company; {@code cfops} empty = any CFOP. */
    public record Rule(UUID id, UUID companyId, FronteiraRuleKind kind, String descricao, String ncm, String cest,
                       String codigoProduto, String cnpjFornecedor, List<String> cfops, List<String> ufs, BigDecimal aliquota, BigDecimal mva, BigDecimal percentual,
                       BigDecimal agregacao, String regiaoOrigem, Boolean fornecedorSimples, String formula, String aplicaEm, String fundamento, String link, LocalDate validFrom, LocalDate validUntil,
                       boolean enabled, boolean reviewed, String reviewedBy, @StoredIn(StoredZone.UTC) LocalDateTime reviewedAt,
                       String createdBy, @StoredIn(StoredZone.UTC) LocalDateTime createdDate) {
    }

    /** What the screen sends to create or change a rule. */
    public record RuleInput(UUID companyId, FronteiraRuleKind kind, String descricao, String ncm, String cest,
                            String codigoProduto, String cnpjFornecedor, List<String> cfops, List<String> ufs, BigDecimal aliquota, BigDecimal mva,
                            BigDecimal percentual, BigDecimal agregacao, String regiaoOrigem, Boolean fornecedorSimples,
                            String formula, String aplicaEm, String fundamento, String link,
                            LocalDate validFrom, LocalDate validUntil) {
    }

    /**
     * A formula checked before saving: {@code ok} false comes with the message. {@code resultado} is the
     * formula's value with {@code valores} - the note item's own values when they were sent, otherwise
     * sample ones ({@code exemplo} true).
     */
    public record FormulaCheck(boolean ok, String message, Map<String, String> variables, BigDecimal resultado,
                               Map<String, BigDecimal> valores, boolean exemplo) {
    }

    /** One item's calculation, with its memory. */
    public record ItemCalc(int numeroItem, String codigo, String descricao, String ncm, String cfop, String tratamento,
                           String tratamentoLabel, BigDecimal partida, BigDecimal valor, BigDecimal minimo, BigDecimal maximo,
                           boolean conferido, List<UUID> regras, List<String> memoria, String semRegraMotivo,
                           Map<String, BigDecimal> variaveis, String cfopEfetivo, String cfopEntrada, String cfopOrigem,
                           String cfopOrigemLabel, boolean cfopRetificado) {
    }

    /**
     * Taxify's ICMS antecipado of a note: {@code valor} by the method expected to be SEFAZ's, {@code minimo}/
     * {@code maximo} the range over the rounding methods. {@code conferido} false when a rule used is still
     * "a conferir"; {@code semRegra} when some item has no rule (its value is left out).
     */
    public record NoteCalc(BigDecimal valor, BigDecimal minimo, BigDecimal maximo, boolean conferido, boolean semRegra,
                           List<ItemCalc> itens) {
    }

    /** One CFOP of the month the rule could name: the supplier's ({@code FORNECEDOR}) or an entry one ({@code ENTRADA}) and how many items have it. */
    public record CfopCount(String cfop, String tipo, int itens, int itensRetificados) {
    }

    /** One UF of the month's suppliers the rule could name and how many items have it. */
    public record UfCount(String uf, int itens) {
    }

    /** An item the draft rule's criteria catch, with the treatment it has today (the saved rules only). */
    public record RuleItem(UUID documentId, String numero, @StoredIn(StoredZone.SOURCE) LocalDateTime dataEmissao,
                           String fornecedorNome, String cnpjFornecedor, String uf, Integer linhaExtrato, int numeroItem,
                           String codigo, String descricao, String ncm, String cest, String cfopFornecedor, String cfopEfetivo,
                           String cfopEntrada, boolean retificada, BigDecimal valorProduto, String tratamentoAtual,
                           String tratamentoAtualLabel, BigDecimal valorAtual, boolean semEfeito, boolean cfopRetificado,
                           String cfopOrigem, String cfopOrigemLabel) {
    }

    /** The month's items that satisfy a draft rule's criteria; the totals are of all of them, {@code itens} of the page. */
    public record RuleItems(String periodo, int totalItens, int totalNotas, int itensSemEfeito, int page, int size,
                            List<CfopCount> cfopsDoMes, List<UfCount> ufsDoMes, List<RuleItem> itens) {
    }
}
