# Fronteira PE: filtro por UF do fornecedor (conferência e regras)

Spec do po-taxify, 2026-12-30. Mudança pequena, esteira enxuta. Pedido do Tony (30/12): "na Fronteira adicione filtro por estado". **Decidido por ele:** vale nos dois lugares, (1) no filtro do topo da conferência e (2) no "Onde vale" das regras. Continua as specs [2026-12-28 (CFOP na regra)](2026-12-28-fronteira-regra-por-cfop.md) e [2026-12-30 (CFOP retificado visível)](2026-12-30-fronteira-cfop-retificado-visivel.md).

## Status e decisões

| Parte | Situação |
|---|---|
| Escopo | **Pronta para implementar.** A UF é só um **critério de seleção**: não muda alíquota, base, MVA nem tratamento. Nenhuma regra fiscal nova |
| Contrato da API | **Fechado na seção 4** (aditivo). Back e front em paralelo |
| Migration | Uma coluna nullable em `fronteira_rules`. **Número a conferir pelo dev** na master (que usa até V91_95) e nas branches abertas: o próximo livre acima do maior |
| Variável de ambiente | Nenhuma: regra sem UF calcula exatamente como hoje (CT-01, CT-12). Reversão no R-02 |
| Perguntas | P-01 a P-04 decididas pela recomendação; o Tony pode reverter. **Nada bloqueia** |

**Atenção para o dev:** o código das specs de 28/12 e 30/12 (`Subject`, `matchesCriteria`, `CfopSelection` com `Subject.cfops()`, `POST /regras/itens`) está na **master**, não na `feature/painel-captura-completude`. Partir da master.

**Definição única:** **UF do fornecedor** = `document.getIssuer().uf()` (UF do emitente no XML da NF-e), sem espaços e em maiúsculas. É a mesma UF que o cálculo já usa para a alíquota interestadual e para a região de origem (`FronteiraCalculator`, `SUL_SUDESTE_UFS`).

## 1. O que existe e é reaproveitado

| O quê | Onde |
|---|---|
| UF do emitente | `GoodsInvoice.getIssuer().uf()`; `Uncharged.emitenteUf`; `Line.uf` (UF da linha do extrato, mostrada em "NF 710RN") |
| Região de origem (AGREGACAO) | `FronteiraRule.originRegion` (`SUL_SUDESTE` / `DEMAIS_REGIOES`), sem peso na `specificity` |
| Recorte do topo | `FronteiraService.report(..., cfops)` → `cfopSelection` → bloco `cfopFilter` (`CfopSelection` + `CfopSelectionTotals`): "o relatório continua inteiro e este bloco diz quais linhas casam" (CF-RN-24) |
| Casamento da regra | `FronteiraCalculator.matchesCriteria` / `Subject.accepts` (spec 28/12, FR-CF-21), usado no `bestMatch` e na busca `POST /fronteira/regras/itens` |
| Front | `taxify-front/src/app/features/fronteira/fronteira.component.{ts,html}`: filtro de CFOP no topo (`app-chips-input`, `cfops` na URL), modal da regra (seção "Onde vale"), `ruleScope`, `hasFilters`/`filterSummary` |

## 2. Problema, objetivo e medida

**Problema.** O Fiscal confere por estado de origem (ex.: "todas as notas de RN do mês", alíquota interestadual e acordos diferentes por UF) e hoje rola a lista inteira. E não consegue dar a uma regra um tratamento só para fornecedores de uma UF sem cadastrar regra por fornecedor (CNPJ).

**Objetivo.** Recortar a conferência por UF do fornecedor e permitir regra que valha só para algumas UFs.

**Medida.** No paralelo com a Camila: uma empresa e um mês, recorte por UF bate com a planilha (mesmas notas e totais); regras por CNPJ que existiam só para "pegar uma UF" podem ser trocadas por uma regra com UF.

## 3. Usuários e cenário

FISCAL (carteira, `users_companies`) e ADMIN (escritório), como hoje. Nenhuma rota nova: permissões, 404 para empresa de outro escritório ou fora da carteira, escritório bloqueado (relatório, filtro e busca funcionam; salvar regra continua bloqueado) e teste grátis **iguais aos de hoje**. Sem serviço de plano novo. Regra geral (plataforma) com UF: só com `assertCanManageGlobalRules`, como hoje (F1-RN-15 não muda).

## 4. Regras de negócio

### 4.1 Comum

| Regra | Descrição |
|---|---|
| **FR-UF-01 Lista de UFs** | Normalização: tira espaços, maiúsculas, remove duplicados sem erro, ordena em ordem alfabética. Válidas: as **27 siglas** (AC, AL, AP, AM, BA, CE, DF, ES, GO, MA, MT, MS, MG, PA, PB, PR, PE, PI, RJ, RN, RS, RO, RR, SC, SP, SE, TO), numa constante única no backend (ex.: `domain/fiscaldocument/UfFilter.java`, no molde do `CfopFilter`, com `of`, `values`, `isEmpty`, `matches(uf)`). "EX" e qualquer outro valor = inválido. Até 27 valores. Vazio ou nulo = qualquer UF |
| **FR-UF-02 Item/nota sem UF** | Documento cuja UF do emitente está vazia **não casa** com filtro nem regra que tenham UF (como o item sem CFOP, FR-CF-04) |

### 4.2 Filtro do topo (conferência)

| Regra | Descrição |
|---|---|
| **FR-UF-10 Parâmetro** | `GET /fronteira?ufs=MG,RN` (vírgula ou repetido, como `cfops`). Inválido → 400 `error.ufFilter.invalid` (seção 5.3) |
| **FR-UF-11 UF da linha** | Linha do extrato **com nota**: a UF do emitente do XML (`nota.emitenteUf`, campo novo). Linha **sem XML** (SEM_XML, SO_RESUMO): a UF da própria linha do extrato (`Line.uf`), ver P-01. Entrada sem cobrança: `emitenteUf` |
| **FR-UF-12 Combinação** | `cfops` e `ufs` combinam com **E**: a linha casa se passa no filtro de CFOP (regra de hoje, FR-RV-07) **e** no de UF. Só UF: casa pela FR-UF-11. Só CFOP: idêntico a hoje. Linha sem XML com filtro de CFOP continua nunca casando (CF-RN-22), mesmo que a UF case |
| **FR-UF-13 Bloco de recorte** | O bloco `cfopFilter` (nome mantido para não quebrar o front) passa a vir **quando `cfops` ou `ufs` não estão vazios**, com o campo novo `ufs` (lista canônica, `[]` sem UF). `matchingLines`, `matchingUncharged`, `linesWithoutXml` e `totals` são do recorte combinado. **O resumo do mês, as linhas, `semCobranca`, `previaIcms` e a guia não mudam** (CF-RN-24 continua): o recorte é só de tela |
| **FR-UF-14 Log** | O log `fronteira cfop cut` ganha `{n} uf(s)` (contagem; nunca a sigla junto de CNPJ ou nota) |

### 4.3 Regra (Onde vale)

| Regra | Descrição |
|---|---|
| **FR-UF-20 Campo** | `FronteiraRule.ufs`: lista opcional em **todos os tipos** (ALIQUOTA_INTERNA, ST_MVA, SIMPLES_PERCENTUAL, AGREGACAO, FORMULA), normalizada pela FR-UF-01. Vazio = qualquer UF. Não substitui os critérios obrigatórios de ST_MVA e AGREGACAO (FR-CF-03 vale igual) |
| **FR-UF-21 Casamento** | `Subject` ganha `uf` (FR-UF-02, definição única). `matchesCriteria`: com `ufs` preenchida, casa só se `subject.uf` está na lista. **E** com os demais critérios, **OU** entre as UFs. Por ser o mesmo predicado, vale no `bestMatch` (inclusive `cargaLiquidaRule` e `agregacaoRule`) e na busca `POST /regras/itens` sem reescrever a comparação (R-01 da spec 28/12) |
| **FR-UF-22 Especificidade** | `specificity` soma **+3** quando a regra tem UF (qualquer tamanho de lista). Ordem: produto 1000 > fornecedor 500 > CEST 100 > NCM (10 + tamanho, mínimo 12) > CFOP 5 > **UF 3** > empresa 1. Justificativa: CFOP + UF + empresa = 9 < 12, então **qualquer NCM continua vencendo** (invariante da spec 28/12); o CFOP (operação) é mais estreito que a UF (muitos fornecedores), então vence a UF; a UF é mais estreita que "da empresa". Empate: a criada por último, como hoje. Ver P-02 |
| **FR-UF-23 Região de origem (AGREGACAO)** | **Convivem**, as duas com **E**, sem mudar nada nas regras atuais: `originRegion` continua com o mesmo casamento e **peso 0**. Validação ao salvar: com `regiaoOrigem` e `ufs` preenchidas, **todas** as UFs precisam ser da região (SUL_SUDESTE = SP, RJ, MG, ES, PR, SC, RS, a constante que já existe; DEMAIS_REGIOES = as outras 20); senão 400 `error.fronteira.rule.invalid` "Regra inválida: a UF BA não é da região de origem escolhida (Sul/Sudeste)." (evita regra que nunca casa). Ver P-03 |
| **FR-UF-24 Texto de escopo** | `scope(rule)` (memória de cálculo), coluna "Vale para" da tabela de regras (`ruleScope`), resumo do "Onde vale" e PDF de regras usadas: "UF MG, RN" depois do CFOP e antes de "desta empresa". Até 3 por extenso; acima, "UF MG, RN, SP +2" com a lista no tooltip (igual FR-CF-11). Quando uma regra com UF é usada, a memória ganha a linha "Regra por UF: o fornecedor é de MG; a regra vale para MG, RN" |
| **FR-UF-25 Editar** | Mudar as UFs volta a regra para "a conferir" (já é assim no `update`) e o relatório recalcula na hora |
| **FR-UF-26 Busca de itens** | `POST /regras/itens` aplica `ufs` do corpo (validada) e ganha `ufsDoMes`: as UFs dos itens que passam em **todos os critérios menos a UF**, com a contagem, ordenadas por contagem decrescente e depois pela sigla (sugestão clicável, como `cfopsDoMes`). `itens[].uf` já existe |

## 5. Contrato da API (aditivo)

Base `/api/v1/fronteira`. Nenhuma rota nova. Campos novos **sempre presentes** (`[]`, nunca ausentes).

### 5.1 Relatório `GET /fronteira?companyId=&periodo=&cfops=&ufs=`

| Onde | Campo novo | Regra |
|---|---|---|
| query | `ufs` (string[], vírgula ou repetido) | FR-UF-10 |
| `lines[].nota` (`NoteRef`) | `emitenteUf` (string \| null) | UF do emitente do XML (FR-UF-11) |
| `cfopFilter` (`CfopSelection`) | `ufs` (string[]) | FR-UF-13. O bloco é `null` só quando `cfops` **e** `ufs` estão vazios |

Exemplo (`?cfops=2102&ufs=rn,MG,MG`):
```json
"cfopFilter": { "cfops": ["2102"], "ufs": ["MG", "RN"], "matchingLines": [3, 7],
  "matchingUncharged": ["0b6f1c1e-0000-4000-8000-0000000000a1"], "linesWithoutXml": 1,
  "totals": { "notes": 2, "invoicesAmount": 3000.00, "icmsCharged": 270.00, "icmsCalculated": 270.00,
              "chargedAbove": 0.00, "chargedBelow": 0.00, "unchargedCount": 1, "unchargedPreview": 135.00 } }
```
Ordem e paginação: as de hoje (o relatório não pagina; `matchingLines` crescente).

### 5.2 Regras e busca

| Onde | Campo | Regra |
|---|---|---|
| `RuleInput` (POST/PUT `/regras`, `/regras/geral`, corpo de `POST /regras/itens`) | `ufs` (string[] \| null) | FR-UF-20; aceita "mg" (normaliza). PUT substitui a regra inteira: **o front sempre manda `ufs`** (`[]` sem UF) |
| `Rule` (saída) | `ufs` (string[]) | Normalizada, alfabética; `[]` sem UF |
| `POST /regras/itens` resposta | `ufsDoMes: [{ "uf": "MG", "itens": 12 }]` | FR-UF-26 |

### 5.3 Erros

| Situação | Status | `code` | `message` (pt) |
|---|---|---|---|
| UF inválida no filtro do topo | 400 | `error.ufFilter.invalid` (novo) | "UF XX inválida no filtro - use a sigla do estado (ex.: MG)." Campo extra no topo: `value` |
| UF inválida na regra ou na busca | 400 | `error.fronteira.rule.invalid` | "Regra inválida: UF XX inválida - use a sigla do estado (ex.: MG)." |
| UF fora da região de origem | 400 | `error.fronteira.rule.invalid` | FR-UF-23 |
| Empresa de outro escritório / fora da carteira | 404 | o de hoje | o de hoje |

Não há limite de quantidade com erro: 27 siglas válidas, duplicadas somem.

### 5.4 Front: modelo

`core/models/fronteira.model.ts`: `NoteRef.emitenteUf`, `CfopSelection.ufs`, `FronteiraRuleInput.ufs?`, `FronteiraRuleDTO.ufs`, `FronteiraRuleItemsDTO.ufsDoMes` (`{uf, itens}`). Serviço: `report(..., cfops, ufs)`.

### 5.5 Textos (pt)

| Lugar | Texto |
|---|---|
| Filtro do topo | Rótulo "UF do fornecedor", ao lado do "CFOP"; multi-seleção com as 27 siglas, as UFs presentes no mês primeiro (de `nota.emitenteUf`, `Line.uf` e `emitenteUf`). Na URL `ufs=MG,RN`, como `cfops` |
| Resumo do recorte | "{n} nota(s) de MG, RN com CFOP 2102" (só UF: "de MG, RN"; só CFOP: o texto de hoje) |
| Campo da regra | "UF do fornecedor (vazio = todas)", dica "Estado do emitente da nota." |
| Chips da busca | `ufsDoMes` clicáveis, somam ao campo |

## 6. Modelo de dados

| Tabela | Mudança |
|---|---|
| `fronteira_rules` | `ufs varchar(100) null`: siglas normalizadas, alfabéticas, separadas por vírgula sem espaço (27 × 2 + 26 = 80). `null` = qualquer UF; **nunca string vazia** |

Migration `V91_xx__FronteiraRuleUfs extends TableMigration` (`column("ufs", "varchar(100)")`), no padrão da `cfops`; número conferido pelo dev. Entidade: `FronteiraRule.ufs` + `getUfList()`. Tabela pequena, lida por empresa: sem índice. Nenhuma tabela grande muda; o filtro do topo trabalha sobre o relatório já carregado (sem consulta nova; `emitenteUf` vem do documento já carregado, sem N+1).

## 7. Critérios de aceite

| CA | RN | Dado / Quando / Então |
|---|---|---|
| CA-01 | FR-UF-20, 21 | Dado o mês sem nenhuma regra com UF, quando o relatório abre, então valores, tratamentos, regras usadas e memórias são idênticos aos de antes do deploy (golden) |
| CA-02 | FR-UF-21 | Dada regra com UF [MG], quando o item é de fornecedor de BA, então a regra não vale para ele |
| CA-03 | FR-UF-22 | Dadas duas regras do mesmo NCM, uma sem UF e outra com UF [MG], então no item de MG vence a com UF e no de BA, a sem UF; regra só com UF perde para qualquer regra de NCM |
| CA-04 | FR-UF-12, 13 | Dado o filtro do topo `cfops=2102&ufs=RN`, então `cfopFilter.matchingLines` traz só as linhas de RN com CFOP 2102 e os totais desse recorte |
| CA-05 | FR-UF-13 | Com e sem `ufs`, o `summary`, as `lines`, `semCobranca`, `previaIcms` e a guia são idênticos |
| CA-06 | FR-UF-10, 01 | `ufs=mg, MG ,RN` normaliza para `["MG","RN"]`; `ufs=XX` responde 400 `error.ufFilter.invalid` |
| CA-07 | FR-UF-23 | AGREGACAO com região SUL_SUDESTE e UF [BA]: 400; com [MG, SP]: salva; regras AGREGACAO existentes calculam igual |
| CA-08 | FR-UF-24, 26 | Regra com UF mostra "UF MG" na tabela, no "Onde vale", no PDF e na memória ("Regra por UF ..."); a busca mostra `ufsDoMes` e respeita `ufs` |
| CA-09 | Seção 3 | Outro escritório: 404; escritório bloqueado: relatório, filtro e busca 200, salvar regra bloqueado |

## 8. Casos de teste (dados fictícios)

Empresa de PE fictícia, regime normal, mês 2026-12, sem regra de produto. Fornecedores fictícios: F-MG (CNPJ 11.222.333/0001-81, MG, interestadual 7%), F-BA (CNPJ 22.333.444/0001-81, BA, 12%) e F-RN (RN, 12%). Item padrão vProd 1.000,00, NCM 85044010, CFOP 6102 (entrada 2102), sem IPI/frete/ST. Modal 20,5% conferida. Tratamento sem encerramento: `base × interna − crédito`, escala 2, HALF_UP (regra de hoje). As alíquotas das regras são **fictícias, só para a conta**.

| CT | Cenário | Esperado |
|---|---|---|
| CT-01 | Sem regra com UF. Item F-MG (crédito 70,00) | 1.000,00 × 20,5% − 70,00 = **135,00**, igual a hoje |
| CT-02 | Regra A: ALIQUOTA_INTERNA NCM 8504, UF [MG], 18%. Item F-MG | 1.000,00 × 18% − 70,00 = **110,00**; memória "Regra por UF: o fornecedor é de MG; a regra vale para MG" |
| CT-03 | Mesma A. Item F-BA (crédito 120,00) | A não casa: 1.000,00 × 20,5% − 120,00 = **85,00** |
| CT-04 | Especificidade: X NCM 8504 sem UF, 19% (14+1 = 15); A NCM 8504 UF [MG], 18% (14+3+1 = 18). Item F-MG | Vence A: **110,00**. Item F-BA: vence X, 1.000,00 × 19% − 120,00 = **70,00** |
| CT-05 | Z sem NCM, UF [MG], 17% (3+1 = 4) contra X (15). Item F-MG | Vence X: 1.000,00 × 19% − 70,00 = **120,00** |
| CT-06 | C NCM 8504, CFOP [2102], 16% (14+5+1 = 20) contra A (18). Item F-MG 6102 | Vence C: 1.000,00 × 16% − 70,00 = **90,00** |
| CT-07 | Documento sem UF do emitente, regra A | Não casa (FR-UF-02): modal **135,00** (crédito 70,00) |
| CT-08 | Validação: ["mg","MG"," rn "]; ["XX"]; []; null | Grava "MG,RN"; 400; `null`; `null` (saída `[]`) |
| CT-09 | Topo: linhas 1 (F-MG, 6102), 2 (F-RN, 6102), 3 (F-RN, 6910), 4 (sem XML, extrato RN), entrada sem cobrança F-RN 6102. `ufs=RN` | `matchingLines=[2,3,4]`, `matchingUncharged` = a de RN, `linesWithoutXml=1` |
| CT-10 | Mesmo mês, `ufs=RN&cfops=2102` | `matchingLines=[2]` (3 é 2910; 4 sem XML nunca casa com CFOP), entrada de RN casa |
| CT-11 | Mesmo mês, com e sem `ufs` | `summary`, `lines`, `semCobranca`, `previaIcms` e guia byte a byte iguais (JSON comparado sem o bloco `cfopFilter`) |
| CT-12 | Regressão golden: o teste golden do cálculo da Fronteira e um mês de homologação inteiro sem regra com UF, antes e depois | `NoteCalc` idêntico (valor, mínimo, máximo, tratamento, regras usadas, memória) |
| CT-13 | AGREGACAO NCM 2203, SUL_SUDESTE, UF [BA] / [MG,SP] / DEMAIS_REGIOES + [RN] | 400 / salva / salva. Regras AGREGACAO antigas (sem UF): mesmo resultado do golden |
| CT-14 | Busca `POST /regras/itens` NCM 8504, UF vazia, itens de F-MG (2) e F-BA (1) | `ufsDoMes=[{MG,2},{BA,1}]`; com `ufs=[BA]`: 1 item |
| CT-15 | Virada de mês: nota F-MG de 31/12/2026 23:30 e de 01/01/2027 00:10 (Recife), `periodo=2026-12&ufs=MG` | Só a de 31/12 (limites do relatório) |
| CT-16 | Isolamento: escritório B pede empresa do A com `ufs=MG` (relatório e busca) | 404, corpo sem dado |
| CT-17 | Escritório bloqueado | Relatório com `ufs`, busca: 200; `POST /regras`: bloqueado como hoje |
| CT-18 | Concorrência: dois usuários editam a mesma regra (um muda UF, outro alíquota) | Vale o último a salvar, regra "a conferir"; sem lock novo (não há rotina) |

## 9. Tarefas por agente

Contrato fechado na seção 5: **back e front em paralelo.**

| Tarefa | Agente | Entrega |
|---|---|---|
| **B-01** | dev-backend-taxify | `UfFilter` + validação (FR-UF-01); migration (número livre) + `FronteiraRule.ufs`/`getUfList()`; `RuleInput.ufs`/`Rule.ufs`; validação no `FronteiraRuleService.apply`, inclusive FR-UF-23. Testes CT-08, CT-13 |
| **B-02** | dev-backend-taxify | `Subject.uf`, `matchesCriteria` com UF, `specificity` +3, `scope` e linha "Regra por UF", PDF de regras (FR-UF-21, 22, 24). Testes CT-01 a CT-07, CT-12 (golden) |
| **B-03** | dev-backend-taxify | Filtro do topo: `ufs` no `FronteiraResource.report`, `NoteRef.emitenteUf`, seleção combinada E e `CfopSelection.ufs` (FR-UF-10 a 14), `error.ufFilter.invalid`. Busca: `ufs` e `ufsDoMes`. Testes CT-09 a CT-11, CT-14 a CT-17 |
| **F-01** | dev-frontend-taxify | Modelo e serviço (5.4). Filtro "UF do fornecedor" no topo, multi-seleção, `ufs` na URL (ler e gravar como `cfops`), texto do recorte (5.5), `hasFilters`/`filterSummary` |
| **F-02** | dev-frontend-taxify | Modal da regra: campo "UF do fornecedor (vazio = todas)" em todos os tipos, `openRuleForm` copia, `saveRule` sempre manda `ufs`; `ruleScope` com "UF ..." (até 3 + tooltip); chips `ufsDoMes` na busca; linha de precedência: "A mais específica vence: produto, fornecedor, CEST, o NCM mais longo, o CFOP e a UF; a da empresa vence a geral." |
| **Q-01** | qa-taxify | CT-01 a CT-18 por HTTP real; CT-11 e CT-12 com JSON comparado; tela no Chrome headless (filtro do topo com CFOP + UF, URL, modal, tabela de regras) |

## 10. Riscos e fora do escopo

- **R-01 Linha sem XML com UF do extrato.** A UF da linha do extrato pode divergir da do XML; só é usada quando não há XML (FR-UF-11). Se o Tony preferir, linha sem XML nunca casa (P-01, uma linha).
- **R-02 Rollback alarga regras.** A imagem anterior ignora `ufs`: regra com UF passaria a valer para todas as UFs. Antes de subir a anterior: `UPDATE fronteira_rules SET enabled = 0 WHERE ufs IS NOT NULL AND deleted = 0;` guardando os ids (o devops anexa ao plano de rollback).
- **R-03 Busca e cálculo divergirem.** Mitigado por predicado único (FR-UF-21) e teste que confere o mesmo item nos dois.
- **Go-live:** esteira normal (revisão, QA, suíte), deploy autorizado da fila; sem SES, jurídico ou infra.
- **Fora do escopo:** "exceto estas UFs"; UF do destinatário; filtro por UF fora da Fronteira; mudar alíquota ou tratamento pela UF; peso para a região de origem.

## 11. Perguntas em aberto

Nenhuma bloqueia; decididas pela recomendação, o Tony pode reverter.

| P | Pergunta | Opções | Recomendação | Impacto se for diferente |
|---|---|---|---|---|
| P-01 | No filtro do topo, a linha do extrato sem XML entra pelo UF do extrato? | (a) sim, pela `Line.uf`; (b) nunca casa, como no CFOP | **(a)**: o Fiscal quer ver tudo de RN, inclusive o que falta XML; a UF está no próprio extrato | (b) muda uma linha no B-03 e o CT-09 (`matchingLines=[2,3]`) |
| P-02 | Peso da UF | +3 (abaixo do CFOP); +7 (acima do CFOP); +2 | **+3**: preserva "qualquer NCM vence" e "CFOP vence UF" | +7: regra só de UF vence regra só de CFOP; muda uma constante e o CT-06 |
| P-03 | UF × região de origem | (a) convivem, E, validação de coerência; (b) migrar região para lista de UFs | **(a)**: nenhuma regra atual muda | (b) exige migration de dados e regressão de todas as AGREGACAO |
| P-04 | Chave `TAXIFY_*` | Não; sim (`TAXIFY_FRONTEIRA_RULE_UF_ENABLED=false`) | **Não**: sem chamada externa, regra sem UF idêntica a hoje (CT-12) | Meia hora a mais: ignorar `ufs` no cálculo e esconder o campo |
