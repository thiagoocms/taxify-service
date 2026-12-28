# Fronteira PE: CFOP como critério da regra (cálculo e busca dos itens)

Spec do po-taxify, 2026-12-28. Pedido da Camila (time Fiscal, 28/12): "colocar o filtro de CFOP lá no fronteira para quando vai criar a regra". O Tony pediu que o CFOP valha em dois pontos: na busca dos itens ao criar ou editar a regra, e no cálculo. **Prazo: 29/12, 12h.** Produção é beta, então o escopo é pequeno e reversível.

## Status e decisões

| Parte | Situação |
|---|---|
| **Entrega A: CFOP na regra e no cálculo** (B-01, B-02, F-01, F-02) | **Pronta para implementar já.** É o que precisa estar no ar às 12h de 29/12 |
| **Entrega B: "Ver itens que a regra pega"** (B-03, F-03) | **Pronta para implementar.** Se não ficar pronta até as 12h, a Entrega A sobe sozinha e a B sobe depois. A B não muda nada da A |
| Contrato da API | **Fechado nesta spec (seção 6).** Back e front podem rodar em paralelo |
| Migration | Uma coluna nullable em `fronteira_rules` (seção 7). Número provisório **V91_95**. Antes do merge, conferir na master que ele está livre |
| Variável de ambiente | Nenhuma (seção 8). Regra sem CFOP calcula exatamente como hoje |
| Regra fiscal | Nenhuma regra fiscal nova. O CFOP só **estreita** onde uma regra que o Fiscal já cadastra vale. A P-01 (seção 14) é fiscal, mas não bloqueia |

**Decisões de produto tomadas nesta spec** (recomendação do PO; o Tony pode reverter):
1. A regra aceita uma **lista de CFOPs**, até 20, com OU entre eles. Vazio vale para qualquer CFOP. É o mesmo componente e a mesma validação do filtro da tela (`CfopFilter`).
2. **CFOP comparado:** o item casa se algum CFOP da regra for igual ao CFOP **do fornecedor**, ao CFOP **efetivo** (o retificado, quando houver) ou ao CFOP **de entrada** que o cálculo usa. Assim o Fiscal pode digitar 6102 ou 2102, como pensar, e a nota retificada é achada pelo CFOP novo (FR-CF-04).
3. **Especificidade:** o CFOP soma **5 pontos**. Vale mais que "da empresa" (1) e menos que qualquer NCM (11 ou mais). Entre duas regras com o mesmo NCM, a que tem CFOP vence (FR-CF-06).
4. **A busca dos itens** é um botão no modal da regra ("Ver itens que a regra pega"), sobre o mês aberto na tela. Ela não roda a cada tecla.

## 1. O que existe hoje (confirmado no código em 2026-12-28)

| O quê | Onde | Observação |
|---|---|---|
| Critérios da regra | `domain/fronteira/FronteiraRule.java` | `ncm` (prefixo), `cest`, `productCode`, `supplierCnpj`; AGREGACAO tem ainda `originRegion` e `simplesSupplier`; FORMULA tem `appliesTo`. Vazio vale para qualquer valor. Vigência `validFrom`/`validUntil` |
| Casamento e precedência | `FronteiraCalculator.bestMatch` (`:384-398`) e `specificity` (`:400-408`) | Produto 1000, fornecedor 500, CEST 100, NCM 10 + tamanho do prefixo, empresa 1. No empate, vence a criada por último |
| CFOP no cálculo | `FronteiraCalculator.item` (`:158-166`) | O cálculo deriva o **CFOP de entrada**: o da regra fiscal do produto (`ProductFiscalRule.correctCfop`) ou o espelho do CFOP do fornecedor (`EntryCfops.fromSupplier`, 6102 → 2102). Ele decide devolução/remessa (sem antecipação) e uso e consumo. Hoje é calculado **depois** do `bestMatch` das alíquotas |
| CFOP efetivo | `FiscalDocumentItem.effectiveCfop` (FD-RN-57) | O CFOP da versão retificada quando a nota tem XML retificado; senão, o do item |
| Validação de regra | `FronteiraRuleService.apply` (`:212-274`) | Erro único `error.fronteira.rule.invalid` com o motivo no texto |
| Normalização de CFOP | `domain/fiscaldocument/CfopFilter.java` e `validation/CfopFilterValidation.java` | Só dígitos, exatamente 4, até 20, sem duplicado, ordenado (CF-RN-01 a 05) |
| Filtro de CFOP do relatório | `GET /fronteira?cfops=` (`FronteiraResource.report`) | Recorta as **linhas do extrato** pelo CFOP do fornecedor (CF-RN-21). Não tem relação com a regra |
| Relatório | `FronteiraService.report(Company, YearMonth)` (`:329-434`) | Recalcula tudo a cada abertura: regra salva vale na hora, sem reprocessar nada |
| Tela | `taxify-front/src/app/features/fronteira/fronteira.component.{ts,html}` | Modal "Nova regra" (html `:519-634`), seção 3 "Onde vale" (`:598-611`), `ruleScope` (`:961`), `hasFilters` e `filterSummary` (`:997-1010`). O `app-chips-input` já é usado no filtro do relatório (html `:23-34`) |

**O que não existe:** a tela de regra **não mostra nenhum item** hoje. Não há prévia nem sugestão de itens que casam. As únicas pré-montagens são "Usar fórmula própria" e "Adotar o cálculo do e-Fisco", que partem de um item já aberto em "Ver cálculo" (`formulaFromItem` e `adoptEfisco`). Por isso a busca do ponto 1 do Tony é a Entrega B, nova.

**Reaproveitado:** `CfopFilter` (normalizar, validar e `matchesAny`), `app-chips-input` com `normalizeCfop`/`validateCfop` (a mesma configuração do filtro do relatório), a carga de documentos e itens do relatório (`documentsOf`, `interstateEntries`, `itemsOf`) e o cálculo (`FronteiraCalculator.calculate`) para mostrar o tratamento atual de cada item.

## 2. Problema e objetivo

**Problema.** Uma mesma mercadoria (o mesmo NCM e o mesmo fornecedor) entra com tratamentos diferentes conforme a operação: compra para revenda (6102 → 2102), bonificação (6910 → 2910), venda de produção do fornecedor (6101 → 2101). Hoje a regra não distingue a operação. Para dar um tratamento só às bonificações de um NCM, o Fiscal precisa de uma regra por produto e confere o resto à mão. E, ao criar a regra, ele não vê quais itens do mês ela vai pegar: salva, volta à conferência e procura nota por nota.

**Objetivo.**
1. A regra pode valer só para alguns CFOPs.
2. Ao criar ou editar, o Fiscal vê os itens do mês que a regra pega, com os CFOPs do mês como sugestão.

**Como medir.**
- A Camila cria, até 05/01, as regras por CFOP de uma empresa e confere com a planilha o resultado de um mês inteiro: diferença zero nas notas afetadas.
- Menos linhas "Cobrou a menos" ou "Cobrou a mais" por falta de distinção de operação (comparar o resumo antes e depois, na mesma empresa e no mesmo mês).

## 3. Usuários e cenário

| Perfil | Uso |
|---|---|
| FISCAL | Cria e edita regras da empresa (`INVOICES_AUDIT`), confere regras (`FISCAL_RULES_MANAGE`). Só nas empresas da carteira (`users_companies`) |
| ADMIN do escritório | O mesmo, no escritório inteiro |
| Plataforma (CS Hub) | Regra **geral** (todas as empresas) só com `assertCanManageGlobalRules`, como hoje. A busca de itens de uma regra geral usa a empresa aberta na tela, que precisa estar no escritório de quem pede. Nada muda na F1-RN-15 |
| Escritório bloqueado | Criar, editar e excluir regra continuam bloqueados (escrita, como hoje). **A busca de itens funciona** (`@ReadOnlyOperation`, só leitura) |
| Teste grátis | Igual ao assinante. Sem serviço de plano novo: vale a proteção atual do `FronteiraResource` |
| Frequência | Na montagem da tabela de uma empresa e quando aparece "Sem regra" ou divergência. Algumas vezes por semana |

## 4. Histórias

- **H-01** Como FISCAL, quero informar os CFOPs em que a regra vale, para dar um tratamento só às bonificações (2910) de um NCM sem mexer nas compras para revenda.
- **H-02** Como FISCAL, quero digitar o CFOP do fornecedor (6910) ou o de entrada (2910), para não ter que converter de cabeça.
- **H-03** Como FISCAL, quero ver, antes de salvar, os itens do mês que a regra vai pegar e o tratamento que eles têm hoje, para não criar uma regra larga demais.
- **H-04** Como FISCAL, quero ver os CFOPs que existem no mês e clicar para pôr na regra, para não errar o código.
- **H-05** Como FISCAL, quero que a memória de cálculo diga qual CFOP do item fez a regra casar, para conferir.

## 5. Regras de negócio

### 5.1 CFOP na regra

| Regra | Descrição |
|---|---|
| **FR-CF-01 Campo** | A regra ganha `cfops`: lista de CFOPs, **opcional, em qualquer tipo** (ALIQUOTA_INTERNA, ST_MVA, SIMPLES_PERCENTUAL, AGREGACAO, FORMULA). Lista vazia ou nula vale para qualquer CFOP, como os outros critérios |
| **FR-CF-02 Normalização e validação** | As mesmas do filtro (CF-RN-01 a 05), com `CfopFilter.of`: tiram-se os caracteres que não são dígitos ("6.102" vira "6102"), cada valor precisa ter **exatamente 4 dígitos**, até **20** valores distintos, duplicados removidos sem erro, gravados **em ordem crescente**. Erro → 400 `error.fronteira.rule.invalid` com o texto da seção 6.4. Não se confere a tabela de CFOP nem o primeiro dígito: aceitam-se o de saída do fornecedor (5/6/7) e o de entrada (1/2/3) |
| **FR-CF-03 Não substitui os critérios obrigatórios** | ST_MVA e AGREGACAO continuam exigindo NCM, CEST ou código do produto (`apply`, `:240` e `:250`). Só o CFOP não basta: a MVA e a agregação são da mercadoria, não da operação |
| **FR-CF-04 CFOP comparado** | Para cada item, monta-se o conjunto de **até 3** CFOPs, cada um sem espaços (descarta-se o vazio): **(a)** `item.cfop()`, o emitido pelo fornecedor no XML; **(b)** `item.getEffectiveCfop()`, o efetivo, que na nota retificada é o da versão retificada (FD-RN-57); **(c)** o CFOP de entrada que o cálculo usa, isto é, o `correctCfop` da regra fiscal do produto, se tiver 4 dígitos, senão `EntryCfops.fromSupplier(item.cfop())`. O item casa quando **algum CFOP da regra** está nesse conjunto (`CfopFilter.matchesAny`). Item sem nenhum CFOP nunca casa com regra que tenha CFOP |
| **FR-CF-05 Combinação** | O CFOP entra no `bestMatch` junto com os outros critérios: **E** entre critérios, **OU** entre os CFOPs da lista. Vale também para a busca da carga líquida (`cargaLiquidaRule`) e da agregação (`agregacaoRule`), que já passam pelo `bestMatch` |
| **FR-CF-06 Especificidade** | `specificity` soma **+5** quando a regra tem CFOP, qualquer que seja o tamanho da lista. A ordem fica: produto 1000 > fornecedor 500 > CEST 100 > NCM (10 + tamanho) > **CFOP 5** > empresa 1. No empate, vence a criada por último (como hoje). Exemplos na seção 11 (CT-05 e CT-06) |
| **FR-CF-07 O que o CFOP não muda** | Devolução, remessa, outras e ST retido continuam decididos **antes** das regras (`item`, `:168-177`). Nenhuma regra com CFOP faz um item desses ser antecipado. O tratamento padrão (uso e consumo pelo CFOP de entrada, ST, agregação, carga líquida, sem encerramento) continua decidido como hoje. O CFOP só escolhe **qual regra** de cada tipo vale |
| **FR-CF-08 Ordem no cálculo** | O CFOP de entrada (FR-CF-04 c) passa a ser calculado **antes** dos `bestMatch` de `item`, sem mudar o valor dele. Refatoração sem efeito no resultado das regras sem CFOP (CT-12) |
| **FR-CF-09 Memória de cálculo** | O `scope(rule)` do cálculo inclui "CFOP 2102, 2910" quando a regra tem CFOP (depois de NCM, antes de "desta empresa"). Quando uma regra com CFOP é usada, a memória ganha a linha `Regra por CFOP: o item tem fornecedor 6910, efetivo 6910, entrada 2910; a regra vale para 2910`. Na nota retificada aparece o efetivo novo |
| **FR-CF-10 Editar** | Mudar a lista de CFOPs é mudar a regra: ela volta a "a conferir" (já é assim no `update`). Como o relatório recalcula tudo a cada abertura, a regra salva vale na hora, inclusive nas notas retificadas (memória "retificada = tudo com a versão nova") |
| **FR-CF-11 Exibição** | Na tabela de regras (coluna "Vale para"), no resumo da seção "Onde vale" e no PDF do relatório (regras usadas), o CFOP aparece como "CFOP 6102, 6403". Até 3 CFOPs por extenso; acima disso, "CFOP 6102, 6403, 6910 +2" com a lista completa no tooltip |

### 5.2 Busca dos itens que a regra pega (Entrega B)

| Regra | Descrição |
|---|---|
| **FR-CF-20 Universo** | Os mesmos documentos que o relatório do mês calcula: as notas casadas com as linhas do extrato do mês e as entradas interestaduais sem cobrança do mês (`documentsOf` + `interstateEntries`). Ficam **de fora** as notas canceladas, que o relatório não calcula. Linha do extrato sem XML não tem item e não aparece. Sem extrato no mês, o universo são só as entradas sem cobrança, como a prévia do relatório |
| **FR-CF-21 Critérios aplicados** | Os do rascunho da regra que está no modal: `ncm` (prefixo), `cest`, `codigoProduto`, `cnpjFornecedor`, `cfops` (FR-CF-04), a vigência (pela data de emissão, `validOn`) e, para AGREGACAO, `regiaoOrigem` e `fornecedorSimples`. O **mesmo predicado** do cálculo: extrair de `bestMatch` um método único (ex.: `FronteiraCalculator.matchesCriteria(rule, document, item, entryCfop, supplierSimples)`) e usá-lo nos dois lugares. É proibido reescrever a comparação na busca (risco R-01). O rascunho é uma `FronteiraRule` montada em memória e **nunca gravada** |
| **FR-CF-22 O que a busca não diz** | Ela não diz se a regra **venceria** outra mais específica, nem aplica `aplicaEm` da fórmula. Ela responde "estes itens satisfazem os critérios". O texto da tela diz isso (seção 6.5). Calcular "o valor com a regra nova" fica fora do escopo (seção 13) |
| **FR-CF-23 Tratamento atual** | Cada item traz o tratamento que tem **hoje**, com as regras já salvas: o `tratamento` e o `valor` do `ItemCalc` do cálculo do relatório. Quando o tratamento atual é `SEM_ANTECIPACAO` ou `ST_RETIDO`, o item vem com `semEfeito = true`: nenhuma regra muda esse item (FR-CF-07) |
| **FR-CF-24 CFOPs do mês** | A resposta traz `cfopsDoMes`: os CFOPs do fornecedor e os de entrada dos itens que passam em **todos os critérios menos o CFOP**, com a contagem de itens, ordenados pela contagem (decrescente) e depois pelo CFOP. É a sugestão clicável da H-04 |
| **FR-CF-25 Ordem e paginação** | Ordem: data de emissão crescente, depois o número da nota, depois o número do item. `page` começa em 0, `size` padrão 50, máximo 200 (acima disso, 200). Os totais (`totalItens`, `totalNotas`, `itensSemEfeito`) são de **todos** os itens que casam, não só da página |
| **FR-CF-26 Empresa e período** | `companyId` obrigatório e de PE (`companyOfPernambuco`, que já responde 404 para empresa de outro escritório ou fora da carteira). Para regra geral, vale a empresa aberta na tela; sem empresa, a tela não oferece o botão. `periodo` no formato `AAAA-MM`; vazio = o último mês importado, como o relatório (`report`, `:284-286`). Os limites do mês são os do relatório (`IssuePeriod.monthStart`/`monthEndExclusive`), no horário de Recife |
| **FR-CF-27 Custo** | Uma chamada carrega o mesmo que uma abertura do relatório: sem SIEG, sem SEFAZ e sem e-Fisco. Ela só roda no clique do botão, nunca a cada tecla. Numa empresa grande (2.000 notas e 20.000 itens no mês), a meta é menos de 3 s, igual à abertura do relatório (medir no QA, Q-04) |

## 6. Contrato da API

Base: `/api/v1/fronteira`. A classe já exige `INVOICES_VIEW`. Formato de erro único `{timestamp, status, code, message, details}`.

### 6.1 Regra: campo novo (aditivo)

`FronteiraRuleDTOs.RuleInput` e `FronteiraRuleDTOs.Rule` ganham `cfops`.

| Campo | Tipo | Entrada (`RuleInput`) | Saída (`Rule`) |
|---|---|---|---|
| `cfops` | `string[]` | Opcional. `null` ou `[]` = qualquer CFOP. Aceita "6.102" (normaliza) | **Sempre** presente: `[]` quando a regra não tem CFOP; senão normalizado e em ordem crescente |

Rotas afetadas, sem mudar caminho, permissão ou status: `GET /regras`, `POST /regras`, `PUT /regras/{id}`, `POST /regras/geral`, `PUT /regras/geral/{id}`. O PUT substitui a regra inteira, como hoje: **o front sempre manda `cfops`**. Se mandar `null`, a regra fica sem CFOP.

Exemplo de `POST /regras`:
```json
{
  "companyId": "0b6f1c1e-0000-4000-8000-000000000001",
  "kind": "ALIQUOTA_INTERNA",
  "ncm": "8504",
  "cfops": ["2.102", "6102", "6102"],
  "aliquota": 18,
  "fundamento": "Exemplo fictício - a conferir"
}
```
Resposta 200 (trecho): `{"id": "...", "kind": "ALIQUOTA_INTERNA", "ncm": "8504", "cfops": ["2102", "6102"], "aliquota": 18, "reviewed": false, ...}`

### 6.2 Busca dos itens (nova, Entrega B)

`POST /api/v1/fronteira/regras/itens?companyId={uuid}&periodo=2026-12&page=0&size=50`

- **Quem acessa:** `INVOICES_VIEW` (a permissão da classe). Anotada com `@ReadOnlyOperation`: funciona em escritório bloqueado.
- **Corpo:** o mesmo `RuleInput` da seção 6.1. Usam-se só `kind`, `ncm`, `cest`, `codigoProduto`, `cnpjFornecedor`, `cfops`, `validFrom`, `validUntil`, `regiaoOrigem` e `fornecedorSimples`. Os valores (alíquota, MVA, fórmula etc.) são **ignorados e não validados**: dá para buscar antes de preencher o valor. `companyId` do corpo é ignorado (vale o da query). `cfops` é validado (FR-CF-02).
- **Resposta 200:**

```json
{
  "periodo": "2026-12",
  "totalItens": 3,
  "totalNotas": 2,
  "itensSemEfeito": 1,
  "page": 0,
  "size": 50,
  "cfopsDoMes": [
    { "cfop": "2102", "tipo": "ENTRADA", "itens": 12 },
    { "cfop": "6102", "tipo": "FORNECEDOR", "itens": 12 },
    { "cfop": "2910", "tipo": "ENTRADA", "itens": 3 },
    { "cfop": "6910", "tipo": "FORNECEDOR", "itens": 3 }
  ],
  "itens": [
    {
      "documentId": "uuid",
      "numero": "1234",
      "dataEmissao": "2026-12-03T10:15:00",
      "fornecedorNome": "Fornecedor Exemplo Ltda",
      "cnpjFornecedor": "11222333000181",
      "uf": "MG",
      "linhaExtrato": 7,
      "numeroItem": 1,
      "codigo": "A-100",
      "descricao": "Transformador exemplo",
      "ncm": "85044010",
      "cest": null,
      "cfopFornecedor": "6910",
      "cfopEfetivo": "6910",
      "cfopEntrada": "2910",
      "retificada": false,
      "valorProduto": 1000.00,
      "tratamentoAtual": "SEM_ENCERRAMENTO",
      "tratamentoAtualLabel": "Sem encerramento",
      "valorAtual": 135.00,
      "semEfeito": false
    }
  ]
}
```

| Campo | Regra |
|---|---|
| `linhaExtrato` | O `lineNumber` da linha do extrato casada; `null` para a entrada sem cobrança |
| `retificada` | `true` quando a nota tem XML retificado (`rectifiedFilePath != null`) |
| `valorProduto` | `item.getTotalAmount()` (vProd), escala 2, sem rateio |
| `tratamentoAtual`, `valorAtual` | Do `ItemCalc` do cálculo atual (FR-CF-23). `valorAtual` é `null` quando o tratamento é `SEM_REGRA` |
| `cfopsDoMes[].tipo` | `FORNECEDOR` (FR-CF-04 a) ou `ENTRADA` (FR-CF-04 c). O efetivo de nota retificada que difere dos dois entra como `ENTRADA` |
| Datas | `dataEmissao` como está gravada (a exibição em -3 é do front, regra de sempre) |

### 6.3 Erros

| Situação | Status | `code` | `message` (pt) |
|---|---|---|---|
| CFOP com menos ou mais de 4 dígitos depois de normalizado | 400 | `error.fronteira.rule.invalid` | "Regra inválida: CFOP 610 inválido - use 4 dígitos (ex.: 6102)." |
| Mais de 20 CFOPs distintos | 400 | `error.fronteira.rule.invalid` | "Regra inválida: até 20 CFOPs por regra." |
| ST_MVA ou AGREGACAO só com CFOP | 400 | `error.fronteira.rule.invalid` | Texto de hoje ("Uma regra de ST precisa de NCM, CEST ou código do produto.") |
| Empresa de outro escritório, fora da carteira ou inexistente (busca) | 404 | o de hoje do `companyOfPernambuco` | o de hoje |
| Empresa que não é de PE (busca) | o de hoje do `companyOfPernambuco` | idem | idem |
| `periodo` mal formado (busca) | 400 | o de hoje do `month(...)` | o de hoje |

Na busca, CFOP inválido também responde `error.fronteira.rule.invalid`, com o mesmo texto. **Não há code novo.** O texto vem de `error.fronteira.rule.invalid` com o motivo como parâmetro, como os outros motivos de hoje.

### 6.4 Front: modelo

`core/models/fronteira.model.ts`: `FronteiraRuleInput.cfops?: string[] | null`, `FronteiraRuleDTO.cfops: string[]`, e os tipos novos `FronteiraRuleItemsDTO`, `FronteiraRuleItemDTO` e `FronteiraCfopCountDTO`, com os nomes da seção 6.2. O serviço da Fronteira ganha `ruleItems(companyId, periodo, input, page, size)`.

### 6.5 Textos da tela (pt)

| Lugar | Texto |
|---|---|
| Rótulo do campo | "CFOP (vazio = todos)" |
| Dica do campo | "Do fornecedor (6102) ou de entrada (2102). Tecle Enter a cada um." |
| Duplicado / limite | Os mesmos do filtro do relatório (`cfopDuplicateMessage`, `cfopLimitMessage`), com "na regra" no lugar de "no filtro" |
| Botão | "Ver itens que a regra pega" |
| Cabeçalho do resultado | "{totalItens} item(ns) em {totalNotas} nota(s) de {mês/ano} satisfazem estes critérios." |
| Aviso fixo | "Mostra os itens que batem com os critérios. Se houver regra mais específica do mesmo tipo, ela continua valendo nesses itens." |
| Item sem efeito | Selo "não muda" com o tooltip "Devolução, remessa ou ST retido: nenhuma regra muda este item." |
| Sem empresa (regra geral) | "Abra uma empresa para ver os itens do mês." |
| Nenhum item | "Nenhum item de {mês/ano} satisfaz estes critérios." |

## 7. Modelo de dados

| Tabela | Mudança |
|---|---|
| `fronteira_rules` | Coluna nova `cfops varchar(100) null`: os CFOPs normalizados, em ordem crescente, separados por vírgula, sem espaço (20 × 4 + 19 vírgulas = 99). `null` = qualquer CFOP. **Nunca grava string vazia** |

- **Migration:** `V91_95__FronteiraRuleCfops extends TableMigration`, `column("cfops", "varchar(100)")`, no padrão da `V50__FronteiraRuleAgregacao`. **O número é provisório.** Já em uso ou reservados: V91_1 a 26, V91_30 a 42 (Asaas e certificados, em outra branch), V91_50 a 56, V91_60/61, V91_70/71 e V91_86 (Domínio). Antes do merge, o dev confere `src/main/java/db/migration` na master e nas branches abertas e escolhe o próximo livre acima do maior.
- **Entidade:** `FronteiraRule.cfops` (String) com getter `List<String> getCfopList()` que faz o split. Sem tabela filha e sem `AttributeConverter`, para ficar simples e reversível.
- **Impacto:** a tabela é pequena (algumas centenas de regras por escritório) e é lida inteira por empresa (`findForCompany`). Não precisa de índice. Nenhuma tabela grande muda. A busca usa os índices que o relatório já usa.

## 8. Variáveis de ambiente

**Nenhuma.** Justificativa: não há chamada externa nem rotina, e uma regra sem CFOP calcula exatamente como hoje (CT-12). O efeito só aparece quando o Fiscal põe CFOP numa regra. A reversão está no R-03.

## 9. Logs

| Evento | Nível | Conteúdo (só ids e contagens) |
|---|---|---|
| Regra salva com CFOP | INFO (o log de regra que já existir) ou DEBUG | `fronteira rule saved: rule {id}, company {id or global}, kind {kind}, {n} cfop(s)` |
| Busca de itens | DEBUG | `fronteira rule items: company {id}, period {AAAA-MM}, {n} cfop(s), {matched} item(s), {notes} note(s), {ms} ms` |
| Busca lenta (> 3 s) | WARN | a mesma linha |

Nunca logar o CFOP junto com o CNPJ, número de nota, descrição de produto ou valor.

## 10. Critérios de aceite

| CA | RN | Dado / Quando / Então |
|---|---|---|
| CA-01 | FR-CF-01, 02 | Dado o modal de regra, quando o Fiscal salva com "6.102", "2102" e "6102", então a regra volta com `cfops = ["2102","6102"]` e a tabela mostra "CFOP 2102, 6102" |
| CA-02 | FR-CF-02 | Dado o CFOP "610", quando salva, então 400 `error.fronteira.rule.invalid` com "CFOP 610 inválido - use 4 dígitos (ex.: 6102)." e nada é gravado |
| CA-03 | FR-CF-04, 05 | Dada uma regra com CFOP 2102 e um item com CFOP do fornecedor 6102 sem regra do produto, quando o relatório abre, então a regra vale para o item (entrada espelho 2102) |
| CA-04 | FR-CF-04 | Dada uma nota retificada cujo item tem efetivo 2910 e fornecedor 6102, quando a regra tem CFOP 2910, então ela vale para o item e a memória mostra "efetivo 2910" |
| CA-05 | FR-CF-06 | Dadas duas regras de alíquota interna com NCM 8504, uma sem CFOP e outra com CFOP 2102, quando o item tem entrada 2102, então vale a que tem CFOP; quando tem entrada 2101, vale a sem CFOP |
| CA-06 | FR-CF-07 | Dada uma regra FORMULA com CFOP 2202 (devolução), quando o item é devolução, então o item continua "Sem antecipação" e a regra não aparece em `regras` |
| CA-07 | FR-CF-08 (CT-12) | Dado o mesmo mês antes e depois do deploy, sem nenhuma regra com CFOP, quando o relatório abre, então todos os valores, faixas, tratamentos e memórias são iguais aos de antes (a memória só ganha linhas quando há regra com CFOP) |
| CA-08 | FR-CF-09 | Dada uma regra com CFOP usada num item, então a memória do item tem a linha "Regra por CFOP: ..." e o escopo da regra cita "CFOP ..." |
| CA-09 | FR-CF-10 | Dada uma regra conferida, quando o Fiscal muda só os CFOPs, então ela volta a "a conferir" e o relatório já recalcula com a lista nova |
| CA-10 | FR-CF-20, 21, 25 | Dado o modal com NCM 8504 e CFOP 2910, quando clica em "Ver itens que a regra pega", então aparecem só os itens do mês aberto com NCM começando por 8504 e algum CFOP (fornecedor, efetivo ou entrada) igual a 2910, na ordem data, número, item, com os totais de todos os que casam |
| CA-11 | FR-CF-23 | Dado um item de devolução que satisfaz os critérios, então ele aparece com o selo "não muda" e entra em `itensSemEfeito` |
| CA-12 | FR-CF-24 | Dados os critérios sem CFOP, então `cfopsDoMes` lista os CFOPs dos itens que casam, com as contagens; clicar num deles o põe na lista de CFOPs do modal |
| CA-13 | FR-CF-26 | Dada uma empresa de outro escritório, quando a busca é chamada com o id dela, então 404 com o code de hoje e nenhum dado dela |
| CA-14 | Seção 3 | Dado um escritório bloqueado, então a busca responde 200 e salvar a regra continua bloqueado como hoje |
| CA-15 | FR-CF-03 | Dada uma regra ST_MVA só com CFOP, quando salva, então 400 com o texto de hoje |

## 11. Casos de teste

Dados fictícios. Empresa de PE do regime normal, com o CNPJ fictício 11.222.333/0001-81 para o fornecedor de MG, sem regra fiscal de produto e sem credenciamento. Interestadual MG → PE = 7% (origem 0). Alíquota modal (geral) de 20,5%, conferida. Item padrão: vProd 1.000,00, sem IPI e sem frete, ICMS destacado 70,00, NCM 85044010, sem ST retido. Tratamento: sem encerramento (`ICMS = base × interna − crédito`).

| CT | Cenário | Conta e resultado esperado |
|---|---|---|
| CT-01 | Regra A (empresa): ALIQUOTA_INTERNA NCM 8504, 18%, CFOP [2102]. Item com CFOP do fornecedor 6102 | Entrada 2102 casa com A. 1.000,00 × 18% − 70,00 = **110,00** (sem A seria 1.000,00 × 20,5% − 70,00 = 135,00) |
| CT-02 | Mesma regra A. Item com CFOP do fornecedor 6101 (entrada 2101) | A não casa. Modal: **135,00** |
| CT-03 | Regra A com CFOP [6102] em vez de [2102]. Item 6102 | Casa pelo CFOP do fornecedor: **110,00** |
| CT-04 | Regra A com [2910]. Nota retificada: o item tem fornecedor 6102 e efetivo 2910 | Casa pelo efetivo: **110,00**. Memória: "fornecedor 6102, efetivo 2910, entrada 2102". O tratamento continua "sem encerramento" (ver P-01) |
| CT-05 | Regra X (geral): NCM 8504, 18% (pontos 10 + 4 = 14). Regra Y (empresa): NCM 8504, CFOP [2102], 12% (14 + 5 + 1 = 20). Item 6102 | Vence Y: 1.000,00 × 12% − 70,00 = **50,00** |
| CT-06 | Regra X (NCM 8504, 18%, 14 pontos). Regra Z (empresa): sem NCM, CFOP [2102], 17% (5 + 1 = 6). Item 6102 | Vence X (NCM mais forte): **110,00**. Item de NCM 3004 com 6102: só Z casa, 1.000,00 × 17% − 70,00 = **100,00** |
| CT-07 | Regra com CFOP [2102, 2910]. Itens 6102, 6910 e 6101 | Casam 6102 e 6910 (OU); 6101 não |
| CT-08 | Duas regras iguais de NCM 8504 com CFOP [2102]: 18% criada em 01/12 e 19% criada em 02/12 | Empate de pontos; vence a mais nova: 1.000,00 × 19% − 70,00 = **120,00** |
| CT-09 | Validação: "610"; 21 CFOPs distintos; ["6.102", "6102"]; [" 2102 "]; [] ; null | 400; 400; grava "6102"; grava "2102"; grava `null`; grava `null`. A resposta traz `[]` nos dois últimos |
| CT-10 | Item sem CFOP (nulo no XML) e regra com CFOP [2102] | Não casa. Sem outra regra, vale a modal |
| CT-11 | Regra com CFOP [2102] e vigência até 15/12/2026. Notas de 15/12 e de 16/12 | 15/12 casa; 16/12 não |
| CT-12 | Regressão: um mês real de homologação, sem regra com CFOP, comparado antes e depois | `NoteCalc` idêntico em valor, mínimo, máximo, tratamento e regras usadas (teste automático com o relatório serializado) |
| CT-13 | ST_MVA só com CFOP [2403] | 400 "Uma regra de ST precisa de NCM, CEST ou código do produto." |
| CT-14 | Devolução: item 6202 (entrada 2202), regra FORMULA com CFOP [2202] | "Sem antecipação", 0,00; a regra não é usada |
| CT-15 | Busca: mês 2026-12 com 2 notas (3 itens 8504: 6102, 6910, 6202) e 1 nota 3004/6102. Critérios NCM 8504, CFOP vazio | `totalItens = 3`, `totalNotas = 2`, `itensSemEfeito = 1` (o 6202). `cfopsDoMes`, todos com 1 item e por isso na ordem do CFOP: 2102, 2202, 2910, 6102, 6202, 6910. O item 3004 não entra |
| CT-16 | Busca com CFOP [2910] no mesmo mês | 1 item (6910) |
| CT-17 | Busca: virada de mês. Nota emitida em 31/12/2026 23:30 e outra em 01/01/2027 00:10 (Recife); `periodo=2026-12` | Só a de 31/12 (mesmos limites do relatório) |
| CT-18 | Busca: paginação. 120 itens que casam, `size=50`, `page=2` | 20 itens; `totalItens = 120`. `size=500` responde com 200 itens por página |
| CT-19 | Busca: isolamento. Usuário do escritório B com `companyId` de empresa do escritório A; FISCAL com empresa do escritório dele, mas fora da carteira | 404 nos dois casos, sem dado no corpo |
| CT-20 | Busca em escritório bloqueado | 200. `POST /regras` no mesmo escritório: o bloqueio de hoje |
| CT-21 | Busca com nota cancelada que casa | Não aparece |
| CT-22 | Concorrência: dois usuários editam a mesma regra (um muda CFOP, outro muda a alíquota) | Vale o último a salvar, como hoje; a regra fica "a conferir". Sem lock novo (não há rotina nem duas instâncias disputando) |
| CT-23 | Regra geral com CFOP criada pela CS Hub, vista por dois escritórios | Vale nas empresas dos dois. A busca de cada um mostra só os itens da empresa aberta dele |

## 12. Tarefas por agente

O contrato está fechado na seção 6: **back e front podem rodar em paralelo.**

### Backend
| Tarefa | Entrega | Depende |
|---|---|---|
| **B-01** | Migration (número livre, seção 7), `FronteiraRule.cfops` + `getCfopList()`, `RuleInput.cfops` e `Rule.cfops`, validação no `FronteiraRuleService.apply` com `CfopFilter` (FR-CF-02, mensagens da seção 6.3), `toDto`. Testes CT-09 e CT-13 | - |
| **B-02** | Cálculo: CFOP de entrada antes dos `bestMatch` (FR-CF-08); `matchesCriteria` extraído do `bestMatch` com o CFOP (FR-CF-04, 05); `specificity` +5 (FR-CF-06); `scope` e a linha da memória (FR-CF-09); "CFOP" no PDF de regras usadas (FR-CF-11). Testes CT-01 a CT-08, CT-10 a CT-12 e CT-14 | B-01 |
| **B-03** | `POST /regras/itens` (seção 6.2), `@ReadOnlyOperation`, reusando a carga e o cálculo do relatório (extrair de `report(Company, YearMonth)` um método que devolve documentos, itens e `NoteCalc` sem montar as linhas, para não duplicar código), com o predicado do B-02, `cfopsDoMes`, ordem e paginação. Log da seção 9. Testes CT-15 a CT-21 e CT-23 | B-02 |

### Frontend
| Tarefa | Entrega | Depende |
|---|---|---|
| **F-01** | Modelo e serviço (seção 6.4). No modal, seção "Onde vale", um `app-chips-input` "CFOP (vazio = todos)" com `normalizeCfop`/`validateCfop`, máximo 20 e as mensagens da seção 6.5. `openRuleForm` copia `cfops` (edição), `saveRule` sempre manda `cfops` (lista vazia quando não há). `hasFilters` e `filterSummary` consideram o CFOP. "Usar fórmula própria" e "Adotar o cálculo do e-Fisco" **não** preenchem o CFOP | Contrato |
| **F-02** | `ruleScope` (tabela de regras) com "CFOP ..." e a regra de até 3 + tooltip (FR-CF-11). Texto da linha de precedência do modal (html `:610`): "A mais específica vence: produto, fornecedor, CEST, o NCM mais longo e o CFOP; a da empresa vence a geral." | F-01 |
| **F-03** | Botão "Ver itens que a regra pega" na seção "Onde vale" (oculto sem empresa aberta, com o texto da 6.5). Painel no modal com o cabeçalho, o aviso fixo, a tabela (nota, data em -3, fornecedor, item, código, NCM, CFOP fornecedor → entrada, com selo "retificada" quando houver, tratamento atual, valor atual e selo "não muda"), paginação de 50 e as sugestões `cfopsDoMes` como chips clicáveis que somam ao campo. Mudar um critério depois da busca marca o resultado como "desatualizado - busque de novo", sem buscar sozinho | F-01, B-03 (mock até lá) |

### QA
| Tarefa | Entrega |
|---|---|
| **Q-01** | CT-01 a CT-14 por HTTP real contra o relatório (`GET /fronteira`), com as contas da seção 11 |
| **Q-02** | CT-12 (regressão) num mês de homologação com extrato, comparando o JSON do relatório antes e depois. Diferença zero |
| **Q-03** | CT-15 a CT-23 da busca, incluindo o isolamento entre dois escritórios e o escritório bloqueado |
| **Q-04** | Tempo da busca e do relatório na maior empresa de PE da base de homologação (meta da FR-CF-27). Tela no Chrome headless: modal com chips, tabela de regras e painel de itens |
| **Q-05** | Paralelo: com a Camila, uma empresa e um mês inteiro, comparando com a planilha (seção 2) |

## 13. Riscos, go-live e fora do escopo

**Riscos.**
- **R-01 Busca e cálculo divergirem.** Se a busca reescrever a comparação, ela vai mostrar um item que o cálculo não pega, ou o contrário. Mitigação: um predicado único (FR-CF-21) e teste que confere o mesmo item nos dois.
- **R-02 CFOP de entrada da nota retificada.** O cálculo decide o tratamento com o CFOP da regra do produto ou com o espelho, não com o efetivo retificado (P-01). Uma regra com o CFOP retificado casa (FR-CF-04 b), mas o tratamento padrão pode não ser o que o Fiscal espera. A memória mostra os três CFOPs para ele ver.
- **R-03 Rollback alarga regras.** A imagem anterior ignora a coluna `cfops`: uma regra com CFOP passaria a valer para **todos** os CFOPs. Procedimento do rollback, antes de subir a imagem anterior: `UPDATE fronteira_rules SET enabled = 0 WHERE cfops IS NOT NULL AND deleted = 0;`, guardando os ids para religar. O devops anexa esse passo ao plano de rollback.
- **R-04 Regra larga demais com CFOP só.** Uma ALIQUOTA_INTERNA geral com CFOP e sem NCM pode vencer a modal em tudo daquele CFOP. É o comportamento pedido (FR-CF-06), mas a busca (Entrega B) existe para isso ficar visível antes de salvar.

**Pré-requisitos de go-live.** Deploy da imagem com a migration conferida (número livre), backup verificado, revisão e QA (Q-01 a Q-04), conforme a esteira. Sem SES, sem jurídico e sem infra nova.

**Fora do escopo.**
- Calcular, na busca, "o valor com a regra nova" e dizer se ela vence outra (FR-CF-22). Fica para uma fase 2, se a Camila pedir.
- ~~Mudar o tratamento padrão pelo CFOP efetivo da nota retificada (P-01).~~ Entrou como **Entrega C** (decisão do Tony, 28/12): o tratamento passa a usar o CFOP efetivo retificado primeiro, depois a regra fiscal do produto, depois o espelho. Nota não retificada calcula idêntico a hoje (regressão comparada). A memória de cálculo diz qual CFOP decidiu o tratamento.
- Faixa de CFOP ("21xx") ou CFOP por prefixo: só valor exato nesta fase.
- Regra "exceto estes CFOPs".
- Sugerir CFOP automaticamente nas ações "Usar fórmula própria" e "Adotar o cálculo do e-Fisco".

## 14. Perguntas em aberto

### Regra fiscal (para o Tony e o Fiscal), nenhuma bloqueia

| P | Pergunta | Opções | Recomendação | Impacto se for diferente |
|---|---|---|---|---|
| **P-01 — DECIDIDA pelo Tony em 28/12: opção (b), entra nesta esteira como Entrega C (commit separado, depois da A; não pode atrasar a A). Também vai para confirmação na reunião com o Fiscal em 30/12** | Na nota **retificada**, o cálculo da Fronteira deve decidir o tratamento (devolução e remessa sem antecipação, uso e consumo, revenda) pelo **CFOP efetivo retificado**? Hoje ele usa o CFOP da regra fiscal do produto ou o espelho do CFOP do fornecedor (`FronteiraCalculator`, `:158-166`) e ignora o retificado | (a) manter como hoje; (b) efetivo retificado primeiro, depois a regra do produto, depois o espelho | **(b)**, coerente com "retificada = tudo com a versão nova". Mas muda o tratamento de notas já conferidas, então pede a confirmação do Fiscal e uma spec própria, fora deste prazo | Com (b), algumas notas retificadas mudam de tratamento (ex.: de revenda para uso e consumo). Fica para uma entrega própria, com regressão comparada. Esta spec não depende da resposta |

### Produto (decididas aqui pela recomendação; o Tony pode reverter)

| P | Pergunta | Decisão | Se for diferente |
|---|---|---|---|
| P-02 | Um CFOP ou lista? | Lista até 20, OU (FR-CF-01) | Um só: mesmo campo com `maxItems = 1`. Coluna e contrato não mudam |
| P-03 | Qual CFOP comparar? | Fornecedor, efetivo ou entrada (FR-CF-04) | Se só o efetivo (como a lista de notas): o Fiscal precisaria digitar 6102 nas não retificadas e 2102 nas retificadas, o que é armadilha. Se só o de entrada: muda uma linha do predicado |
| P-04 | Peso do CFOP na precedência | +5, abaixo do NCM (FR-CF-06) | Se o CFOP tiver que vencer o NCM (peso 50, entre CEST e NCM): uma regra "só CFOP" passa a vencer uma regra de NCM sem CFOP. Muda uma constante e os CT-05/06 |
| P-05 | A busca roda sozinha a cada mudança? | Não, só no botão (FR-CF-27) | Se roda sozinha: debounce de 800 ms e cancelamento da chamada anterior, com custo de um relatório por pausa de digitação |
| P-06 | Chave `TAXIFY_*` para ligar? | Não (seção 8) | Se o Tony quiser: `TAXIFY_FRONTEIRA_RULE_CFOP_ENABLED=false` ignora `cfops` no cálculo e esconde o campo. Meia hora de trabalho a mais |
