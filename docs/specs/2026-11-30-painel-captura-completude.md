# Painel da captura: "tudo desta empresa já está no Taxify?" (completude por tipo e origem)

> Spec do PO, 2026-11-30. Pedido do Tony: *"quero que essa tela mostre de todas as maneiras, entende? só quero saber se tudo que preciso da empresa tá aqui"*, *"tem empresa sem notas, então como o NSU já importou tudo?"* e a correção de escopo *"não só do SIEG, de todas as integrações"*.
> Prefixo: **CMP**. Altera o painel da captura ([2026-11-27-painel-captura-xml.md](2026-11-27-painel-captura-xml.md)): CP-RN-06 linha 6, CP-RN-13 (filtro `tipo`) e CP-RN-22.

## 1. Status e decisões

| Item | Status |
|---|---|
| Fase 1 (NF-e de qualquer origem na situação + matriz de completude NF-e/NFC-e/CT-e/NFS-e com o total do SIEG + sinais das outras integrações) | **Pronta para implementar.** Nasce desligada (`TAXIFY_CAPTURE_PANEL_COMPLETENESS_ENABLED=false`). |
| Fase 2 (totais de outras integrações) | **Em avaliação.** O levantamento (seção 3) mostra que hoje **só o SIEG informa um total por mês**. A fase 2 lista o que dá para fazer com o resto. |
| Regra fiscal | **Nenhuma.** Contagem de documentos e decisão de produto. |
| Perguntas | P-CMP-01 a P-CMP-05, todas com recomendação. **Nenhuma bloqueia o dev.** Ligar a chave depende da aprovação do Tony. |
| Decisão anterior que muda | A B1 ([capturas-e-controles](2026-11-27-capturas-e-controles.md)) passou o "importado" do painel a contar **só o que o SIEG entregou pelo período**, para que uma nota da SEFAZ ou de upload não escondesse uma que o SIEG nunca entregou. Esta spec muda **só a tela e a situação** para "qualquer origem", porque há um motivo novo: com o NSU ligado, o período entrega quase nada e o painel mostra 0/5.429 em empresa completa. O **skip** da busca por período (B1) **não muda**. O risco que a B1 cobria continua visível no detalhe (CMP-RN-09) e está na P-CMP-02. |

## 2. Problema e objetivo

**Fato (conferido no código):**
- A coluna "NF-e (vindas / total SIEG)" e a situação `PENDENTE` usam `capture_period_counts.imported_total`. Esse valor vem de `FiscalXmlIntegrationService.siegDelivered` (~l. 439), que conta só NF-e com origem `SIEG` e `retrieval_mode = PERIOD`.
- Nota que entrou pelo NSU do SIEG, pela SEFAZ ou por upload não conta. Em produção aparecem 0/5.429, 0/687 e 150/2.502 como Pendente.
- `stored_any_source_total` já existe, mas tem três defeitos:
  - só é gravado na passada da busca por período (`updateSyncControl` e `recordReconciliation`). O que o NSU traz depois fica de fora até a próxima volta da fila, que leva até ~30 h;
  - usa `GoodsInvoiceRepository.countStored`, que é `from GoodsInvoice` e por isso **soma as NFC-e** junto com as NF-e. Não dá para comparar com o total de NF-e do SIEG;
  - não entra na situação.
- `imported_any_mode` (`countSeenIn`, NSU-RN-27) conta o SIEG em qualquer modo (período e NSU). Ele não vê SEFAZ nem upload.
- **Produção (EC2, leitura em 2026-11-30, nomes omitidos).** Os números abaixo estão arredondados e os nomes de empresa foram omitidos de propósito; os casos de teste usam números sintéticos.
  - **As notas estão no banco.** Quatro empresas, com notas reais das emitidas × total SIEG × `imported_total`: 5.449 × 5.429 × 0; 682 × 687 × 0; 458 × 458 × 0; 289 × 303 × 2. O painel mostra "faltam milhares" sem que falte nada (ou faltando poucas).
  - **`stored_any_source_total` velho.** Em uma empresa, 1 gravado contra ~1.585 reais (contagem de 29/11 03:27); em outra, 1 contra ~517 (contagem de 28/11).
  - **`stored_any_source_total` com "lado misturado".** Uma empresa tem 2.830 gravados contra 1.401 emitidas e 1.424 recebidas reais. O número parece somar algo além do lado. Hipótese mais provável, confirmada no código: `countStored` é `from GoodsInvoice` e soma as **NFC-e**. Hipótese secundária: lado errado numa sincronização manual sem janela. Investigar na B-CMP-03; o cálculo novo não usa esse número.
  - **`provider_total` velho em relação à janela.** `provider_counted_at` é de 27/11, mas a janela e o importado foram recontados em 29/11, o que dá 132 importadas contra 117 informadas. O total do SIEG cobria só até 27/11.
  - **Recebidas acima do total do SIEG.** 1.424 reais × 11; 74 × 34; 17 × 3. O `CnpjDest` do SIEG conta só a empresa como **destinatária**. O lado "recebidas" do Taxify (`company_role <> ISSUER`) inclui também transportador, autorizado no XML e outros terceiros, e o NSU e a SEFAZ entregam esses documentos.
- NFC-e, CT-e e NFS-e não têm conferência nenhuma na tela, embora o SIEG já devolva os totais deles na mesma chamada `contar-xmls`. Os de NFC-e e CT-e já são gravados (`CaptureCountsService.recordOtherTypeCounts`); o de NFS-e é descartado.

**Objetivo:** abrir a empresa e responder em um olhar: "**o que existe dela já está no Taxify?**". Para cada tipo, a tela mostra quanto está aqui (de qualquer origem, sem duplicar), quanto a integração diz que existe, de onde veio e o que não dá para garantir.

**Como medir:**
- No paralelo de 1 semana, o Fiscal confere 10 empresas, entre elas as três do exemplo, contra o portal do SIEG. Meta: nenhum "Pendente" falso de NF-e.
- Toda falta apontada é uma nota que de fato não está no Taxify.
- O número de empresas `PENDENTE` por NF-e cai para as que realmente faltam.

## 3. Levantamento: quem informa um "total esperado"

| Integração | Dá total esperado por mês? | O que existe hoje (código) | Uso nesta spec |
|---|---|---|---|
| SIEG `contar-xmls` (busca por período) | **Sim.** NF-e, NFC-e, CT-e e NFS-e por filtro `CnpjEmit` / `CnpjDest`, janela em dias UTC | `SiegDocumentCounts(nfe, nfse, nfce, cte)`. NF-e em `capture_period_counts` (NFE, com janela). NFC-e e CT-e em linhas NFCE/CTE (só `provider_total` e `provider_counted_at`, N2-RN-06). NFS-e **não é gravado** (`ServiceInvoiceService` só usa na hora) | **Referência** da fase 1 |
| SIEG NSU | Não. Cursor e último NSU do provedor **por escritório**, não por empresa | `capture_stream` (`cursor_value`, `provider_last_cursor`, `gap_from`/`gap_to`), `capture_read_failures` (por `stream_id`, sem empresa, sem conteúdo por decisão da N2) | **Sinal** "não dá para garantir" (CMP-RN-07) |
| SEFAZ NF-e (DistDFe) | Não. `ult_nsu` × `max_nsu` por empresa: diz se a fila está zerada, não quantas notas há no mês | `sefaz_dist_control` | Sinal "fila em dia / atrás" (CMP-RN-08) |
| SEFAZ CT-e | Não. Idem | `sefaz_cte_dist_control` | Idem |
| ADN NFS-e | Não. Só `ult_nsu` (sem `max_nsu`) | `nfse_adn_control` | Só a última consulta (já existe) |
| Upload manual | Não | n/a | Só aparece como origem na matriz |

**Conclusão:** a "referência" de cada tipo é o total do SIEG. A regra (CMP-RN-04) é genérica ("o maior total esperado disponível"), para a fase 2 entrar sem mudar a tela. Sem SIEG, a tela diz "sem total de referência" e mostra quanto há, sem inventar falta.

## 4. Usuários e cenário

- **FISCAL:** abre o painel várias vezes ao dia e vê só a carteira dele (`users_companies`), como hoje.
- **ADMIN:** vê o escritório inteiro.
- **Plataforma** (`/platform/capture-panel`, `@PlatformAdminOnly`): vê as mesmas contagens que já vê hoje (números, nunca chave, CNPJ nem valor). A matriz por origem no console está na P-CMP-03.
- **Escritório bloqueado:** a tela já fica em somente leitura. A completude é leitura e continua aparecendo; a situação continua `BLOQUEADA`.
- **Plano:** nenhum serviço novo. A completude faz parte do painel, que já existe para quem o acessa hoje. Sem `SIEG_INTEGRATION` não há referência, e o estado fica "Sem total de referência".
- **Teste grátis:** igual ao plano assinado.

## 5. Histórias

- **H1.** Como FISCAL, quero que uma empresa cujas NF-e entraram pelo NSU apareça "Em dia" e não "Pendente 0/5.429", para não perder tempo com falso alarme.
- **H2.** Como FISCAL, quero ver por empresa um resumo "Completo" ou "Faltam N NF-e emitidas e M CT-e, segundo o SIEG", para saber onde agir.
- **H3.** Como FISCAL, quero no detalhe a matriz tipo × origem, com quanto está no Taxify, quanto o SIEG informou e de onde veio, para conferir sem abrir o SIEG.
- **H4.** Como FISCAL, quero saber quando a tela **não consegue garantir** (lacuna de NSU, erro de leitura, sem total), para não confiar num "completo" que não existe.
- **H5.** Como ADMIN, quero filtrar as empresas incompletas da carteira, para distribuir a cobrança ao cliente ou a recaptura.

## 6. Regras de negócio

| RN | Regra |
|---|---|
| **CMP-RN-01 Presente no Taxify** | Para cada empresa, tipo (NFE, NFCE, CTE, NFSE), lado e janela, conta as linhas de `fiscal_documents` com `deleted = 0`, de **qualquer** origem e de qualquer `status` (cancelada conta, porque o SIEG também conta o XML). A deduplicação é a da chave única `uk_fiscal_documents_company_key` (empresa + chave): uma nota que veio do SIEG e da SEFAZ é **uma** linha. NF-e = modelo 55 (`document_type = 'NFE'`), **nunca** `GoodsInvoice`. Lado, para **comparar com o SIEG**: emitidas = `company_role = 'ISSUER'`; recebidas = `company_role = 'RECIPIENT'`, que é o que o `CnpjDest` do SIEG conta. Os demais papéis (`THIRD_PARTY`, `TAKER` etc.) aparecem no detalhe numa linha informativa, "Outras participações (transportador, autorizado no XML…)", sem referência e sem falta. O `SIDE` do `GoodsInvoiceRepository` (`<> ISSUER`) não muda para as outras rotinas. O dev confere no mapper que a NF-e com a empresa em `dest` grava `RECIPIENT`. CT-e e NFS-e: qualquer `company_role` (CMP-RN-05). A contagem vem **sempre dos documentos**, nunca de `stored_any_source_total` nem de `imported_total`. |
| **CMP-RN-02 Janela igual à do SIEG** | A janela de um mês é a da linha NFE do lado em `capture_period_counts` (`window_start`, `window_end`). A conversão é a do `IssuePeriod`: `[siegStart(window_start), siegEndExclusive(window_end))`, ou seja, dia UTC em horário de Recife (hoje 21:00 do dia anterior). Linha de mês fechado sem janela: mês cheio `[dia 1, último dia]`, com a mesma conversão. **Fim efetivo = o menor entre `window_end` e o dia UTC de `provider_counted_at`.** O `window_end` avança mesmo quando a contagem falha, e o total do SIEG só cobre até o dia em que foi contado. Sem isso, o presente contaria notas que o total não cobre e esconderia falta: no caso de produção, 132 × 117. |
| **CMP-RN-03 Número fresco** | O "presente" é calculado **na consulta do painel**, com no máximo **2 consultas a mais por requisição**, independentemente do número de empresas (sem N+1, CMP-RN-12). Uma nota que o NSU gravar aparece na próxima abertura do painel. O `stored_any_source_total` gravado deixa de ser lido pelo painel com a chave ligada (a coluna continua e é gravada como hoje). | **Decisão do Tony (30/11/2026, substitui o "na consulta" acima):** a completude pode ficar **até ~5 min atrasada**. O painel (lista) lê só os **contadores por dia** (`fiscal_document_day_counts`), recontados por completo a cada 5 min (`TAXIFY_CAPTURE_PANEL_COMPLETENESS_COUNTERS_DELAY_MS`, padrão 300000) por uma rotina com `GET_LOCK`, empresa por empresa, em transação curta (READ COMMITTED); uma nota commitada tarde entra na rodada seguinte, sem margem nem timeout de transação. A resposta traz `completeness.countedAt` (quando foi contado; o front mostra "contado às HH:MM"); `null` = contado agora. Ficam **ao vivo**: chave dos contadores desligada (`TAXIFY_CAPTURE_PANEL_COMPLETENESS_COUNTERS_ENABLED=false`, padrão), tabela vazia, carga com mais de 3 intervalos, empresa em `capture_count_stale` (o rebuild falhou; tentada de novo a cada rodada) e o **detalhe** de uma empresa (sempre contado agora). CA-CMP-03 passa a valer "na rodada seguinte (até ~5 min)" com a chave dos contadores ligada. |
| **CMP-RN-04 Referência** | Para cada tipo, lado e mês, a referência é **o maior total esperado disponível** entre as integrações que informam total (hoje só o SIEG `contar-xmls`, seção 3). Junto vão a fonte (`SIEG`) e quando foi contado (`provider_counted_at`). Não há referência quando não existe linha, quando `provider_total` é nulo ou quando a contagem é de outra verificação (CMP-RN-06). Nesse caso o estado é `NO_REFERENCE`. |
| **CMP-RN-05 Tipos e lados** | NF-e: por lado (emitidas, recebidas). NFC-e: por lado; a linha "recebidas" só aparece quando referência > 0 ou presente > 0. **CT-e e NFS-e: total dos dois lados.** Referência = `provider_total(ISSUED) + provider_total(RECEIVED)`, e o presente conta qualquer papel da empresa. O SIEG não documenta o que `CnpjEmit`/`CnpjDest` significam para NFS-e (comentário em `ServiceInvoiceService.syncMonthIfMissing`), e o CT-e tem seis papéis (tomador, remetente…). Por isso só o total se compara, e a memória diz isso. CT-e/NFS-e só têm referência quando os dois lados têm contagem válida e a mesma janela NFE. Eventos: fora (sem total em nenhuma integração). |
| **CMP-RN-06 Contagem da mesma verificação** | As linhas NFCE, CTE e NFSE não têm janela própria. Elas usam a janela da linha NFE do mesmo lado e mês **apenas se** `abs(provider_counted_at(tipo) − provider_counted_at(NFE do lado)) ≤ TAXIFY_CAPTURE_PANEL_COMPLETENESS_COUNT_MATCH_MINUTES` (padrão 10). Caso contrário, o estado é `NO_REFERENCE` com o motivo "contagem do SIEG de outra verificação". |
| **CMP-RN-07 Falta e estado da linha** | `missing = max(0, referência − presente)`, com inteiros. Presente > referência **não é falta**. Estado da linha: `MISSING` se `missing > 0`; `NO_REFERENCE` sem referência; senão `COMPLETE`. |
| **CMP-RN-08 Sinais das integrações sem total** | Ficam ao lado da matriz e **não mudam números**. **(a) NSU SIEG do escritório** (só quando o modo for `PARALLEL`/`NSU`): lacuna aberta (`gap_from` preenchido) → sinal `GAP` ("Lacuna de NSU {de}–{até} sem recuperação: pode faltar nota desta empresa"); `capture_read_failures` em `PENDING`/`STILL_FAILING` do fluxo → sinal `READ_FAILURES` ("{n} documentos do NSU não puderam ser lidos"). **(b) SEFAZ NF-e e SEFAZ CT-e:** `ult_nsu ≥ max_nsu` → `UP_TO_DATE`; `ult_nsu < max_nsu` → `BEHIND` ("fila da SEFAZ com NSU a buscar"); sem `max_nsu` → `UNKNOWN`. **(c) ADN:** só a última consulta (já existe). Canal fora do plano ou não configurado: o sinal não aparece. |
| **CMP-RN-09 Risco da B1 visível** | Na linha NF-e de cada lado, o detalhe mostra também "**entregues pelo SIEG** (período + NSU)", pelo `countSeenIn` já existente. Quando `presente ≥ referência`, mas o SIEG entregou menos que a referência, a linha continua `COMPLETE` e ganha o aviso informativo "O SIEG informa {ref} e entregou {sieg}; {presente − sieg} vieram de outra origem. Se quiser conferir nota a nota, use 'Sincronizar agora'". Não vira pendência (P-CMP-02). |
| **CMP-RN-10 Completude da empresa** | Considera as linhas do **mês corrente** e as do **mês anterior fechado** enquanto ele aparece (CP-RN-22). Os estados vão do pior para o melhor: **`MISSING`** (alguma linha `MISSING`) > **`NOT_GUARANTEED`** (nenhuma falta, mas sinal `GAP` ou `READ_FAILURES`) > **`NO_REFERENCE`** (nenhuma linha com referência) > **`COMPLETE`**. Linha `NO_REFERENCE` misturada com linhas `COMPLETE` dá `COMPLETE`, e a matriz mostra quais tipos ficaram sem referência. `BEHIND` da SEFAZ **não** rebaixa (a fila zera em minutos; o atraso real já é `ATRASADA` no canal, CP-RN-07). |
| **CMP-RN-11 Situação `PENDENTE` (muda CP-RN-06 #6, CP-RN-13 e CP-RN-22)** | Com a chave ligada, `missingThisMonth`, `missingPrevious`, `siegPending` e `sideNeedsAttention` passam a usar o **presente de NF-e do lado (CMP-RN-01/02)** no lugar de `imported_total`. Só NF-e, como hoje. NFC-e, CT-e e NFS-e ficam na completude e **não** mudam a situação (P-CMP-01). O texto continua "Faltam {n} NF-e recebidas/emitidas". Com a chave desligada, nada muda. O skip da busca por período, a reconciliação, o `known_gap` e o "Sincronizar agora" continuam com `imported_total` / `imported_any_mode`. |
| **CMP-RN-12 Desempenho** | Carteira de 306 a 5.000 empresas. As consultas novas são agrupadas no **mesmo escopo** da `COUNTS_SELECT` (escritório, carteira ou empresa), sem laço por empresa. Usam o índice novo `idx_fd_company_type_issue_role (company_id, document_type, issue_date, company_role, deleted)`, que é **cobridor**: a contagem não lê a linha. A quebra por origem (CMP-RN-13) roda **só no detalhe** (uma empresa). Meta: o `GET /capture-panel` com 306 empresas sobe no máximo +300 ms no p95 em relação a hoje, medido no taxify_dev com volume de produção. | **Decisão do Tony (30/11/2026):** a contagem do painel é lida dos contadores por dia (até ~5 min de atraso, ver CMP-RN-03), porque contar o índice a cada abertura custava ~6,5 s com 306 empresas e ~1 milhão de notas (meta: p95 ligada <= p95 desligada + 300 ms). Migrations: V91_24 (`fiscal_document_day_counts`, contadores), V91_25 (`capture_count_state`, quando foi contado) e V91_26 (`capture_count_stale`); todas novas e vazias, a carga é feita pela rotina (sem lock longo na migration). O índice V91_23 continua servindo à contagem ao vivo (fallback e detalhe). |
| **CMP-RN-13 Quebra por origem (só no detalhe)** | Para cada linha da matriz, conta os documentos por origem a partir de `fiscal_document_sources`: `SIEG_PERIOD` (SIEG+PERIOD), `SIEG_NSU` (SIEG+NSU), `SEFAZ` (`SEFAZ_DFE`), `ADN` (`NFSE_ADN`), `UPLOAD` e `OTHER`. Uma nota com duas origens conta nas duas, e a tela diz: "uma nota pode ter vindo de mais de uma origem; o total é sem repetição". **Justificativa de entrar já:** responde "como o NSU já importou tudo?" sem nova tela, custa uma consulta de uma empresa só e usa o índice único `(document_id, source, retrieval_mode)`. |
| **CMP-RN-14 Empresa sem linha SIEG** | Sem `fiscal_xml_sync_control` ou sem janela no mês, a matriz mostra o presente do mês civil de Recife `[dia 1 00:00, dia 1 do mês seguinte 00:00)`, só no detalhe, com estado `NO_REFERENCE` e o motivo "sem contagem do SIEG neste mês" ou "a empresa não usa o SIEG". Na lista, só o estado. |
| **CMP-RN-16 Referência antiga** | Se `provider_counted_at` tem mais de `siegFreshHours` (a mesma janela de "atrasada" da CP-RN-06), a referência continua valendo, recortada pela CMP-RN-02, mas a linha ganha `referenceStale = true` e a memória diz "contagem do SIEG de {dd/MM HH:mm}, antiga; as notas emitidas depois não foram comparadas". O estado da linha não muda; o canal já fica `ATRASADA` pela CP-RN-06. |
| **CMP-RN-15 Gravar o total de NFS-e do SIEG** | `recordOtherTypeCounts` passa a gravar também `NFSE` (por lado: `CnpjEmit` → ISSUED, `CnpjDest` → RECEIVED), a partir da **mesma** resposta do `contar-xmls` das NF-e. É upsert atômico na chave única, como NFCE/CTE, e **não faz nenhuma chamada a mais ao SIEG** (custo zero no limite de 2 req/min). Se a resposta não trouxer o campo, nada é gravado; o dev confere no `SiegClient` se a ausência vira `0` e corrige para nulo. |

### Fórmulas (exemplo fictício)

- Recebidas de nov/2026, janela 01/11 a 29/11: presente 2.500, SIEG 2.502 → `missing = max(0, 2502 − 2500) = 2`, `MISSING`.
- Emitidas: presente 5.429 (5.429 do NSU, 0 do período), SIEG 5.429 → `missing = 0`, `COMPLETE`. O painel deixa de mostrar 0/5.429.

## 7. Contrato da API (aditivo, rotas existentes)

Rotas: `GET /api/v1/capture-panel`, `GET /api/v1/capture-panel/companies/{companyId}` e as mesmas em `/api/v1/platform/capture-panel`. O acesso não muda:
- FISCAL: a carteira dele;
- ADMIN: o escritório;
- plataforma: `@PlatformAdminOnly`;
- empresa de outro escritório: **404**, como hoje.

Não há code de erro novo. Com a chave desligada, todos os campos novos vêm `null` e o front esconde.

**`Side` (por lado da NF-e, lista e detalhe):**

| Campo | Tipo | Significado |
|---|---|---|
| `present` | Integer | NF-e do lado na janela, qualquer origem (CMP-RN-01). Novo |
| `missing` | Integer | Com a chave ligada: `max(0, totalSieg − present)`. Desligada: como hoje |
| `imported` | int | Sem mudança (SIEG período). Só no detalhe, com o rótulo "vindas do SIEG pelo período" |
| `siegDelivered` | Integer | SIEG período + NSU (`countSeenIn`), **só no detalhe** (CMP-RN-09). Novo |
| `storedAnySource` | Integer | Obsoleto. Com a chave ligada vem igual a `present`; sai numa release seguinte |
| `previousMonth.present` | Integer | Presente do mês fechado. Novo; o `missing` dele segue a mesma regra |

**`CaptureCompanyDTO.completeness` (novo, lista e detalhe):**

```json
"completeness": {
  "status": "MISSING",
  "text": "Faltam 2 NF-e recebidas e 1 CT-e, segundo o SIEG",
  "missingTotal": 3,
  "signals": [ { "channel": "SIEG_NSU", "signal": "GAP", "text": "Lacuna de NSU 1200–1210 sem recuperação: pode faltar nota desta empresa" } ],
  "rows": null
}
```

- `status` ∈ `COMPLETE | MISSING | NOT_GUARANTEED | NO_REFERENCE`.
- `text` sai pronto, em pt-BR. As faltas vão na ordem NF-e recebidas, NF-e emitidas, NFC-e, CT-e, NFS-e, no máximo 3 tipos e "…" no fim.
- `signals` (lista e detalhe): `channel` ∈ `SIEG_NSU | SEFAZ | SEFAZ_CTE`; `signal` ∈ `GAP | READ_FAILURES | UP_TO_DATE | BEHIND | UNKNOWN`. Na lista vêm só `GAP`, `READ_FAILURES` e `BEHIND`.
- `rows`: `null` na lista; no detalhe, a matriz (ordem: mês corrente primeiro, depois o anterior; dentro do mês, NFE RECEIVED, NFE ISSUED, NFCE ISSUED, NFCE RECEIVED, CTE BOTH, NFSE BOTH):

```json
{ "type": "CTE", "side": "BOTH", "month": "2026-11", "windowFrom": "2026-11-01", "windowTo": "2026-11-29",
  "present": 9, "reference": { "source": "SIEG", "total": 8, "countedAt": "2026-11-30T08:12:00-03:00" },
  "missing": 0, "status": "COMPLETE", "reason": null,
  "bySource": [ { "source": "SIEG_PERIOD", "count": 0 }, { "source": "SIEG_NSU", "count": 6 }, { "source": "SEFAZ", "count": 5 } ],
  "siegDelivered": null, "notice": null,
  "memory": "9 CT-e no Taxify (sem repetição) emitidos de 01/11/2026 a 29/11/2026, em qualquer papel da empresa; o SIEG informou 8 (3 como emitente + 5 como destinatário) em 30/11/2026 08:12. O SIEG não separa tomador; por isso só o total é comparado." }
```

- `reference`: `null` quando o estado é `NO_REFERENCE`, e então `reason` vem preenchido.
- `bySource`: só as origens com `count > 0`, na ordem `SIEG_PERIOD, SIEG_NSU, SEFAZ, ADN, UPLOAD, OTHER`.
- `siegDelivered` e `notice`: só nas linhas NFE (CMP-RN-09).
- `referenceStale` (boolean): CMP-RN-16.
- Linha informativa `{ "type": "NFE", "side": "OTHER_ROLES", "present": n, "reference": null, "status": null }`: os outros papéis da CMP-RN-01. Entra só no detalhe, só quando `n > 0`, e logo depois de NFE ISSUED.

**`summary.completeness` (novo):** `{ "COMPLETE": n, "MISSING": n, "NOT_GUARANTEED": n, "NO_REFERENCE": n }`, na mesma base do `byStatus`.

**Parâmetro novo `completude`** (lista, combinável, repetível, valores do `status`). O filtro é aplicado depois da avaliação, como o `situacao`; a paginação e a ordenação seguem a CP-RN-14. Com a chave desligada, o parâmetro é ignorado.

## 8. Modelo de dados

| Item | Detalhe |
|---|---|
| Índice novo | `idx_fd_company_type_issue_role` em `fiscal_documents (company_id, document_type, issue_date, company_role, deleted)`. Migration Java **V91_23__FiscalDocumentsCompletenessIndex** (número provisório: confirmar o próximo livre no merge), pelo `OnlineIndexes` (como a V91_17: `ALGORITHM=INPLACE, LOCK=NONE`, idempotente). A tabela é grande, então medir o tempo no taxify_dev antes e registrar no PR. |
| `capture_period_counts` | Nenhuma coluna nova. Passa a ter linhas `document_type = 'NFSE'`, `channel = 'SIEG'` (CMP-RN-15). |
| `CaptureCounts.siegNfe` / `lastCheckedBySide` / `queue()` | Continuam filtrando `document_type = 'NFE'`; conferir que as linhas NFSE não entram na fila nem no "importado". |

## 9. Variáveis de ambiente

| Variável | Padrão | Quem liga |
|---|---|---|
| `TAXIFY_CAPTURE_PANEL_COMPLETENESS_ENABLED` | `false` | Tony aprova; devops liga na EC2 depois do paralelo |
| `TAXIFY_CAPTURE_PANEL_COMPLETENESS_COUNT_MATCH_MINUTES` | `10` | Sem aprovação (ajuste técnico) |

A gravação de NFSE (CMP-RN-15) **não** depende da chave: é só um número a mais da mesma resposta, e precisa de dias de histórico quando a chave for ligada.

## 10. Logs

- `capture.panel.completeness firm={id|all} companies={n} presentRows={n} ms={n}`: uma linha por requisição da lista, só ids e contagens.
- `capture.panel.completeness.failed firm={id} error={classe}`: falha das consultas novas. O painel **não cai**: os campos de completude vêm `null` e a situação volta a usar `imported_total` naquela resposta.
- Nunca CNPJ, chave, nome de empresa nem valor.

## 11. Critérios de aceite

- **CA-CMP-01 (CMP-RN-01, 11):** Dado a empresa A com 5.429 NF-e emitidas de nov na janela, todas com origem SIEG+NSU, e SIEG informando 5.429, quando o painel abre com a chave ligada, então emitidas mostram 5.429/5.429, `missing = 0`, a situação SIEG não é `PENDENTE` por NF-e e a completude é `COMPLETE`.
- **CA-CMP-02 (CMP-RN-07, 10):** Dado recebidas com presente 2.500 e SIEG 2.502, então a linha fica `MISSING` com 2, a situação é `PENDENTE` "Faltam 2 NF-e recebidas" e o texto da completude é "Faltam 2 NF-e recebidas, segundo o SIEG".
- **CA-CMP-03 (CMP-RN-03):** Dado o caso CA-02, quando o NSU grava as 2 notas e o painel é reaberto, sem nova volta da fila, então a linha fica `COMPLETE`.
- **CA-CMP-04 (CMP-RN-02):** Dado uma NF-e emitida em 30/11/2026 21:30 de Recife (01/12 00:30 UTC), então ela **não** conta no presente da janela de novembro.
- **CA-CMP-05 (CMP-RN-05, 06):** Dado CT-e com SIEG 3 (emitente) + 5 (destinatário), contados junto com a NF-e do lado, e 9 CT-e no Taxify, então a linha CTE BOTH fica `COMPLETE`, com a memória explicando que só o total se compara.
- **CA-CMP-06 (CMP-RN-06):** Dado a linha NFCE contada 2 dias antes da linha NFE do mesmo lado, então NFCE fica `NO_REFERENCE` com o motivo "contagem do SIEG de outra verificação".
- **CA-CMP-07 (CMP-RN-08, 10):** Dado um escritório em modo NSU com lacuna aberta e uma empresa sem falta nenhuma, então a completude é `NOT_GUARANTEED` com o sinal `GAP`.
- **CA-CMP-08 (CMP-RN-09):** Dado recebidas com referência 10, presente 10 e SIEG entregou 9 (uma nota só de upload), então a linha fica `COMPLETE` com o aviso informativo e sem pendência.
- **CA-CMP-09 (CMP-RN-13):** Dado uma NF-e com origens SIEG+NSU e SEFAZ, então ela conta 1 em `present` e 1 em cada origem do `bySource`.
- **CA-CMP-10 (CMP-RN-12):** Dado 306 empresas no escopo, então a lista executa o mesmo número de consultas que com 3 empresas, e o `EXPLAIN` da contagem usa `idx_fd_company_type_issue_role` com "Using index".
- **CA-CMP-11 (CMP-RN-11):** Dado a chave desligada, então a resposta é idêntica à de hoje (campos novos `null`) e o `missing` vem de `imported_total`.
- **CA-CMP-12 (isolamento):** Dado um FISCAL do escritório E1 pedindo o detalhe de uma empresa de E2, então a resposta é 404, sem corpo de completude.
- **CA-CMP-13 (CMP-RN-15):** Dado um ciclo da busca por período com `contar-xmls` trazendo NFS-e 4 (emitente) e 2 (destinatário), então existem linhas NFSE ISSUED=4 e RECEIVED=2 do mês, e o número de chamadas ao SIEG do ciclo não muda.
- **CA-CMP-14 (CMP-RN-10, CP-RN-22):** Dado 01/12, com novembro fechado e faltando 3 NF-e emitidas, então a completude é `MISSING` "Faltam 3 NF-e emitidas em nov/2026, segundo o SIEG" até a virada seguinte.
- **CA-CMP-16 (CMP-RN-01, 03; casos de produção com números sintéticos):** Dado quatro empresas com `imported_total` 0, 0, 0 e 2, e no banco 1.020/1.000, 98/100, 300/300 e 280/300 (emitidas presentes / SIEG), quando o painel abre, então ficam respectivamente `COMPLETE`, `MISSING` 2, `COMPLETE` e `MISSING` 20, nunca "faltam 1.000".
- **CA-CMP-17 (CMP-RN-03, `stored_any` velho):** Dado `stored_any_source_total = 1` gravado há 2 dias e 1.500 NF-e emitidas no banco na janela, então `present = 1.500`, sem esperar nova volta da fila.
- **CA-CMP-18 (CMP-RN-01, "lado misturado"):** Dado 1.400 NF-e emitidas, 1.420 NF-e recebidas (`RECIPIENT`) e 10 NFC-e emitidas na janela, com `stored_any_source_total = 2.830` gravado, então emitidas `present = 1.400` e recebidas `present = 1.420`. Nenhum lado soma o outro nem as NFC-e, e o número gravado é ignorado.
- **CA-CMP-19 (CMP-RN-02, 16):** Dado SIEG emitidas 117 contado em 27/11 e janela recontada até 29/11, com 117 notas até 27/11 e 15 em 28-29/11, então `present = 117`, `missing = 0`; com a contagem acima de `siegFreshHours`, `referenceStale = true`.
- **CA-CMP-20 (CMP-RN-01):** Dado recebidas com SIEG `CnpjDest` 10, 10 notas `RECIPIENT` e 60 `THIRD_PARTY`, então a linha NFE RECEIVED mostra 10/10 `COMPLETE` e a linha "Outras participações" mostra 60, sem falta.
- **CA-CMP-15 (CMP-RN-14):** Dado uma empresa de escritório sem SIEG com 40 NF-e no mês, então a lista mostra "Sem total de referência" e o detalhe mostra 40 com o motivo "a empresa não usa o SIEG".

## 12. Casos de teste (dados fictícios, empresa "Empresa Exemplo Ltda", CNPJ 11.222.333/0001-81)

| CT | Cenário | Conta | Esperado |
|---|---|---|---|
| CT-01 | Emitidas: 0 período, 5.429 NSU; SIEG 5.429 | 5.429 − 5.429 = 0 | `COMPLETE`, não `PENDENTE` |
| CT-02 | Recebidas: 150 período + 2.350 NSU (40 também SEFAZ) = 2.500 distintas; SIEG 2.502 | 2.502 − 2.500 = 2 | `MISSING` 2; `bySource` período 150, NSU 2.350, SEFAZ 40 |
| CT-03 | Presente 703 > SIEG 687 | max(0, −16) = 0 | `COMPLETE` |
| CT-04 | Borda de fuso: nota 30/11 20:59 e outra 30/11 21:00 (Recife), janela de nov até 30/11 | a 1ª conta, a 2ª não | presente de nov +1 |
| CT-05 | Virada: em 01/12 03:00, novembro fechado com janela null | mês cheio de nov convertido | `previousMonth.present` correto |
| CT-06 | NFC-e recebidas: referência 0 e presente 0 | n/a | linha não aparece |
| CT-07 | CT-e: SIEG ISSUED 3, RECEIVED nulo | soma incompleta | `NO_REFERENCE` |
| CT-08 | NFS-e com janelas NFE diferentes entre os lados | n/a | `NO_REFERENCE` "lados verificados em janelas diferentes" |
| CT-09 | Contagem NFCE 9 min depois da NFE / 11 min depois (limite 10) | n/a | com referência / `NO_REFERENCE` |
| CT-10 | `READ_FAILURES` 2 e linhas completas | n/a | `NOT_GUARANTEED` |
| CT-11 | SEFAZ `ult_nsu < max_nsu` e linhas completas | n/a | `COMPLETE` + sinal `BEHIND` |
| CT-12 | Nota com `deleted = 1` | n/a | não conta |
| CT-13 | Escritório bloqueado | n/a | situação `BLOQUEADA`, completude calculada |
| CT-14 | FISCAL sem a empresa na carteira, mesmo escritório | n/a | a empresa não aparece na lista; detalhe 404 |
| CT-15 | Duas instâncias: as duas gravam NFSE do mesmo mês ao mesmo tempo | upsert | 1 linha, sem erro de chave |
| CT-16 | Consulta nova lança exceção (mock) | n/a | painel 200, completude `null`, situação pela regra antiga, log `completeness.failed` |
| CT-17 | Filtro `completude=MISSING` com 2 de 5 empresas | n/a | `totalElements = 2`, `summary.completeness` sobre as 5 |
| CT-19 | Lado misturado: 1.401 ISSUER NFE + 1.424 RECIPIENT NFE + 5 NFC-e; `stored_any` = 2.830 | 1.401 / 1.424 | emitidas 1.401, recebidas 1.424; NFC-e só na linha NFCE |
| CT-20 | `provider_counted_at` 27/11 10:00 (Recife = 27/11 UTC), `window_end` 29/11 | fim efetivo 27/11 | notas de 28-29/11 fora |
| CT-21 | `window_end` 29/11 e `provider_counted_at` 30/11 01:00 UTC | min(29/11, 30/11) = 29/11 | janela até 29/11 |
| CT-18 | Desempenho: 306 empresas × ~2.000 NF-e/mês no taxify_dev | n/a | número de consultas constante; p95 ≤ hoje + 300 ms |

## 13. Tarefas por agente

**Backend (primeiro; o contrato está fechado na seção 7, então o front pode rodar em paralelo):**
- **B-CMP-01** Índice V91_23 (OnlineIndexes) e medição do tempo no taxify_dev.
- **B-CMP-02** CMP-RN-15: `recordOtherTypeCounts` grava NFSE por lado; ajustar a leitura nula de `nfse` no `SiegClient`/`SiegDocumentCounts`. Testes: CA-13 e CT-15.
- **B-CMP-03** `CapturePanelRepository`:
  - `COUNTS_SELECT` lê NFE, NFCE, CTE e NFSE do mês corrente e do anterior, com `provider_counted_at`;
  - consulta nova agrupada do presente por (empresa, lado/janela, tipo, papel) no escopo, juntando com as janelas NFE (CMP-RN-01/02/12, deslocamento de fuso passado em parâmetro a partir do `IssuePeriod`);
  - leitura dos sinais (`capture_stream`, `capture_read_failures` por escritório; `max_nsu` de `sefaz_dist_control` e `sefaz_cte_dist_control` no `COMPANY_SELECT`);
  - investigar e registrar no PR a causa do `stored_any_source_total` com "lado misturado" (hipótese: `countStored` soma NFC-e). Corrigir `countStored` para `Nfe` é aceitável, porque o número segue gravado para a memória antiga, mas não é pré-requisito.
- **B-CMP-04** Regra pura nova `CaptureCompletenessRules` (sem I/O), com CMP-RN-04 a 10; `CaptureSituationRules` recebe o presente no lugar do importado quando a chave estiver ligada (CMP-RN-11).
- **B-CMP-05** Detalhe: quebra por origem (CMP-RN-13), `siegDelivered` e aviso (CMP-RN-09), mês civil sem linha SIEG (CMP-RN-14); textos em `messages` pt-BR.
- **B-CMP-06** DTOs aditivos, `summary.completeness`, parâmetro `completude` nas duas rotas, chave e fallback (CMP-RN-11, log).

**Frontend (`C:\workspace\taxify-front\src\app\features\capture-panel\`):**
- **F-CMP-01** Lista:
  - a coluna "NF-e (vindas / total SIEG)" vira "NF-e (no Taxify / total SIEG)" e usa `present`;
  - coluna nova "Completo?", com selo (Completo verde, Faltam vermelho, Não garantido âmbar, Sem referência cinza) e o `text` em tooltip;
  - card do resumo e filtro `completude`.
  
  Com os campos `null`, a tela fica como hoje.
- **F-CMP-02** Detalhe:
  - seção "Tudo desta empresa está no Taxify?", com a matriz (tipo/lado, no Taxify, informado pelo SIEG e quando, faltam, origens, memória);
  - os sinais por canal;
  - o aviso da CMP-RN-09;
  - a frase "uma nota pode ter vindo de mais de uma origem".
  
  A legenda (`capture-panel.component.html:197`) e os textos "vindas do SIEG" passam a usar `present`.
- **F-CMP-03** Testes de unidade dos formatos (ajustar `capture-format.spec.ts` e `capture-panel.component.spec.ts`).

**QA:**
- **Q-CMP-01** CA-01 a 15 no taxify_dev, com a chave ligada e desligada.
- **Q-CMP-02** Paralelo de 1 semana: 10 empresas conferidas pelo Fiscal contra o portal do SIEG (incluindo as que hoje aparecem 0/5.429, 0/687 e 150/2.502); registrar os falsos positivos e negativos.
- **Q-CMP-03** Desempenho (CT-18) e isolamento (CA-12, CT-14).

## 14. Riscos, pré-requisitos e próximos

- **Mascaramento (herança da B1):** uma nota só de upload ou SEFAZ pode "compensar" uma que o SIEG tem e o Taxify não. Fica visível pelo aviso da CMP-RN-09, mas não vira pendência (P-CMP-02).
- **CT-e e NFS-e pelo total:** o tomador que não é destinatário infla o presente e pode esconder falta. A memória explica isso. Para refinar seria preciso a semântica dos filtros do SIEG (fase 2).
- **Contagem do SIEG velha:** a referência é a da última verificação (até ~30 h). O presente é sempre de agora, e a tela mostra o `countedAt`.
- **Índice em tabela grande:** online, mas medir antes; a janela de deploy é a de sempre.
- **Go-live:** paralelo Q-CMP-02 e aprovação do Tony para ligar a chave. Não há SES nem jurídico (não sai e-mail; a plataforma só vê números que já via).
- **Próximos (fora desta spec, só citados):** teto de 50 notas por lado por turno da busca por período, 429 abortando o resto do turno e janelas de 24 h (`TAXIFY_CAPTURE_PANEL_*`). Enquanto isso não for resolvido, a referência pode demorar a ser recontada.

### Fase 2 (em avaliação, não implementar)

Nenhuma outra integração dá total por mês. Candidatos, por ordem de valor:
1. Sinal `BEHIND` da SEFAZ rebaixando para `NOT_GUARANTEED` quando persistir por mais de X h.
2. Atribuir lacuna e erro de leitura do NSU à empresa. Hoje é impossível sem guardar conteúdo (decisão da N2).
3. Conferência nota a nota sob demanda por empresa: listar as chaves no SIEG, com custo de 2 req/min, conta a fazer.
4. Eventos (cancelamento) com total, se o SIEG oferecer.

## 15. Fora do escopo

- Mudar o skip, a reconciliação, o `known_gap` e o "Sincronizar agora".
- Os eventos.
- E-mail ou alerta de falta.
- Os itens do teto de 50 notas, do 429 e das janelas (seção 14).
- Mexer na captura de NFC-e e CT-e pelo período (etapas `SIEG_NFCE`/`SIEG_CTE`, desligadas).

## 16. Perguntas em aberto (nenhuma bloqueia)

| P | Pergunta | Opções | Recomendação | Impacto se diferente |
|---|---|---|---|---|
| **P-CMP-01** | Falta de NFC-e, CT-e ou NFS-e deve deixar a empresa `PENDENTE` (situação da captura)? | (a) só na completude; (b) também na situação | **(a)** na fase 1. A situação mede a saúde das rotinas, e a captura de NFC-e e CT-e pelo período está desligada: (b) pintaria de Pendente boa parte da carteira de uma vez. Rever depois do paralelo | (b): +1 condição em `siegPending` e no filtro `tipo`; texto novo |
| **P-CMP-02** | Quando o Taxify tem o total, mas parte veio de fora do SIEG e o SIEG entregou menos que informa, isso é pendência? | (a) aviso informativo; (b) `NOT_GUARANTEED`; (c) `MISSING` | **(a)**: o pedido é "está tudo aqui?" e está; o aviso deixa a conferência possível | (b)/(c): mais alarmes, sobretudo em escritórios com SEFAZ ligada |
| **P-CMP-03** | O console da plataforma mostra a matriz por origem? | (a) sim, só números; (b) só o estado | **(a)**: só contagens, como o painel da plataforma já mostra hoje (sem chave, CNPJ nem valor); não amplia a exceção da F1-RN-15 | (b): o front da plataforma esconde `rows` |
| **P-CMP-05** | Para comparar com o SIEG, "NF-e recebidas" é só `RECIPIENT` ou qualquer papel que não seja emitente? | (a) só `RECIPIENT`, com os demais numa linha informativa; (b) `<> ISSUER`, como hoje | **(a)**: é o que o `CnpjDest` do SIEG conta. Com (b), os documentos de transportador e de autorizado no XML (1.424 × 11 em produção) escondem falta real de destinatário | (b): falta de recebidas fica subestimada; sem linha "Outras participações" |
| **P-CMP-04** | Lacuna ou erro de leitura do NSU, que são do **escritório**, devem marcar todas as empresas dele como "Não garantido"? | (a) sim; (b) só um aviso no topo do painel | **(a)**: não se sabe de qual empresa é a nota, e dizer "completo" seria falso; o texto deixa claro que é do escritório | (b): o estado não muda e aparece uma faixa no topo |
