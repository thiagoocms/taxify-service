# Fronteira PE: CFOP retificado visível na conferência e nas regras

Spec do po-taxify, 2026-12-30. Mudança pequena, esteira enxuta. Pedido do Tony (30/12): "deixar visivelmente e nas regras como retificado para não confundir o analista na hora de escolher o filtro". Continua a [spec de 28/12](2026-12-28-fronteira-regra-por-cfop.md) (no ar, Entregas A, B e C).

## Status e decisões

| Parte | Situação |
|---|---|
| Escopo | **Só exibição.** Nenhuma regra fiscal, nenhum cálculo, nenhuma precedência muda. A única mudança de comportamento é o filtro do topo (FR-RV-07), decidida aqui com recomendação |
| Contrato da API | **Fechado na seção 4**, só campos novos (aditivo). Back e front em paralelo |
| Migration / variável | Nenhuma. Os dados já existem (`effective_cfop`, `rectifiedFilePath`, `decidingCfop`/`CfopSource`) |
| Perguntas | P-01 (filtro do topo) decidida pela recomendação; o Tony pode reverter. Nada bloqueia |

**Atenção para o dev:** o código da spec de 28/12 (`CfopSource`, `decidingCfop`, `Subject.cfops()`, `POST /regras/itens`) está na `master`, não na branch `feature/painel-captura-completude`. Partir da master (memória "deploy a partir da master"). As linhas citadas são aproximadas.

## 1. Problema e objetivo

**Problema (produção, 30/12, caso anonimizado).** Nota de fornecedor de fora com item emitido em 6102 e retificada no Taxify para 2551. O cálculo usou 2551 corretamente (memória: "CFOP de entrada 2551, do CFOP efetivo da nota retificada 2551 (o fornecedor emitiu 6102)"). Mas a tela mostra só "CFOP 6102" na linha da nota, no cabeçalho de cada item da memória ("NCM ... · CFOP 6102") e o filtro do topo se chama "CFOP do fornecedor". O analista achou que o cálculo estava errado e escolheu o CFOP errado ao montar a regra. Causa: `ItemResult` só tem `cfop` (o do fornecedor); `NoteRef.cfops` e `Uncharged.cfops` vêm de `findDistinctCfopsByDocumentIds`, que lê `i.product.cfop` (fornecedor).

**Objetivo.** Em todo lugar onde a Fronteira mostra CFOP, a nota retificada com CFOP trocado aparece como **"CFOP 6102 → 2551 · retificado"**, e a tela de regra diz qual CFOP é o retificado.

**Como medir.** Na reunião de paralelo, o analista identifica sem ajuda, em 3 notas retificadas de homologação, o CFOP que decidiu o tratamento. Nenhum chamado "cálculo usou o CFOP errado" em nota retificada em janeiro.

## 2. Usuários e cenário

FISCAL (carteira) e ADMIN (escritório), como hoje. Nenhuma rota nova: permissões, isolamento (404 para outro escritório ou fora da carteira) e escritório bloqueado (só leitura funciona) **iguais aos de hoje**. Sem serviço de plano novo. Plataforma: nada muda (F1-RN-15).

## 3. Regras de negócio

| Regra | Descrição |
|---|---|
| **FR-RV-01 CFOP retificado** | Um item tem **CFOP retificado** quando a nota tem XML retificado (`rectifiedFilePath != null`) **e** `effectiveCfop` (sem espaços, não vazio) é diferente de `item.cfop()` (fornecedor). Nota retificada que não mudou o CFOP do item **não** é "CFOP retificado" (o selo não aparece; a retificação continua indicada onde já é hoje) |
| **FR-RV-02 Nota com CFOP retificado** | A nota tem `cfopRetificado = true` quando algum item tem FR-RV-01. `cfopTrocas` = pares distintos `{fornecedor, retificado}` dos itens com FR-RV-01, ordenados por fornecedor e depois retificado |
| **FR-RV-03 Origem do CFOP que decidiu** | O item expõe o CFOP de entrada que o cálculo já usa (`decidingCfop`) e a origem (`CfopSource`: `RECTIFIED`, `PRODUCT_RULE`, `SUPPLIER`), **sem recalcular nada**: os valores saem do mesmo ponto do `FronteiraCalculator.item` que escreve a memória. Rótulos: `RECTIFIED` = "retificado", `PRODUCT_RULE` = "regra do produto", `SUPPLIER` = "espelho do fornecedor" |
| **FR-RV-04 Exibição na conferência** | Linha da nota, entrada sem cobrança e cabeçalho do item: com FR-RV-01, "CFOP 6102 → 2551" + selo **"retificado"** (tooltip: "O fornecedor emitiu 6102; a nota foi retificada para 2551. O cálculo usa 2551."). Sem retificação de CFOP, como hoje ("CFOP 6102"). No cabeçalho do item, sempre que a origem não for `SUPPLIER`, acrescenta "· entrada 2551 (retificado)" ou "· entrada 1556 (regra do produto)"; com `SUPPLIER` não acrescenta nada (evita ruído) |
| **FR-RV-05 Busca "Ver itens que a regra pega"** | A coluna CFOP mostra "6102 → 2551 · retificado" quando `cfopRetificado`, senão "6102 → 2102" (fornecedor → entrada), como hoje. `cfopsDoMes[]` ganha `itensRetificados` (quantos dos itens contados têm esse CFOP como retificado, FR-RV-01); o chip com `itensRetificados > 0` leva o selo "retificado" e o tooltip "{n} item(ns) com este CFOP vieram de retificação" |
| **FR-RV-06 Dica na regra** | No campo CFOP da Nova regra/Editar, a dica passa a ser: "A regra pega o item pelo CFOP do fornecedor (6102), pelo retificado (2551) ou pelo de entrada (2102). Tecle Enter a cada um." Nada muda no casamento (FR-CF-04 continua valendo) |
| **FR-RV-07 Filtro do topo** | O filtro do relatório (`GET /fronteira?cfops=`) passa a casar a nota com o **mesmo conjunto de CFOPs da regra** (`Subject.cfops()`: fornecedor, efetivo/retificado e entrada), em vez de só o do fornecedor. Rótulo: **"CFOP"**, dica: "Do fornecedor, retificado ou de entrada." Justificativa: o analista usa o filtro para achar as notas e depois cria a regra; se o filtro e a regra comparam CFOPs diferentes, a nota que a regra pega some do filtro (foi o que confundiu). É exibição/recorte de tela: o resumo do mês, os valores e a guia não mudam (CF-RN-24 continua). Ver P-01 |
| **FR-RV-08 CSV e PDF** | Onde o CSV ou o PDF do relatório da Fronteira mostram CFOP de nota ou de item, mostram "6102 → 2551 (retificado)" nos casos de FR-RV-01. Se o CSV tem coluna de CFOP, ganha a coluna `CFOP retificado` ao lado (vazia quando não houver), sem renomear as existentes, para não quebrar planilha de quem já importa | **Ajuste 30/12 (reviewer + QA): não se aplica nesta entrega - o PDF e o CSV atuais não mostram CFOP de nota nem de item (só o das regras); a memória de cálculo já cita o retificado. Volta se um dia o CSV ganhar coluna de CFOP.**

Nenhum log novo (só exibição). O log do filtro (`fronteira cfop cut`) continua igual.

## 4. Contrato da API (aditivo)

Nenhuma rota nova, nenhum code de erro novo. Todos os campos novos **sempre presentes** (lista vazia ou `false`, nunca ausentes). Os campos de hoje não mudam de nome nem de significado (`cfop` e `cfops` continuam sendo os do fornecedor).

### 4.1 Item do cálculo (`calculo.itens[]` em `Line` e `Uncharged`, DTO de `FronteiraService` ~:600)

| Campo novo | Tipo | Regra |
|---|---|---|
| `cfopEfetivo` | string \| null | `item.getEffectiveCfop()` sem espaços |
| `cfopEntrada` | string \| null | O CFOP que decidiu o tratamento (`decidingCfop`) |
| `cfopOrigem` | `"RECTIFIED"` \| `"PRODUCT_RULE"` \| `"SUPPLIER"` \| null | `CfopSource` (FR-RV-03); `null` só se o item não tem CFOP |
| `cfopOrigemLabel` | string \| null | "retificado", "regra do produto", "espelho do fornecedor" |
| `cfopRetificado` | boolean | FR-RV-01 |

Backend: `FronteiraCalculator.ItemResult` ganha `cfopEfetivo`, `cfopEntrada`, `cfopOrigem` e `cfopRetificado` (o record é interno; o rótulo é do DTO).

### 4.2 Nota (`NoteRef` na linha do extrato e `Uncharged`)

| Campo novo | Tipo | Regra |
|---|---|---|
| `cfopRetificado` | boolean | FR-RV-02 |
| `cfopTrocas` | `[{ "fornecedor": "6102", "retificado": "2551" }]` | FR-RV-02; `[]` sem troca |

Carga: estender a consulta de `cfopsOf` (`findDistinctCfopsByDocumentIds`) para trazer também `i.effectiveCfop` na mesma query (uma consulta por página de notas, sem N+1). O "retificada" da nota vem do documento já carregado.

### 4.3 Busca `POST /api/v1/fronteira/regras/itens`

| Onde | Campo novo | Regra |
|---|---|---|
| `itens[]` | `cfopRetificado` (boolean), `cfopOrigem`, `cfopOrigemLabel` | FR-RV-01 e 03. `retificada`, `cfopFornecedor`, `cfopEfetivo` e `cfopEntrada` já existem |
| `cfopsDoMes[]` | `itensRetificados` (int) | FR-RV-05. `tipo` e `itens` como hoje |

### 4.4 Filtro do topo `GET /api/v1/fronteira?cfops=`

Mesmo parâmetro, validação e erros de hoje. Muda só o casamento (FR-RV-07): a seleção (`cfopSelection`) usa, por nota, a união dos conjuntos `Subject.cfops()` dos itens. Para isso a nota leva internamente essa união (não precisa ir para o JSON além de `cfops` e `cfopTrocas`).

Exemplo (trecho de uma linha):
```json
"nota": { "cfops": ["6102"], "cfopRetificado": true,
          "cfopTrocas": [{ "fornecedor": "6102", "retificado": "2551" }] },
"calculo": { "itens": [ { "numeroItem": 1, "ncm": "84713012", "cfop": "6102",
  "cfopEfetivo": "2551", "cfopEntrada": "2551", "cfopOrigem": "RECTIFIED",
  "cfopOrigemLabel": "retificado", "cfopRetificado": true } ] }
```

### 4.5 Front: modelo

`core/models/fronteira.model.ts`: os campos acima nos tipos do item do cálculo, de `NoteRef`/`Uncharged`, de `FronteiraRuleItemDTO` e de `FronteiraCfopCountDTO`.

## 5. Critérios de aceite

| CA | RN | Dado / Quando / Então |
|---|---|---|
| CA-01 | RV-01, 04 | Dada uma nota retificada cujo item foi de 6102 para 2551, quando a conferência abre, então a linha da nota e o cabeçalho do item mostram "CFOP 6102 → 2551" com o selo "retificado" e o item mostra "entrada 2551 (retificado)" |
| CA-02 | RV-01 | Dada uma nota retificada em que o CFOP não mudou, então não aparece selo nem seta; `cfopRetificado = false`, `cfopTrocas = []` |
| CA-03 | RV-03 | Dado um item sem retificação com regra do produto de CFOP 1556, então `cfopOrigem = PRODUCT_RULE` e o cabeçalho mostra "entrada 1556 (regra do produto)"; sem regra do produto, `SUPPLIER` e nada acrescentado |
| CA-04 | RV-03 | Em todos os itens do mês, `cfopEntrada` é igual ao CFOP citado na memória de cálculo e os valores do relatório são idênticos aos de antes do deploy |
| CA-05 | RV-05 | Dada a busca com critérios que pegam o item retificado, então a linha mostra "6102 → 2551 · retificado" e o chip 2551 de `cfopsDoMes` tem `itensRetificados = 1` e o selo |
| CA-06 | RV-06 | O campo CFOP do modal mostra a dica nova |
| CA-07 | RV-07 | Dado o filtro do topo com 2551, então a nota retificada aparece; com 6102, também aparece; com 2102 (entrada espelho de outra nota não retificada em 6102), essa outra aparece. Rótulo "CFOP" |
| CA-08 | RV-07 | O resumo do mês e o total da guia são os mesmos com e sem filtro, antes e depois do deploy |
| CA-09 | RV-08 | O PDF (e o CSV, se houver) mostram "6102 → 2551 (retificado)" na nota retificada |
| CA-10 | Seção 2 | Empresa de outro escritório: 404 como hoje; escritório bloqueado: relatório e busca respondem 200 |

## 6. Casos de teste (dados fictícios)

Empresa de PE fictícia, fornecedor fictício de MG (CNPJ 11.222.333/0001-81), mês 2026-12. Os valores só servem para conferir que **nada muda**.

| CT | Cenário | Esperado |
|---|---|---|
| CT-01 | Nota A, retificada: item 1 de 6102 para 2551, item 2 de 6102 sem troca (efetivo 6102) | Item 1: `cfopRetificado=true`, `cfopEfetivo=2551`, `cfopEntrada=2551`, `RECTIFIED`. Item 2: `false`, entrada 2102, `SUPPLIER`. Nota: `cfopRetificado=true`, `cfopTrocas=[{6102,2551}]` |
| CT-02 | Nota B, retificada só no valor, CFOP 6102 mantido | `cfopRetificado=false`, `cfopTrocas=[]`, sem selo |
| CT-03 | Nota C, não retificada, item 6102 com regra do produto 1556 | `PRODUCT_RULE`, entrada 1556, `cfopRetificado=false` |
| CT-04 | Nota D, não retificada, item 6102 sem regra do produto | `SUPPLIER`, entrada 2102 |
| CT-05 | Nota E, retificada: dois itens 6102 → 2551 e um 6910 → 2910 | `cfopTrocas=[{6102,2551},{6910,2910}]` (distintos, ordenados) |
| CT-06 | Regressão: o mês inteiro, JSON do relatório antes e depois | Valores, mínimo, máximo, tratamentos, regras usadas, resumo e memória idênticos; só campos novos a mais |
| CT-07 | Filtro do topo, notas A, C e D: `cfops=2551` | Só A. `cfops=6102`: A, C e D. `cfops=2102`: A (item 2) e D. `cfops=1556`: C |
| CT-08 | Busca NCM do item, CFOP vazio, notas A e D | `cfopsDoMes` 2551 com `itens=1`, `itensRetificados=1`; 2102 com `itensRetificados=0`; 6102 com `itensRetificados=0` |
| CT-09 | Isolamento: usuário do escritório B pede a empresa do escritório A (relatório e busca) | 404, corpo sem dado |
| CT-10 | Escritório bloqueado | Relatório, filtro e busca 200 |
| CT-11 | PDF e CSV com as notas A e D | A: "6102 → 2551 (retificado)" e coluna `CFOP retificado` = 2551 no item 1; D: como hoje e coluna vazia |
| CT-12 | Desempenho: maior empresa de PE da homologação | Tempo do relatório não piora mais que 10% (mesma consulta de CFOPs, só com uma coluna a mais) |

## 7. Tarefas por agente

Contrato fechado na seção 4: **back e front em paralelo.**

| Tarefa | Agente | Entrega |
|---|---|---|
| **B-01** | dev-backend-taxify | `ItemResult` + DTO do item com os campos da 4.1, preenchidos no mesmo ponto em que a memória escreve o CFOP de entrada (sem recalcular). Testes CT-01 a CT-06 |
| **B-02** | dev-backend-taxify | `cfopsOf` traz `effectiveCfop` na mesma consulta; `NoteRef` e `Uncharged` com `cfopRetificado`/`cfopTrocas`; filtro do topo com `Subject.cfops()` (FR-RV-07). Testes CT-07, CT-09, CT-10, CT-12 |
| **B-03** | dev-backend-taxify | Busca de itens: `cfopRetificado`, `cfopOrigem(Label)` e `cfopsDoMes[].itensRetificados`. PDF e CSV (FR-RV-08). Testes CT-08, CT-11 |
| **F-01** | dev-frontend-taxify | Modelo (4.5). Linha da nota, entrada sem cobrança e cabeçalho do item (`fronteira.component.html` ~:241, ~:295, ~:498) com "CFOP 6102 → 2551" + selo "retificado" + tooltip e o "· entrada ... (origem)" da FR-RV-04 |
| **F-02** | dev-frontend-taxify | Filtro do topo (html ~:25): rótulo "CFOP" e dica "Do fornecedor, retificado ou de entrada."; ajustar os textos "com CFOP ..." (~:96, ~:190, ~:192, ~:207) para não dizerem "do fornecedor" |
| **F-03** | dev-frontend-taxify | Modal Nova regra/Editar: dica nova (FR-RV-06); painel "Ver itens que a regra pega" com "6102 → 2551 · retificado"; chips de `cfopsDoMes` com selo e tooltip quando `itensRetificados > 0` |
| **Q-01** | qa-taxify | CT-01 a CT-11 por HTTP real e tela no Chrome headless (selo, seta, tooltip, chips); CT-06 com o JSON do mês comparado; CT-12 |

## 8. Riscos e fora do escopo

- **R-01 Filtro mostra mais notas.** Com FR-RV-07, filtrar por 2102 passa a trazer as notas emitidas em 6102 (espelho). É o desejado (igual à regra), mas o rótulo e a dica precisam deixar claro. Reverter é trocar o conjunto de volta para o CFOP do fornecedor (uma linha).
- **R-02 Exibição divergir do cálculo.** Se o front ou o DTO recalcularem a origem, podem mostrar um CFOP que o cálculo não usou. Mitigação: FR-RV-03 (valores vêm do cálculo) e CA-04.
- **Go-live:** esteira normal (revisão, QA, suíte), deploy autorizado da fila; sem SES, jurídico ou infra.
- **Fora do escopo:** qualquer mudança no casamento da regra, na precedência ou no tratamento; mostrar o CFOP retificado em outras telas fora da Fronteira (lista de notas já usa o efetivo, FD-RN-57).

## 9. Perguntas em aberto

Nenhuma bloqueia.

| P | Pergunta | Opções | Recomendação (decidida aqui; o Tony pode reverter) | Impacto se for diferente |
|---|---|---|---|---|
| P-01 | O filtro do topo deve considerar o retificado? | (a) manter só o fornecedor, só renomear para "CFOP do fornecedor (emitido)"; (b) fornecedor + retificado; (c) o mesmo conjunto da regra (fornecedor, retificado, entrada) | **(c)**: filtro e regra passam a comparar exatamente os mesmos CFOPs, que é o que o analista espera ao filtrar e depois criar a regra | (a) mantém a armadilha (a nota retificada para 2551 some ao filtrar 2551); (b) muda uma linha no B-02 e o CT-07 (2102 deixa de trazer as notas 6102) |
