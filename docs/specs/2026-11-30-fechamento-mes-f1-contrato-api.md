# Fechamento do mês, F1: contrato final da API (para o frontend)

> Complementa a seção 4 de [2026-11-30-fechamento-mes-etapas-4-a-6.md](2026-11-30-fechamento-mes-etapas-4-a-6.md). Vale o que está aqui
> onde houver diferença (seção "Desvios" no fim). Base: `/taxify-service/api/v1`. Datas `AAAA-MM-DD`, competência `AAAA-MM`,
> dinheiro e percentual como **texto** decimal (dinheiro com 2 casas, percentual com 4). Datas com hora saem com o offset de Recife.

## 0. Liga/desliga e menu

- Teto: `TAXIFY_MONTH_CLOSING_ENABLED` (padrão `false`) e `TAXIFY_MONTH_CLOSING_DUE_SOON_BUSINESS_DAYS` (padrão `3`).
- Funcionalidade de rollout: `taxify.fiscal.month-closing-board` (linha semeada em `DEVELOPMENT`; console da plataforma libera por escritório).
  **O menu usa `GET /features/me`**: `features["taxify.fiscal.month-closing-board"] === true` mostra "Fechamento".
- Desligada: **toda** rota abaixo, exceto as da plataforma (`/platform/**`), responde `404 error.feature.not.available`.
- Escritório bloqueado: leituras 200; `PUT` 403 `error.firm.access.blocked`.

## 1. Painel: `GET /fiscal/month-closing` (`TAX_ASSESSMENT_VIEW`)

Query: `competence` (padrão: mês anterior), `status` (lista, CSV ou repetido: `OVERDUE,DUE_SOON,PENDING,DONE,NOT_APPLICABLE,NO_DEADLINE,PAID_AT_SOURCE`),
`obligationCode` (lista), `regime` (lista de `TaxRegime`), `search` (nome ou dígitos do CNPJ), `page` (0), `size` (20, máx. 100).
Paginação **por empresa**, depois de filtrar e ordenar: empresas com `OVERDUE` primeiro, depois o menor `dueDate` ainda em aberto, depois o nome.
Com filtro de `status`/`obligationCode`, só ficam as empresas que têm obrigação que bate, e `obligations` traz só as que batem; o `summary` conta
as obrigações dessa lista filtrada inteira (não só da página). Sem filtro, empresas sem nenhuma obrigação aplicável aparecem com `obligations: []`.

```json
{
  "competence": "2026-11",
  "holidaysLoaded": false,
  "summary": { "companies": 42, "overdue": 3, "dueSoon": 7, "pending": 60, "done": 15, "notApplicable": 2, "noDeadline": 1, "paidAtSource": 4 },
  "page": 0, "size": 20, "totalElements": 42,
  "content": [
    {
      "companyId": "6f1d...", "name": "Empresa Exemplo Ltda", "document": "11222333000181",
      "taxRegime": "SIMPLES_NACIONAL", "alerts": ["RBT12_PROPORTIONAL"],
      "closingStatus": "OPEN", "estimatedTotalTaxes": "2966.25",
      "obligations": [
        { "code": "PGDAS_D", "name": "PGDAS-D", "kind": "DECLARATION", "dueDate": "2026-12-21", "status": "PENDING",
          "amount": null, "markedBy": null, "markedAt": null, "version": null }
      ]
    }
  ]
}
```

- `status`: `DONE`/`NOT_APPLICABLE` são marcação do usuário; `NO_DEADLINE` = prazo vindo do e-Fisco sem extrato; `PAID_AT_SOURCE` = sugestão (extrato com
  `icmsPago >= icmsARecolher > 0`), nunca gravada; `OVERDUE`/`DUE_SOON`/`PENDING` calculadas com a data de hoje em Recife.
- `holidaysLoaded = false`: os feriados do ano do prazo não estão cadastrados (P-FM-02); mostrar "o prazo considera só fim de semana".
- `version` (da marcação) é o que o `PUT` devolve; `null` enquanto não há marcação.
- `alerts` são códigos da apuração (`REGIME_MISSING`, `RBT12_PROPORTIONAL`...); `closingStatus` `OPEN`/`CLOSED`.

## 2. Ficha: `GET /fiscal/month-closing/{companyId}?competence=` (`TAX_ASSESSMENT_VIEW`)

```json
{
  "competence": "2026-11", "holidaysLoaded": false,
  "holidaysWarning": "Feriados de 2026 não cadastrados: o prazo considera só fim de semana.",
  "companyId": "6f1d...", "name": "Empresa Exemplo Ltda", "document": "11222333000181",
  "taxRegime": "SIMPLES_NACIONAL", "alerts": [], "closingStatus": "OPEN", "estimatedTotalTaxes": "2966.25",
  "obligations": [
    { "code": "PGDAS_D", "name": "PGDAS-D", "kind": "DECLARATION", "dueDate": "2026-12-21", "status": "DONE", "amount": "1983.75",
      "markedBy": "fiscal.exemplo", "markedAt": "2026-12-14T10:15:00-03:00", "version": 3,
      "sourceReference": "Res. CGSN 140/2018, arts. 38 e 40", "sourceUrl": null, "revenueCode": null,
      "dueRuleText": "Dia 20 do mês seguinte; dia não útil: próximo dia útil", "doneAt": "2026-12-14", "notes": "guia paga" }
  ],
  "blocks": {
    "simples": {
      "origin": "ASSESSMENT", "label": "Prévia do PGDAS-D/DAS (pelas notas)",
      "lines": [
        { "description": "DAS - Anexo I", "base": "15000.00", "rate": "13.2250", "amount": "1983.75",
          "memo": "Revenda de mercadorias, 3ª faixa. RBT12 R$ 120000.00.", "dueDate": null }
      ],
      "warnings": ["Prévia pelas notas. Não considera ST/monofásico, fator R, NFS-e na receita e receita sem nota. Confira antes de digitar no PGDAS-D."]
    },
    "retentions": {
      "origin": "RETENTIONS", "label": "Retenções a recolher",
      "lines": [
        { "description": "DARF 1708 - IRRF", "base": null, "rate": null, "amount": "45.00", "memo": "2 retenção(ões) em notas do mês. Vencimento 18/12/2026.", "dueDate": "2026-12-18" },
        { "description": "DARF 5952 - PIS/COFINS/CSLL", "base": null, "rate": null, "amount": "13.95", "memo": "...", "dueDate": "2026-12-18" },
        { "description": "INSS retido: informar na EFD-Reinf/DCTFWeb (sem DARF)", "base": null, "rate": null, "amount": "110.00", "memo": "...", "dueDate": "2026-12-18" }
      ],
      "warnings": ["O vencimento antecipa só o fim de semana; feriados não são considerados nesta conta. Confira no portal oficial."]
    },
    "presumido": null,
    "fronteira": {
      "origin": "EFISCO_EXTRACT", "label": "DAE da Fronteira (ICMS antecipado - PE)",
      "lines": [
        { "description": "ICMS a recolher (extrato do e-Fisco)", "base": null, "rate": null, "amount": "500.00", "memo": "Extrato 0001, vencimento 28/12/2026.", "dueDate": "2026-12-28" },
        { "description": "ICMS pago (extrato do e-Fisco)", "amount": "500.00", "dueDate": "2026-12-28" },
        { "description": "Valor da guia ajustada pelo Taxify", "amount": "480.00", "dueDate": "2026-12-28" }
      ],
      "warnings": []
    }
  }
}
```

- Bloco que não se aplica = `null`: `simples` só Simples Nacional; `presumido` só Lucro Presumido (PIS e COFINS; **nunca** IRPJ/CSLL, P-FM-13); `fronteira` só com IE ativa em PE
  (sem extrato: `warnings` "Extrato do e-Fisco não encontrado..." e a linha de prévia); `retentions` só quando há retenção a recolher (DARF 1708, DARF 5952, INSS sem DARF).
- O código de receita do DAE da Fronteira **não** é mostrado (P-FM-14). O do PIS/COFINS do Presumido só aparece no texto da linha se o catálogo tiver uma obrigação
  `CONFIRMED` de código `DARF_PIS` / `DARF_COFINS` com `revenueCode` (convenção a combinar com o Fiscal).
- Sempre exibir o texto fixo "Os prazos são apoio; confira no portal oficial" (é da tela, não vem da API).

## 3. Marcar: `PUT /fiscal/month-closing/{companyId}/obligations/{obligationCode}?competence=AAAA-MM` (`TAX_ASSESSMENT_CLOSE`)

```json
{ "status": "DONE", "amount": "1983.75", "doneAt": "2026-12-14", "notes": "guia paga", "version": 3 }
```

- `status`: `DONE`, `NOT_APPLICABLE` ou `PENDING` (**apaga** a marcação; a linha volta a ser calculada). `amount` texto, `>= 0`, até 2 casas (3 casas = 400, não arredonda).
  `doneAt` opcional (padrão hoje; não pode ser futura). `notes` até 500. `version` = a da marcação lida (`null`/ausente só na primeira marcação).
- Resposta 200: o objeto de obrigação da ficha (com `version` novo; com `PENDING`, `version: null` e a situação recalculada).
- Competência depois do mês atual: 400.

## 4. Ajuste por empresa: `/companies/{companyId}/obligation-settings`

- `GET` (`COMPANIES_VIEW`) → `[ { "obligationCode": "DCTFWEB", "mode": "ALWAYS", "fromCompetence": "2026-11" } ]`
- `PUT` (**ADMIN**) corpo `{ "obligationCode": "DCTFWEB", "mode": "ALWAYS" | "NEVER" | null, "fromCompetence": "2026-11" }` (`fromCompetence` ausente = mês atual;
  `mode: null` remove o ajuste que começa nessa competência). Responde a lista inteira.

## 5. Catálogo

- `GET /obligation-types` (qualquer logado; 404 com a flag desligada): confirmadas e vigentes hoje.
- Plataforma (`@PlatformAdminOnly`, **não** dependem da flag, para cadastrar antes do go-live):
  `GET/POST /platform/obligation-types`, `GET/PUT /platform/obligation-types/{id}`, `POST /platform/obligation-types/{id}/confirm`.
  `PUT` em `DRAFT` altera no lugar; `PUT` em `CONFIRMED` (a versão mais nova do código) cria a **próxima versão em `DRAFT`** (`validFrom` tem de ser posterior); `confirm` grava
  `confirmedBy/At` e encerra (`validTo`) a anterior no mês anterior ao `validFrom` da nova.

```json
{ "code": "PGDAS_D", "name": "PGDAS-D", "kind": "DECLARATION", "periodicity": "MONTHLY", "annualMonth": null,
  "dueRule": "FIXED_DAY", "dueDay": 20, "dueMonthOffset": 1, "nonBusinessDayRule": "NEXT",
  "regimes": ["SIMPLES_NACIONAL"], "uf": null, "cityCode": null, "requiresStateRegistrationUf": null,
  "defaultMode": "AUTO", "revenueCode": null, "sourceReference": "Res. CGSN 140/2018, arts. 38 e 40", "sourceUrl": null,
  "validFrom": "2026-01-01", "validTo": null }
```
  Saída acrescenta `id`, `version` (do catálogo), `status` (`DRAFT|CONFIRMED|RETIRED`), `confirmedBy`, `confirmedAt`. `kind`: `DECLARATION|PAYMENT`; `periodicity`: `MONTHLY|QUARTERLY|ANNUAL`;
  `dueRule`: `FIXED_DAY|LAST_BUSINESS_DAY|FROM_SOURCE`; `nonBusinessDayRule`: `NEXT|PREVIOUS|NONE` (só vale em `FIXED_DAY`); `defaultMode`: `AUTO|OPT_IN`.
  Anual: aparece no painel da competência `annualMonth` (qualquer ano), com o prazo contado a partir de dezembro do ano anterior + `dueMonthOffset`.
- Feriados (`@PlatformAdminOnly`): `GET /platform/holidays?year=2026`, `POST /platform/holidays` `{ "date":"2026-12-25","scope":"NATIONAL|UF|CITY","uf":"PE","cityCode":"2611606","name":"...","sourceReference":"..." }` (201),
  `DELETE /platform/holidays/{id}` (204). `NATIONAL` sem UF/município; `UF` só `uf`; `CITY` só `cityCode` (IBGE, 7 dígitos).

## 6. Erros (`{timestamp, status, code, message, details}`; campos extras no topo)

| Status | Code | Extra |
|---|---|---|
| 404 | `error.feature.not.available` | |
| 400 | `error.obligation.competence.invalid` / `.competence.future` / `.status.invalid` / `.amount.invalid` / `.done.date.invalid` / `.notes.invalid` | |
| 404 | `error.obligation.not.applicable` / `error.obligation.type.not.found` / `error.Company.not.found` (empresa de outro escritório ou fora da carteira) | |
| 409 | `error.obligation.conflict` | `currentVersion` (versão gravada; `null` se a marcação nasceu em paralelo) |
| 400 | `error.obligation.type.invalid` / `.type.source.required` | |
| 409 | `error.obligation.type.overlap` / `.type.code.exists` / `.type.not.draft` / `.type.newer.exists` | |
| 400/404/409 | `error.obligation.holiday.invalid` / `.year.invalid` / `.not.found` / `.duplicate` | |
| 403 | `error.firm.access.blocked` (escrita com escritório bloqueado) | existentes |

Pendências novas: `OBLIGATION_DUE_SOON` e `OBLIGATION_OVERDUE` (MEDIA), uma por (empresa, obrigação, competência), pelo `PendencyFinder`; aparecem em `GET /pendencias` e somem sozinhas quando a obrigação é marcada.

## 7. Desvios da spec e pontos em aberto

- **Plano (FM-RN-17 / P-FM-12):** não foi criado `PlanServiceEnum.MONTH_CLOSING` nem o corte por plano. Vale a recomendação (a) da P-FM-12 (incluído no teste e em todos os planos); o
  controle é só a flag (teto + estágio por escritório). Se o Tony escolher (b), é uma tarefa pequena depois.
- **Feriados (P-FM-02, sem resposta):** tabela `calendar_holidays` nasce **vazia**; enquanto o ano do prazo não tem feriado, `holidaysLoaded=false` e o prazo considera só fim de semana.
- **Catálogo (P-FM-01):** nenhuma obrigação é semeada; nenhum prazo, fonte ou código de receita está no código. Cadastrar como `DRAFT` (lista 4.11 da spec) e o Fiscal confirma. Prazos/fontes marcados
  "a validar" na spec (dia não útil do DAS, DeSTDA exclusões P-FM-04, EFD-Reinf P-FM-15, DEFIS P-FM-16, DAE P-FM-14) continuam do Fiscal.
- **Fronteira `FROM_SOURCE`:** a única fonte de prazo implementada é o extrato do e-Fisco (`dataVencimento` da competência).
- **Situação `PAID_AT_SOURCE`** entra no `summary` (`paidAtSource`) e no filtro `status`; a spec só a citava na ficha.
- **`DUE_SOON`** conta os dias úteis restantes **depois de hoje** até o prazo (inclusive); no dia do prazo é `DUE_SOON` (0 dias úteis), no dia seguinte `OVERDUE`.
- O painel calcula todas as empresas filtradas para poder ordenar por "vencida primeiro" e só então pagina; só as empresas da página vão à apuração (valor estimado e alertas).
- FM-RN-09 mantida: marcar `DONE` não altera `fiscal_period_closings.guide_*` (P-FM-17 (a)).
