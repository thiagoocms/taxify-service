# Reforma Tributária: Calculadora de IBS/CBS (simulação de uma operação)

> Feature nova, item "Calculadora" do grupo Reforma Tributária do menu
> ([menu lateral agrupado](2026-11-28-menu-lateral-agrupado.md), P-MENU-01). Escrita pelo po-taxify em 2026-11-28, com a
> decisão do Tony do mesmo dia: **simular IBS/CBS de uma operação**.
>
> Caminhos relativos a `C:\workspace\taxify` (backend) e `C:\workspace\taxify-front` (frontend). Pacote base
> `br.com.cshub.taxify` (abreviado `…`).
>
> Depende de:
> - [Alíquotas de IBS/CBS por ano (F1a-0)](2026-11-27-aliquotas-ibs-cbs-por-ano.md): **já implementada**
>   (`domain/reform/IbsCbsRate`, `IbsCbsRateService.referenceList`, `GET /reform/ibs-cbs-rates`);
> - [Validador IBS/CBS pela tabela oficial (F1a)](2026-11-27-validador-ibs-cbs-tabela-oficial.md), **Parte A** (tabelas
>   oficiais, `ibs_cbs_class_codes`, `OfficialCatalog`, TO-RN-07 e TO-RN-11): **ainda não implementada** e **sem tabela
>   real carregada** (D-01 pendente);
> - [NCM inexistente ou fora de vigência (F2)](2026-11-27-ncm-inexistente-ou-fora-de-vigencia.md): opcional, só para
>   mostrar a situação do NCM.

## Status e decisões

| Item | Situação |
|---|---|
| O que a Calculadora faz | **Decidido pelo Tony em 2026-11-28:** simular IBS/CBS de uma operação. O usuário informa valor, ano, cClassTrib e/ou NCM; o **backend** calcula e devolve a memória de cálculo. Nada é gravado |
| Status | **Pronta para implementação** (decisões do Tony de 2026-11-28, abaixo) |
| Regra fiscal | **Decidido pelo Tony em 2026-11-28.** **P-CA-01 = (a):** o usuário informa a base pronta (valor da operação, sem IBS e CBS), cálculo por fora. **P-CA-02 = (a):** alíquota × (1 − pRed/100), com `pRedIBS` para o IBS UF e o municipal e `pRedCBS` para a CBS, lidos da tabela oficial de cClassTrib. **P-CA-12 = (b)** (decisão de 2026-11-28): sem V94 própria; a migration do F1a que criar `ibs_cbs_class_codes` já declara `ibs_reduction_percent` e `cbs_reduction_percent`. **P-CA-03 a P-CA-11:** seguem a recomendação desta spec |
| Pronta para implementar | Sim. O caminho **sem cClassTrib** (tributação integral do ano) funciona assim que sair; o caminho **com cClassTrib** depende da Parte A do F1a (com as colunas de redução, P-CA-12 = b) e da primeira tabela real (D-01). Até lá, com `classCode` a resposta é `NOT_CALCULATED`/`CLASS_TABLE_MISSING` |
| Nasce desligada | `TAXIFY_IBSCBS_SIMULATION_ENABLED=false`. Ligar na EC2 exige o paralelo (V-CA-1) e a aprovação do Tony |
| Serviço do plano | Nenhum novo (recomendação P-CA-10), como as alíquotas (P-03) |

### O que existe hoje (conferido no código em 2026-11-28)

| Item | Onde | Reaproveita? |
|---|---|---|
| Alíquotas por ano com status `LAW`/`PENDING`/`ESTIMATE`, fundamento e link | `domain/reform/IbsCbsRate.java`, `enumerated/IbsCbsRateStatus.java`, migrations `V24`, `V80`, `V81` | Sim: fonte única das alíquotas |
| Leitura pelos escritórios | `rest/ReformResource.java` (`GET /reform/ibs-cbs-rates`, `GET /reform/features`) | Sim: a rota nova entra no mesmo recurso |
| Fórmula da conferência `base × alíquota × (1 − redução)`, centavos `HALF_UP` | `service/fiscalcheck/Money.tax` (intermediário com 10 casas, final com 2) | Sim: **mesma fórmula**, para a Calculadora e a conferência nunca divergirem (P-CA-06) |
| CSTs tributados pelo motor: `000` e `200` | `service/fiscalcheck/IbsCbsItemCheck.TAXED_CSTS` | Sim (P-CA-03) |
| POST que só lê, liberado no escritório bloqueado | `security/ReadOnlyOperation` + `FirmAccessInterceptor` (ex.: `FronteiraResource`) | Sim |
| Tela de consulta das alíquotas | `taxify-front/src/app/features/reform/ibs-cbs-reference/` | Sim: mesmo padrão visual e mesmo serviço |
| Erro único | `dto/ErrorDetailsDTO` | Sim |
| Tabela oficial de cClassTrib | **Não existe no código** (nenhuma classe `OfficialTable*`, nenhuma migration V90+). Spec F1a pronta, sem implementação | Dependência |
| Percentual de redução por cClassTrib | **Não existe em lugar nenhum.** O layout A.4 do F1a não tem coluna de redução (e recusa colunas desconhecidas) | Esta spec acrescenta (colunas na migration do F1a, P-CA-12 = b; CA-RN-05) |
| Alíquota de IBS própria de cada UF ou município | **Não existe.** `ibs_cbs_rates` tem uma referência nacional por ano (fora do escopo do F1a-0) | Fora do escopo (seção 13) |
| Tabela NCM | Spec F2, sem implementação | Opcional |

### Regra fiscal: o que tem fonte e o que não tem

| Elemento | Fonte | Situação |
|---|---|---|
| Alíquotas do ano | Linha de `ibs_cbs_rates`, com `legalBasis` e `sourceUrl` cadastrados pelo admin da plataforma | Com fonte (o cadastro). A linha de 2026 cita "LC 214/2025", artigo ainda a completar (P-AL-01, aberta) |
| Base de cálculo | LC 214/2025, art. 12, caput ("valor da operação") e § 2º, I (o IBS e a CBS não integram a própria base): **o material consultado cita; a validar pelo Fiscal** no texto compilado do Planalto, que tem alterações da LC 227/2026 | **P-CA-01, bloqueia** |
| Redução por cClassTrib | Colunas `pRedIBS` e `pRedCBS` da tabela de classificação do IBS e da CBS (IT 2025.002, Portal Nacional da NF-e): **o material de mercado cita; o nome exato das colunas e a versão vêm do D-01** | **P-CA-02, bloqueia** |
| Quais CSTs se calculam | Descrições dos CSTs na mesma tabela oficial (000 tributação integral; 200 alíquota reduzida: a confirmar no D-01) | P-CA-03, recomendação aceitável |
| Arredondamento | O mesmo do motor (`Money.tax`). A NT pode fixar casas da alíquota efetiva (`pAliqEfet`): a validar | P-CA-06, recomendação aceitável |
| 2026 ano-teste | Linha 2026 `LAW` (CBS 0,9%, IBS UF 0,1%, IBS Mun 0%). O tratamento do valor destacado em 2026 (compensação, dispensa) **não é calculado aqui** | P-CA-04, aviso de texto a validar |

## 1. Problema e objetivo

**Problema.** Para responder "quanto dá de IBS e CBS nessa venda em 2027?" ou "essa redução do cClassTrib vale a pena?",
o Fiscal abre planilha, procura a alíquota do ano, procura a redução do código e faz a conta à mão. Cada um usa uma
alíquota de uma fonte diferente, e ninguém registra de onde veio o número. Com os clientes perguntando sobre a Reforma,
isso se repete várias vezes por semana.

**Objetivo.** Uma tela que, a partir de valor, ano, cClassTrib e/ou NCM, devolve CBS, IBS estadual, IBS municipal e o
total, **sempre com a memória de cálculo e a fonte de cada número** (linha da alíquota do ano e versão da tabela oficial),
usando só o que o Taxify já tem cadastrado. Nenhuma alíquota, redução ou regra no front.

| Como medir | Meta |
|---|---|
| Paralelo (V-CA-1): 20 simulações conferidas à mão pelo Fiscal (10 sem cClassTrib, 10 com CST 200) | 20 de 20 iguais ao centavo; diferença explicada antes de ligar |
| Tempo por simulação | de ~5 min (planilha) para < 1 min |
| Uso | contar chamadas por semana no log (sem meta nesta fase) |

## 2. Usuários e cenário

| Papel | O que faz | Frequência |
|---|---|---|
| FISCAL (com `INVOICES_VIEW` ou `TAX_ASSESSMENT_VIEW`, P-CA-07) | Simula uma operação para responder ao cliente ou conferir uma nota | Várias vezes por semana |
| ADMIN do escritório | O mesmo | Eventual |
| Admin da plataforma | Mantém as alíquotas (F1a-0) e a tabela oficial (F1a); não usa a Calculadora no console | — |

**Dado de cliente.** Nenhum: o usuário digita valor e códigos; nada vem de empresa nem de nota. Por isso não há carteira
nem `accounting_firm` no cálculo, e não existe "404 de outro escritório" (não há recurso de escritório na rota).

**Teste grátis.** Disponível, igual ao ativo.
**Escritório bloqueado.** Disponível: a rota é `POST` que só lê, anotada com `@ReadOnlyOperation` (não grava nada).
**Custo no SIEG: zero.** Nenhuma chamada externa.

## 3. Histórias

- H-CA-1. Como Fiscal, quero informar valor, ano e cClassTrib e ver CBS, IBS UF, IBS municipal e total, para responder ao
  cliente sem montar planilha.
- H-CA-2. Como Fiscal, quero ver cada passo da conta, a alíquota do ano com o status e o fundamento, e a versão da tabela
  de onde veio a redução, para conferir e confiar no número.
- H-CA-3. Como Fiscal, quero ser avisado quando o resultado usa alíquota que ainda não é lei, para não passar estimativa
  como valor oficial.
- H-CA-4. Como Fiscal, quero que a Calculadora diga claramente quando **não** sabe calcular (código desconhecido, fora de
  vigência, regime não simulado), em vez de devolver um número errado.
- H-CA-5. Como Fiscal, quero copiar a memória de cálculo, para colar no e-mail ou na planilha do cliente.

## 4. Regras de negócio

| RN | Regra |
|---|---|
| **CA-RN-01 Flag** | Com `TAXIFY_IBSCBS_SIMULATION_ENABLED=false` (padrão), a rota responde 404 `error.reform.simulation.disabled` e `GET /reform/features` traz `ibsCbsSimulation.enabled = false` (o menu esconde o item). Variável de ambiente: muda com o restart |
| **CA-RN-02 Entrada** | `year` obrigatório, inteiro de 2026 a 2040 (mesma faixa da AL-RN-03), senão 400 `error.reform.simulation.year.invalid`. `amount` obrigatório, decimal > 0 e ≤ 9.999.999.999,99, **no máximo 2 casas** (mais casas: 400, nunca arredondado), senão 400 `error.reform.simulation.amount.invalid`. `classCode` opcional, aparado, exatamente 6 dígitos, senão 400 `error.reform.simulation.class.code.invalid`. `ncm` opcional, aparado, sem pontos, exatamente 8 dígitos, senão 400 `error.reform.simulation.ncm.invalid`. `operationDate` opcional, `AAAA-MM-DD`, dentro do `year`, senão 400 `error.reform.simulation.date.invalid`. Pelo menos um de `classCode` e `ncm` é obrigatório (decisão do Tony: "NCM e/ou cClassTrib"), senão 400 `error.reform.simulation.code.required`. Cada 400 de campo traz `invalidField` no topo do corpo |
| **CA-RN-03 Alíquota do ano** | Lê a linha de `ibs_cbs_rates` do `year` (uma consulta). Sem linha: `outcome = NOT_CALCULATED`, motivo `NO_RATE_FOR_YEAR`. Linha com alguma das três alíquotas nula (só `PENDING` permite): `NOT_CALCULATED`, motivo `RATE_INCOMPLETE`. Com `LAW` e as três: `resultType = OFFICIAL`. Com `PENDING` ou `ESTIMATE` e as três: calcula com `resultType = REFERENCE` e aviso `RATE_NOT_LAW` (P-CA-05, coerente com a AL-RN-02 e a P-MENU-01). A resposta sempre traz a linha usada (status, fundamento, link) |
| **CA-RN-04 Classificação (cClassTrib)** | Com `classCode` informado: sem nenhuma versão de `IBS_CBS_CLASS_CODE` já ativada (F1a TO-RN-07), `NOT_CALCULATED`, motivo `CLASS_TABLE_MISSING` (**hoje é este o resultado**: a tabela não existe no código). Senão, aplica a TO-RN-07 do F1a: código desconhecido, `NOT_CALCULATED` com `CLASS_CODE_UNKNOWN`. Data de vigência: `operationDate` quando informada. Sem `operationDate`: o código precisa estar vigente em **todos** os dias do `year` com o mesmo CST e as mesmas reduções; se estiver vigente só em parte do ano, ou com CST ou reduções diferentes ao longo dele, 400 `error.reform.simulation.date.required` (com as linhas do ano no topo, campo `periods`: `validFrom`, `validTo`, `cst`, `ibsReduction`, `cbsReduction`; ajuste da revisão de 2026-11-28); se não estiver vigente em nenhum dia, `NOT_CALCULATED` com `CLASS_CODE_NOT_IN_FORCE` (P-CA-11). Tabela `STALE` (TO-RN-08): calcula, com aviso `CLASS_TABLE_STALE`. Linhas do mesmo código com vigências sobrepostas não acontecem (a importação do F1a recusa); se aparecerem, é catálogo quebrado: erro interno, nunca a escolha de uma delas |
| **CA-RN-05 Redução do cClassTrib** (depende de P-CA-02) | O CST é o da linha oficial vigente (coluna `cst`). **CST `000`:** reduções = 0, mesmo que a linha traga outro valor (aviso `REDUCTION_IGNORED` nesse caso). **CST `200`:** `ibsReduction` e `cbsReduction` vêm da linha (colunas de redução, seção 6); qualquer uma nula: `NOT_CALCULATED`, motivo `REDUCTION_MISSING`. A redução do IBS vale para o IBS UF e o IBS municipal. **Outro CST:** `NOT_CALCULATED`, motivo `CST_NOT_SIMULATED` ("CST {cst} ({descrição oficial}): a Calculadora não simula este regime nesta fase."), P-CA-03. A lista de CSTs calculados é a mesma constante do motor (`IbsCbsItemCheck.TAXED_CSTS`), extraída para um lugar comum, não copiada |
| **CA-RN-06 Só NCM** | Sem `classCode`, simula **tributação integral** (CST `000`, reduções 0) e devolve o aviso `NO_CLASS_CODE` ("Sem cClassTrib: simulado com tributação integral. O NCM não define redução nesta Calculadora; informe o cClassTrib para aplicar a redução."). O NCM **nunca** muda o cálculo nesta fase (P-CA-09). Com a tabela do F2 ativa (`ncm_codes`), mostra a situação do NCM (`IN_FORCE`, `NOT_IN_FORCE`, `UNKNOWN`) na data do CA-RN-04 (ou em 01/01 do `year` sem data); sem a tabela, `NOT_CHECKED`. NCM desconhecido ou fora de vigência é só aviso (`NCM_UNKNOWN`, `NCM_NOT_IN_FORCE`), não impede o cálculo |
| **CA-RN-07 Fórmula** (depende de P-CA-01 e P-CA-06) | `base = amount` (o usuário informa a base de cálculo, sem IBS/CBS; P-CA-01). Para cada tributo `t` ∈ {CBS, IBS_STATE, IBS_MUNICIPAL}, com alíquota nominal `a_t` (%, da CA-RN-03) e redução `r_t` (%, da CA-RN-05; IBS_STATE e IBS_MUNICIPAL usam `ibsReduction`): `amount_t = Money.tax(base, a_t, r_t)`, ou seja, `a_ef = a_t × (100 − r_t) / 100` com 10 casas `HALF_UP` (só quando `r_t ≠ 0`) e `amount_t = base × a_ef / 100` com **2 casas `HALF_UP`**. `ibsAmount = amount_IBS_STATE + amount_IBS_MUNICIPAL` (soma dos já arredondados, como a regra `vIBS = vIBSUF + vIBSMun` do motor). `totalAmount = ibsAmount + cbsAmount`. A `effectiveRate` exibida é `a_ef` com **4 casas `HALF_UP`** (só exibição; o valor usa as 10 casas). Tudo `BigDecimal`; nenhum `double` |
| **CA-RN-08 Memória de cálculo** | `calculationSteps` em ordem, cada passo com `label`, `formula` (texto pt com números no formato brasileiro) e `value`: (1) base informada; (2) alíquotas do ano com status e fundamento; (3) classificação (cClassTrib, CST, descrição, versão da tabela) ou "sem cClassTrib"; (4) uma linha por tributo com a conta completa (ex.: "CBS: 1.000,00 × 0,9000% × (1 − 60,0000%) = 1.000,00 × 0,3600% = 3,60"); (5) IBS = UF + Mun; (6) total. Com `NOT_CALCULATED`, os passos até onde deu e o motivo. Os textos são montados no backend (mensagens pt em `messages`), o front só exibe |
| **CA-RN-09 Avisos fixos** | `year = 2026`: aviso `TEST_YEAR` com o texto da P-CA-04 (a validar pelo Fiscal). Sempre: aviso `SIMULATION_ONLY` ("Simulação: não considera Imposto Seletivo, diferimento, crédito, split payment nem regimes específicos."). A ordem dos avisos é a da tabela de códigos da seção 5 |
| **CA-RN-10 Nada é gravado** | Nenhuma tabela nova de simulação, nenhum evento, nenhum histórico (P-CA-08). Duas instâncias: sem estado; a alíquota é lida do banco a cada chamada (AL-RN-08) e o catálogo segue a assinatura da TO-RN-11, então uma alteração feita na instância A vale na próxima simulação da instância B |
| **CA-RN-11 Custo** | No máximo 3 consultas por chamada: alíquota do ano, assinatura do catálogo de cClassTrib (TO-RN-11) e assinatura do catálogo de NCM (F2, só com `ncm` e tabela ativa). Sem consulta por linha |
| **CA-RN-12 Acesso** | Autenticado de escritório com `INVOICES_VIEW` **ou** `TAX_ASSESSMENT_VIEW` (P-CA-07, igual à P-MENU-04); sem nenhuma das duas: 403 `error.access.denied` (padrão do projeto). Sem dado de escritório na rota: o isolamento por `accounting_firm` não se aplica |

## 5. Contrato da API

Números em JSON como decimal (`"amount": 1000.00`); alíquotas e reduções com 4 casas, valores com 2. Datas `AAAA-MM-DD`;
`calculatedAt` ISO 8601 com o deslocamento de Recife.

| Método e rota | Quem | Corpo | Respostas |
|---|---|---|---|
| `POST /api/v1/reform/ibs-cbs-simulations` | CA-RN-12; `@ReadOnlyOperation` (liberado no bloqueado) | `{year, amount, classCode, ncm, operationDate}` | 200 `Simulation` (também com `outcome = NOT_CALCULATED`); 400 com os codes abaixo; 403; 404 `error.reform.simulation.disabled` |
| `GET /api/v1/reform/features` (existente) | autenticado | — | ganha `ibsCbsSimulation: {enabled}` |

**Simulation.**

| Campo | Tipo | Observação |
|---|---|---|
| `year`, `amount`, `classCode`, `ncm`, `operationDate` | eco da entrada normalizada | `classCode`/`ncm` aparados |
| `outcome` | `CALCULATED` \| `NOT_CALCULATED` | |
| `reasons` | `[{code, text}]` | vazio com `CALCULATED`; codes: `NO_RATE_FOR_YEAR`, `RATE_INCOMPLETE`, `CLASS_TABLE_MISSING`, `CLASS_CODE_UNKNOWN`, `CLASS_CODE_NOT_IN_FORCE`, `REDUCTION_MISSING`, `CST_NOT_SIMULATED` |
| `resultType` | `OFFICIAL` \| `REFERENCE` \| `null` | `null` com `NOT_CALCULATED` |
| `rate` | `{year, status, cbsRate, ibsStateRate, ibsMunicipalRate, legalBasis, sourceUrl}` \| `null` | a linha usada; `null` só com `NO_RATE_FOR_YEAR` |
| `classification` | `{situation, classCode, cst, cstDescription, description, validFrom, validTo, ibsReduction, cbsReduction, tableVersionLabel, tablePublishedOn, tableSourceUrl, tableSituation}` | `situation` ∈ `NOT_INFORMED`, `NO_TABLE`, `UNKNOWN`, `NOT_IN_FORCE`, `IN_FORCE`; sem `classCode` vem `{situation: NOT_INFORMED, cst: "000"}` (CA-RN-06) |
| `ncmInfo` | `{situation, code, description, tableVersionLabel}` | `situation` ∈ `NOT_INFORMED`, `NOT_CHECKED`, `UNKNOWN`, `NOT_IN_FORCE`, `IN_FORCE` |
| `taxes` | `[{tax, base, nominalRate, reduction, effectiveRate, amount}]` | sempre na ordem `CBS`, `IBS_STATE`, `IBS_MUNICIPAL`; vazio com `NOT_CALCULATED` |
| `totals` | `{cbsAmount, ibsStateAmount, ibsMunicipalAmount, ibsAmount, totalAmount}` \| `null` | |
| `calculationSteps` | `[{order, label, formula, value}]` | CA-RN-08; `value` texto já formatado |
| `warnings` | `[{code, text}]` | ordem: `RATE_NOT_LAW`, `CLASS_TABLE_STALE`, `REDUCTION_IGNORED`, `NO_CLASS_CODE`, `NCM_UNKNOWN`, `NCM_NOT_IN_FORCE`, `TEST_YEAR`, `SIMULATION_ONLY` |
| `calculatedAt` | data-hora | `Clock` de Recife |

Sem paginação nem ordenação (uma operação por chamada).

**Codes de erro (pt).**

| Code | Status | Texto | Extras |
|---|---|---|---|
| `error.reform.simulation.disabled` | 404 | "Recurso não encontrado." | — |
| `error.reform.simulation.year.invalid` | 400 | "Ano inválido. Use de 2026 a 2040." | `invalidField` |
| `error.reform.simulation.amount.invalid` | 400 | "Valor inválido: use um valor maior que zero, com até 2 casas decimais." | `invalidField` |
| `error.reform.simulation.class.code.invalid` | 400 | "cClassTrib inválido: informe 6 dígitos." | `invalidField` |
| `error.reform.simulation.ncm.invalid` | 400 | "NCM inválido: informe 8 dígitos." | `invalidField` |
| `error.reform.simulation.date.invalid` | 400 | "Data inválida: use uma data do ano escolhido." | `invalidField` |
| `error.reform.simulation.code.required` | 400 | "Informe o cClassTrib ou o NCM." | — |
| `error.reform.simulation.date.required` | 400 | "Este cClassTrib muda dentro do ano. Informe a data da operação." | `periods: [{validFrom, validTo, cst, ibsReduction, cbsReduction}]` |

**Textos dos motivos e avisos (pt).** `NO_RATE_FOR_YEAR` "Não há alíquotas de IBS/CBS cadastradas para {ano}.";
`RATE_INCOMPLETE` "As alíquotas de {ano} ainda não estão completas (status {status})."; `CLASS_TABLE_MISSING` "A tabela
oficial de cClassTrib ainda não foi carregada no Taxify."; `CLASS_CODE_UNKNOWN` "cClassTrib {c} não existe na tabela
{versão}."; `CLASS_CODE_NOT_IN_FORCE` "cClassTrib {c} não está vigente em {ano|data} (tabela {versão})."; `REDUCTION_MISSING`
"A tabela {versão} não traz o percentual de redução do cClassTrib {c}."; `CST_NOT_SIMULATED` (CA-RN-05); `RATE_NOT_LAW`
"Alíquotas de {ano} com status {Pendente|Estimativa}: resultado de referência, não oficial."; `CLASS_TABLE_STALE` "A
tabela de cClassTrib está há {n} dias sem atualização."; `REDUCTION_IGNORED` "CST 000: redução da tabela desconsiderada
(tributação integral)."; `NO_CLASS_CODE` (CA-RN-06); `NCM_UNKNOWN` "NCM {n} não existe na tabela {versão}.";
`NCM_NOT_IN_FORCE` "NCM {n} fora de vigência em {data}."; `TEST_YEAR` (P-CA-04); `SIMULATION_ONLY` (CA-RN-09).

**Exemplo** (números fictícios da tabela de teste, seção 10).

```json
POST /api/v1/reform/ibs-cbs-simulations
{"year": 2026, "amount": 1000.00, "classCode": "200010", "ncm": null, "operationDate": "2026-03-10"}

200
{
  "year": 2026, "amount": 1000.00, "classCode": "200010", "ncm": null, "operationDate": "2026-03-10",
  "outcome": "CALCULATED", "reasons": [], "resultType": "OFFICIAL",
  "rate": {"year": 2026, "status": "LAW", "cbsRate": 0.9000, "ibsStateRate": 0.1000, "ibsMunicipalRate": 0.0000,
           "legalBasis": "LC 214/2025: ...", "sourceUrl": "https://www.planalto.gov.br/ccivil_03/leis/lcp/lcp214.htm"},
  "classification": {"situation": "IN_FORCE", "classCode": "200010", "cst": "200", "cstDescription": "Teste: CST 200",
           "description": "Teste: redução A", "validFrom": "2026-01-01", "validTo": "2026-06-30",
           "ibsReduction": 40.0000, "cbsReduction": 60.0000, "tableVersionLabel": "TESTE v1",
           "tablePublishedOn": "2026-01-01", "tableSourceUrl": "https://exemplo.test/tabela", "tableSituation": "OK"},
  "ncmInfo": {"situation": "NOT_INFORMED"},
  "taxes": [
    {"tax": "CBS", "base": 1000.00, "nominalRate": 0.9000, "reduction": 60.0000, "effectiveRate": 0.3600, "amount": 3.60},
    {"tax": "IBS_STATE", "base": 1000.00, "nominalRate": 0.1000, "reduction": 40.0000, "effectiveRate": 0.0600, "amount": 0.60},
    {"tax": "IBS_MUNICIPAL", "base": 1000.00, "nominalRate": 0.0000, "reduction": 40.0000, "effectiveRate": 0.0000, "amount": 0.00}
  ],
  "totals": {"cbsAmount": 3.60, "ibsStateAmount": 0.60, "ibsMunicipalAmount": 0.00, "ibsAmount": 0.60, "totalAmount": 4.20},
  "calculationSteps": [
    {"order": 1, "label": "Base de cálculo", "formula": "Valor informado", "value": "R$ 1.000,00"},
    {"order": 4, "label": "CBS", "formula": "1.000,00 × 0,9000% × (1 − 60,0000%) = 1.000,00 × 0,3600%", "value": "R$ 3,60"}
  ],
  "warnings": [{"code": "TEST_YEAR", "text": "..."}, {"code": "SIMULATION_ONLY", "text": "..."}],
  "calculatedAt": "2026-11-28T10:15:00-03:00"
}
```

## 6. Modelo de dados

Nenhuma tabela de simulação (CA-RN-10).

### Colunas de redução em `ibs_cbs_class_codes` (dentro da migration do F1a que cria a tabela, P-CA-12 = b)

**Decisão de 2026-11-28:** não há V94 própria. A tabela ainda não existe e as V91 a V93 não foram feitas; uma migration
de número maior aplicada antes delas travaria o Flyway (sem out-of-order). A migration do F1a que criar
`ibs_cbs_class_codes` já declara as duas colunas abaixo.

Número: o próximo livre **depois da V93 do F2**; conferir na hora de implementar (a numeração da remodelagem e do F1a
muda com a ordem de merge).

| Coluna | Tipo | Observação |
|---|---|---|
| `ibs_reduction_percent` | decimal(7,4) null | % de redução da alíquota do IBS da linha oficial |
| `cbs_reduction_percent` | decimal(7,4) null | idem, CBS |

Tabela nova e pequena (centenas de linhas por versão). Como as colunas nascem com a tabela, nenhuma versão fica sem elas.

**Ajuste no layout A.4 do F1a (aditivo).** Duas chaves novas no mapeamento (TO-RN-14), **opcionais**: `ibs-reduction`
(padrão `PREDIBS`, alternativo `pRedIBS`) e `cbs-reduction` (padrão `PREDCBS`, alternativo `pRedCBS`). Valor vazio = nulo;
aceita `60`, `60,00`, `60.0000`; de 0 a 100, até 4 casas; fora disso, erro de linha "formato inválido". Os nomes reais
vêm do D-01. `rowSummary` ganha `withReduction` (linhas com as duas reduções preenchidas).

## 7. Variáveis de ambiente

| Variável | Padrão | Quem liga | Efeito |
|---|---|---|---|
| `TAXIFY_IBSCBS_SIMULATION_ENABLED` | `false` | Tony, depois do V-CA-1 | CA-RN-01 |

## 8. Logs

| Evento | Nível | Campos |
|---|---|---|
| `reform.simulation.done` | INFO | `year`, `outcome`, `reason` (primeiro motivo), `resultType`, `cst`, `hasClassCode`, `hasNcm`, `userId` |
| `reform.simulation.invalid` | INFO | `code` do erro, `userId` |

Nunca o valor (`amount`), o NCM nem o texto da memória: o valor digitado pode ser de uma operação real do cliente.

## 9. Critérios de aceite

| CA | Dado / Quando / Então | RN |
|---|---|---|
| CA-CA-01 | Dado a flag desligada, quando um FISCAL chama a rota, então 404 `error.reform.simulation.disabled`, e o menu não mostra "Calculadora" | 01 |
| CA-CA-02 | Dado 2026 `LAW` (0,9 / 0,1 / 0) e sem tabela de cClassTrib, quando simula 2026, `amount` 1000.00, só NCM 10063021, então `CALCULATED`, `OFFICIAL`, CBS 9.00, IBS UF 1.00, IBS Mun 0.00, total 10.00, avisos `NO_CLASS_CODE`, `TEST_YEAR`, `SIMULATION_ONLY`, `ncmInfo.situation = NOT_CHECKED` | 03, 06, 07, 09 |
| CA-CA-03 | Dado nenhuma tabela de cClassTrib ativada, quando simula com `classCode` 200010, então `NOT_CALCULATED`, motivo `CLASS_TABLE_MISSING`, `taxes` vazio | 04 |
| CA-CA-04 | Dado a tabela de teste ativa (seção 10), quando simula 2026, 1000.00, 200010, data 2026-03-10, então CBS 3.60, IBS UF 0.60, Mun 0.00, total 4.20, e a memória mostra "1.000,00 × 0,9000% × (1 − 60,0000%)" e a versão "TESTE v1" | 05, 07, 08 |
| CA-CA-05 | Dado 2027 `ESTIMATE`, quando simula 2027, então `resultType = REFERENCE` e aviso `RATE_NOT_LAW` | 03 |
| CA-CA-06 | Dado um cClassTrib de CST 410 vigente, então `NOT_CALCULATED`, `CST_NOT_SIMULATED`, nenhum valor | 05 |
| CA-CA-07 | Dado o cClassTrib 200010 (vigente só no 1º semestre de 2026) sem `operationDate`, quando simula 2026, então 400 `error.reform.simulation.date.required` com `periods` | 04 |
| CA-CA-08 | Dado um escritório bloqueado, quando o FISCAL simula, então 200 e nada é gravado | 10, 12 |
| CA-CA-09 | Dado um usuário só com `COMPANIES_VIEW`, então 403 | 12 |
| CA-CA-10 | Dado qualquer simulação, então o log não traz `amount`, NCM nem texto da memória | logs |
| CA-CA-11 | Dado o front, então nenhum número de alíquota, redução ou resultado é calculado no navegador (só exibido) | 07 |

## 10. Casos de teste

Tabela de cClassTrib **fictícia** de teste, versão "TESTE v1" (as reduções são números de teste, não da tabela oficial):

| CST | cClassTrib | Vigência | pRedIBS | pRedCBS | Descrição |
|---|---|---|---|---|---|
| 000 | 000001 | 2026-01-01, sem fim | 0 | 0 | "Teste: integral" |
| 000 | 000002 | 2026-01-01, sem fim | 10 | 10 | "Teste: integral com redução indevida" |
| 200 | 200010 | 2026-01-01 a 2026-06-30 | 40 | 60 | "Teste: redução A" |
| 200 | 200040 | 2026-01-01, sem fim | vazio | 60 | "Teste: sem redução de IBS" |
| 200 | 200050 | 2027-01-01, sem fim | 40 | 60 | "Teste: começa em 2027" |
| 410 | 410001 | 2026-01-01, sem fim | vazio | vazio | "Teste: imunidade" |

Alíquotas fictícias além da 2026 real: 2027 `ESTIMATE` CBS 8.8000, IBS UF 0.1000, Mun 0.0000; 2028 `ESTIMATE` CBS 8.0000,
IBS UF 1.0000, Mun 0.5000; 2029 `PENDING` só CBS 8.0000.

| CT | Entrada | Conta | Esperado | RN |
|---|---|---|---|---|
| CT-CA-01 | 2026, 1000.00, NCM 10063021 | 1000 × 0,9% = 9,00; 1000 × 0,1% = 1,00; 1000 × 0% = 0,00 | 9.00 / 1.00 / 0.00; IBS 1.00; total 10.00; `NO_CLASS_CODE` | 06, 07 |
| CT-CA-02 | 2026, 1234.56, NCM 10063021 | 1234,56 × 0,009 = 11,11104 → 11,11; × 0,001 = 1,23456 → 1,23 | 11.11 / 1.23 / 0.00; total 12.34 | 07 |
| CT-CA-03 | 2026, 1000.00, 200010, 2026-03-10 | CBS 0,9 × 0,4 = 0,36% → 3,60; IBS UF 0,1 × 0,6 = 0,06% → 0,60 | 3.60 / 0.60 / 0.00; total 4.20; `effectiveRate` 0.3600 e 0.0600 | 05, 07 |
| CT-CA-04 | 2026, 12.50, 200010, 2026-03-10 | CBS 12,50 × 0,36% = 0,045 → **0,05** (HALF_UP; HALF_EVEN daria 0,04); UF 12,50 × 0,06% = 0,0075 → 0,01 | 0.05 / 0.01 / 0.00; total 0.06 | 07 |
| CT-CA-05 | 2028, 1000.00, 200050, sem data | CBS 8 × 0,4 = 3,2% → 32,00; UF 1 × 0,6 = 0,6% → 6,00; Mun 0,5 × 0,6 = 0,3% → 3,00 | 32.00 / 6.00 / 3.00; IBS 9.00; total 41.00; `REFERENCE`, `RATE_NOT_LAW` | 03, 05, 07 |
| CT-CA-06 | 2027, 1000.00, 000001 | 1000 × 8,8% = 88,00; × 0,1% = 1,00 | 88.00 / 1.00 / 0.00; total 89.00; `REFERENCE` | 03 |
| CT-CA-07 | 2026, 1000.00, 000002 | CST 000: reduções 0 | 9.00 / 1.00 / 0.00; aviso `REDUCTION_IGNORED` | 05 |
| CT-CA-08 | 2026, 1000.00, 200040 | — | `NOT_CALCULATED`, `REDUCTION_MISSING` | 05 |
| CT-CA-09 | 2026, 1000.00, 410001 | — | `NOT_CALCULATED`, `CST_NOT_SIMULATED` com a descrição | 05 |
| CT-CA-10 | 2026, 1000.00, 999999 | — | `NOT_CALCULATED`, `CLASS_CODE_UNKNOWN` | 04 |
| CT-CA-11 | 2026, 1000.00, 200050, sem data | vigente em nenhum dia de 2026 | `NOT_CALCULATED`, `CLASS_CODE_NOT_IN_FORCE` | 04 |
| CT-CA-12 | 2026, 1000.00, 200010, sem data | vigente só até 30/06 | 400 `date.required`, `periods` = [{2026-01-01, 2026-06-30, 40, 60}] | 04 |
| CT-CA-13 | 2026, 1000.00, 200010, **2026-06-30** e **2026-07-01** | virada de vigência | 30/06: 4.20 `CALCULATED`; 01/07: `CLASS_CODE_NOT_IN_FORCE` | 04 |
| CT-CA-14 | 2025 e 2041 | — | 400 `year.invalid` | 02 |
| CT-CA-15 | `amount` 0, -1, 10.005, 10000000000.00 | — | 400 `amount.invalid` nos quatro (10.005 não é arredondado) | 02 |
| CT-CA-16 | `classCode` "20001", `ncm` "1006.30.21" | — | 400 `class.code.invalid`; NCM com pontos: 400 `ncm.invalid` | 02 |
| CT-CA-17 | sem `classCode` e sem `ncm` | — | 400 `code.required` | 02 |
| CT-CA-18 | 2026 com `operationDate` 2027-01-01 | — | 400 `date.invalid` | 02 |
| CT-CA-19 | 2030 (sem linha) | — | `NOT_CALCULATED`, `NO_RATE_FOR_YEAR`, `rate = null` | 03 |
| CT-CA-20 | 2029 `PENDING` só com CBS | — | `NOT_CALCULATED`, `RATE_INCOMPLETE` | 03 |
| CT-CA-21 | Sem tabela ativa, 200010 | — | `CLASS_TABLE_MISSING` | 04 |
| CT-CA-22 | Tabela ativada há 61 dias (Clock fixo) | — | calcula, aviso `CLASS_TABLE_STALE` | 04 |
| CT-CA-23 | Instância A ativa a tabela "TESTE v2"; simulação logo depois na B | — | B usa "TESTE v2" (assinatura TO-RN-11) | 10 |
| CT-CA-24 | 2027 alterado de `ESTIMATE` para `LAW` na instância A; simulação na B | — | `OFFICIAL` na B, sem restart | 10 |
| CT-CA-25 | Escritório bloqueado; trial; ativo | — | 200 nos três | 12 |
| CT-CA-26 | Usuários de dois escritórios diferentes, mesma entrada | — | respostas idênticas (sem dado de escritório) | 12 |
| CT-CA-27 | Contagem de consultas por chamada com cClassTrib e NCM, cache quente | — | ≤ 3 | 11 |
| CT-CA-28 | Clock 2026-12-31T23:59-03:00 com JVM em UTC | — | `calculatedAt` com `-03:00` e data 2026-12-31 | 09 |
| CT-CA-29 | Qualquer simulação | — | nenhuma linha nova em nenhuma tabela | 10 |

## 11. Tarefas por agente

O backend vem primeiro só em B-CA-01 (depende da Parte A do F1a); o contrato está fechado, então F-CA-01 pode rodar em
paralelo com B-CA-02.

| Id | Agente | Tarefa | Depende de |
|---|---|---|---|
| B-CA-01 | backend | Colunas de redução na migration do F1a que cria `ibs_cbs_class_codes` (P-CA-12 = b); chaves `ibs-reduction` e `cbs-reduction` no parser do cClassTrib (TO-RN-14) e na entidade das linhas; `withReduction` no `rowSummary`; testes do parser | F1a B-TO-1 a B-TO-3; P-CA-02 |
| B-CA-02 | backend | `IbsCbsSimulationService` e validação (CA-RN-02 a 09) sobre `IbsCbsRateRepository`, `OfficialCatalog` e (se existir) o catálogo NCM; extrair `TAXED_CSTS` e `Money.tax` para um lugar comum (`domain/reform/IbsCbsMath` ou similar), usado pelo motor e pela Calculadora, sem mudar o comportamento do motor; mensagens pt; rota no `ReformResource` com `@ReadOnlyOperation`; flag e campo em `ReformFeaturesDTO`; logs | B-CA-01 para o caminho com cClassTrib; P-CA-01 |
| B-CA-03 | backend | Testes unitários CT-CA-01 a 22 e integração (flag, 403, bloqueado, contagem de consultas, duas instâncias simuladas pelo cache) | B-CA-02 |
| F-CA-01 | frontend | Tela `/reforma/calculadora` em `features/reform/ibs-cbs-calculator/`: formulário (ano em lista vinda do `GET /reform/ibs-cbs-rates`, valor com máscara de moeda, cClassTrib com busca no `GET /reform/class-codes` quando existir, NCM, data opcional que aparece obrigatória após o 400 `date.required` com os `periods`); resultado com selo `Oficial`/`Referência`, tabela por tributo, totais, memória passo a passo, avisos, link do ato e da tabela; botão "Copiar memória" (texto puro dos passos); estado `NOT_CALCULATED` com o motivo em destaque; nenhuma conta no front | contrato |
| F-CA-02 | frontend | Item "Calculadora" no grupo Reforma Tributária (menu agrupado), visível com `ibsCbsSimulation.enabled` **e** (`INVOICES_VIEW` ou `TAX_ASSESSMENT_VIEW`); guard da rota com a mesma regra | F-CA-01, menu agrupado |
| Q-CA-01 | QA | CT-CA-01 a 29 por HTTP real no MySQL local, com a tabela fictícia importada pelo console (Parte A) e as alíquotas fictícias cadastradas; conferir as contas à mão; tela com flag ligada e desligada | B-CA-03, F-CA-02 |
| V-CA-1 | Fiscal | Paralelo: 20 simulações conferidas contra a planilha (10 sem cClassTrib, 10 com CST 200 da tabela real) | go-live |

## 12. Riscos e pré-requisitos de go-live

**Riscos.**
- **Catálogo e avaliador provisórios** (registro da revisão de 2026-11-28). Esta entrega usa `UnavailableClassCodeCatalog`
  e `UnavailableNcmCatalog` (sempre "sem tabela" / `NOT_CHECKED`). Quando o F1a (B-TO-3) e o F2 existirem, o
  `OfficialCatalog` implementa as portas `ClassCodeCatalog` e `NcmCatalog` e **os dois arquivos `Unavailable*` são
  apagados** (senão há bean duplicado e o Spring não sobe, ou a Calculadora continua sem tabela). E o avaliador único do
  F1a (PR-RN-07, `IbsCbsClassCodeEvaluator`) **é o `ClassCodeEvaluator` desta entrega** (ou o motor o reaproveita):
  um avaliador só para motor, painel e Calculadora.
- **Número de simulação tomado como valor oficial.** Mitigação: selo `Oficial`/`Referência`, avisos fixos
  (`SIMULATION_ONLY`, `TEST_YEAR`) e memória com a fonte.
- **Redução errada no D-01** (coluna mapeada trocada IBS × CBS). Mitigação: `withReduction` no `rowSummary`, CT-CA-03 com
  reduções diferentes para IBS e CBS, e o V-CA-1.
- **Tabela importada sem as colunas de redução** fica sem redução, e reimportar o mesmo arquivo é recusado (TO-RN-04, hash
  repetido). Mitigação: **as colunas nascem com a tabela (P-CA-12 = b), antes da primeira importação real (D-01)**; se não der, o admin importa uma versão convertida
  com outro `versionLabel`.
- **Divergência de centavos com notas reais** se a NT fixar o arredondamento da alíquota efetiva (P-CA-06). Mitigação:
  mesma fórmula do motor; se mudar, muda nos dois juntos.
- **Base informada errada pelo usuário** (com IBS/CBS dentro). Mitigação: rótulo do campo "Base de cálculo (valor da
  operação, sem IBS e CBS)" e o passo 1 da memória.

**Pré-requisitos de go-live.**
1. P-CA-01 e P-CA-02 respondidas pelo Tony/Fiscal.
2. Para o caminho com cClassTrib: Parte A do F1a em produção com as colunas de redução, D-01 feito com as colunas de redução e a
   primeira tabela real ativada.
3. Q-CA-01 aprovado e V-CA-1 com 20 de 20.
4. `TAXIFY_IBSCBS_SIMULATION_ENABLED=true` na EC2 com aprovação do Tony. Sem jurídico nem SES (não há e-mail nem dado
   de cliente).

## 13. Fora do escopo

- Alíquota própria de IBS por UF ou município (não existe no cadastro; F1a-0, seção 15). O IBS é dividido em UF e
  municipal com a referência nacional do ano.
- Cálculo "por dentro" (extrair IBS/CBS de um preço que já os contém), salvo decisão diferente na P-CA-01.
- CSTs além de 000 e 200 (alíquota fixa, diferimento, suspensão, monofásico, crédito presumido etc.), P-CA-03.
- Sugestão de cClassTrib a partir do NCM (P-CA-09).
- Imposto Seletivo, crédito, split payment, compensação de 2026 com PIS/COFINS.
- Comparação carga atual × Reforma (P-MENU-01, opção b) e simulação a partir de nota capturada (fase 2 possível:
  "simular este item" no detalhe da nota).
- Histórico de simulações (P-CA-08).

## 14. Perguntas em aberto

**Respondidas pelo Tony em 2026-11-28:** P-CA-01 = (a), P-CA-02 = (a) e P-CA-12 = (b); P-CA-03 a P-CA-11 seguem a recomendação.

**Bloqueavam o início do dev (respondidas):**

| P | Pergunta | Opções | Recomendação | Impacto se for diferente |
|---|---|---|---|---|
| **P-CA-01** | Base de cálculo: o que o usuário informa e o que entra nela? | (a) o usuário informa a base pronta ("valor da operação, sem IBS e CBS"), cálculo por fora; (b) informa o preço com IBS/CBS dentro e a Calculadora extrai (por dentro); (c) informa os componentes (preço, frete, seguro, outras despesas, descontos) e a Calculadora monta a base | **(a)**: o material cita a LC 214/2025, art. 12, caput (valor da operação) e § 2º, I (IBS e CBS fora da própria base); **a validar pelo Fiscal no texto compilado do Planalto**, incluindo o que a LC 227/2026 mudou e se ICMS/ISS/PIS/COFINS saem da base no período de transição. Não monta base, então não inventa o que entra nela | (b) acrescenta `amountType` no contrato e uma fórmula de divisão (`base = preço / (1 + soma das alíquotas efetivas)`) com regra de arredondamento própria; (c) exige a lista do art. 12 com fonte e é uma fase 2 |
| **P-CA-02** | A redução do cClassTrib entra como `alíquota × (1 − pRed/100)`, com `pRedIBS` para IBS UF e municipal e `pRedCBS` para CBS, lidos da tabela oficial? | (a) sim, das colunas da tabela oficial (seção 6); (b) cadastro manual de reduções pelo admin da plataforma; (c) não aplicar redução nesta fase | **(a)**: é a mesma conta que o motor já faz sobre o `gRed` do XML (`Money.tax`) e a fonte fica rastreável pela versão da tabela. Depende do D-01 confirmar que a planilha oficial traz as duas colunas | (b) cria um cadastro fiscal paralelo, sem fonte única; (c) a Calculadora só serve para CST 000 e o pedido do Tony fica pela metade |

**Têm recomendação aceitável (seguem a recomendação, decisão de 2026-11-28):**

| P | Pergunta | Opções | Recomendação | Impacto |
|---|---|---|---|---|
| P-CA-03 | Quais CSTs a Calculadora calcula? | (a) só 000 e 200; (b) também os de alíquota fixa e outros | **(a)**, os mesmos do motor; os outros dizem "não simulado" em vez de errar | (b) cada CST novo exige regra com fonte, em spec própria |
| P-CA-04 | 2026 ano-teste: o que dizer? | (a) calcular com 0,9% / 0,1% e aviso; (b) não calcular 2026 | **(a)**, com o texto a validar pelo Fiscal: "2026 é ano de teste da Reforma: valores destacados em documento, com o tratamento previsto na LC 214/2025 (artigo a indicar pelo Fiscal)". O fundamento da linha 2026 ainda está sem artigo (P-AL-01) | (b) perde o caso de uso mais comum até dezembro |
| P-CA-05 | Ano com alíquota `PENDING`/`ESTIMATE`: calcular? | (a) calcular como `REFERENCE`, com aviso; (b) recusar | **(a)**: é o que mais se pergunta (2027+) e o selo deixa claro; coerente com a P-MENU-01 | (b) a Calculadora não serve para 2027 até sair o ato |
| P-CA-06 | Arredondamento | (a) igual ao motor: alíquota efetiva com 10 casas, valor `HALF_UP` em centavos por tributo, IBS = soma dos arredondados; (b) alíquota efetiva arredondada a 4 casas antes (como o `pAliqEfet` do XML, a confirmar na NT) | **(a)** agora, para Calculadora e conferência baterem; o Fiscal confirma na NT durante o V-CA-1 | (b) muda `Money.tax` nos dois lugares; diferença de no máximo centavos |
| P-CA-07 | Quem usa | (a) `INVOICES_VIEW` ou `TAX_ASSESSMENT_VIEW`; (b) qualquer usuário logado; (c) permissão nova | **(a)**, igual à consulta de alíquotas (P-MENU-04) | (b)/(c) é só trocar a regra do guard e do menu |
| P-CA-08 | Histórico de simulações | (a) não gravar, botão "Copiar memória"; (b) gravar por usuário | **(a)**: o pedido é "sem gravar", e gravar valor digitado traz LGPD e retenção | (b) tabela nova, retenção e tela de histórico (fase 2) |
| P-CA-09 | NCM sugere o cClassTrib? | (a) não nesta fase; (b) sim, por tabela de correlação | **(a)**: não foi confirmada tabela oficial NCM × cClassTrib; os anexos da LC 214 listam NCMs por regime, mas transformar isso em regra é decisão fiscal | (b) exige fonte oficial versionada e spec própria |
| P-CA-10 | Serviço do plano | (a) nenhum, liberado a todos; (b) futuro módulo "Reforma" | **(a)** agora (como P-03); entra no módulo quando ele existir (P3-07) | (b) exige `PlanServiceEnum` novo |
| P-CA-11 | Sem data, cClassTrib que muda no ano | (a) pedir a data (400 com `periods`); (b) usar 01/01 | **(a)**: não escolhe a regra pelo usuário | (b) pode devolver redução que não vale na data real |
| P-CA-12 | O ajuste no layout A.4 do F1a (colunas de redução) entra na V92 do F1a, se ela ainda não foi feita? **Decidido em 2026-11-28: (b)** | (a) V94 própria; (b) dentro da V92 | **(a)** se a Parte A já estiver em desenvolvimento; **(b)** se não começou (menos uma migration). O dev confere | Só numeração |
