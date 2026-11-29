# Entrega 1b da contratação: vincular o escritório a um plano do catálogo (sem gateway)

> Feature nova, continuação da [Contratação e cobrança do Taxify](2026-11-29-contratacao-e-cobranca.md) (CC-RN-xx).
> Pedido do Tony (2026-11-29): depois da vitrine (Entrega 1), a CS Hub precisa **registrar no Taxify qual plano cada
> escritório contratou**, com faixa, ciclo e valor, e passar a valer os limites do plano. Sem gateway e sem cobrança:
> o pagamento continua por fora, como hoje.
>
> É **regra comercial**, não fiscal. Nenhum preço é definido aqui: o valor vem sempre da versão publicada do catálogo
> (CC-RN-01b/01c). Os exemplos usam planos e valores fictícios ("Fixo Teste", "Faixa Teste").
>
> Caminhos relativos a `C:\workspace\taxify` (backend, pacote `br.com.cshub.taxify`, abreviado `…`) e
> `C:\workspace\taxify-front\src\app` (frontend).

## 0. Status e decisões

| Item | Situação |
|---|---|
| Vínculo, troca com histórico, valor calculado e guardado, tela "Seu plano", console | **Pronto para implementar.** Nenhuma pergunta bloqueia o desenvolvimento |
| Aplicar os limites do plano (empresas e usuários) | Implementar já, mas **nasce desligado** (`TAXIFY_PLAN_LIMITS_ENFORCED=false`): com a chave desligada o Taxify mostra o aviso e registra no log o que teria bloqueado (paralelo). Ligar na EC2: Tony |
| Módulos do plano | **Só vitrine** (VP-RN-12). Não bloqueiam nada nesta entrega |
| Confirmar antes do primeiro vínculo real | P-VP-01 (faixa escolhida × calculada) e P-VP-02 (aceitar vínculo acima do limite). Têm recomendação; não travam o dev |

Decisões já tomadas que esta entrega respeita (não se reabrem):
- **P-CC-16/17:** o assinante fica na versão dele (preço, limites e módulos) até migração explícita da plataforma.
  Aqui: o vínculo guarda o snapshot da versão; publicar uma versão nova não muda nenhum vínculo (VP-RN-05).
- **CC-RN-01d:** o Taxify calcula o valor; a faixa é a da contagem de empresas em uso. Aqui a contagem é feita no
  momento do vínculo (VP-RN-04).
- **F1-RN-10a:** contagem de empresas e usuários em uso (empresa inativa não ocupa vaga; matriz e filial contam à parte).
- **Isento (CS Hub, F1-RN-12):** nunca limitado, nunca vinculado.

O que esta entrega muda no que existe (explícito):
- `PlanLimitService` (`service/firmaccess/PlanLimitService.java:136-138`) hoje só limita o TRIAL ("ACTIVE e isento não
  têm limite nesta fase"). Passa a limitar também o ACTIVE/PAST_DUE **com vínculo** (VP-RN-09). ACTIVE sem vínculo
  continua sem limite.
- `GET /billing-taxify` devolve `subscription: null` sempre (`service/taxifybilling/TaxifyBillingService.java:104-105`).
  `subscription` continua nulo (é da Entrega 2, cobrança pelo gateway); entra o campo novo `currentPlan`.
- `PlatformPlanService.subscriptionsOf` devolve 0 hoje (`service/platformplan/PlatformPlanService.java:215-218`).
  Passa a contar os vínculos atuais.
- `firm_subscriptions.platform_plan_id` (V58, `domain/firmaccess/FirmSubscription.java:42-45`, nulo hoje) passa a
  receber o plano do vínculo atual, na mesma transação (cópia para filtro; a verdade é o vínculo).

Reaproveitado: `PlanQuote` e o cálculo da cotação (`domain/platformplan/PlanQuote.java`), `PlanQuoteTexts`,
`PlanShowcaseService.offerFor` (visibilidade pública/privada), `/platform/plans/preview?firmId=` (lista de planos para
o escritório), `firmRepository.lock` e `findForUpdate` (`PlatformFirmService.java:200-203`), `FirmEventService`
(trilha), `contactRequests.closeOnRelease` (`PlatformFirmService.java:232-234`), contagens com trava
(`countInUseLocking`), o 409 `error.plan.limit.*` e o toast do front (`core/models/api-error.model.ts:26-91`).

---

## 1. Problema e objetivo

Hoje "Liberar" só muda a situação do escritório para ACTIVE. Não fica registrado qual plano foi vendido, por quanto,
em que ciclo, nem desde quando. O escritório liberado fica **sem limite nenhum** (pode cadastrar 500 empresas num plano
de 10), e a tela `/assinatura` não mostra o que ele contratou. A CS Hub controla isso numa planilha.

| Objetivo | Medida |
|---|---|
| Todo escritório pagante tem plano registrado no Taxify | Escritórios ACTIVE não isentos sem vínculo → 0 em 60 dias (filtro "Sem plano" no console) |
| O valor cobrado por fora bate com o calculado | Divergências na conferência mensal da CS Hub (planilha × console) → 0 |
| O limite do plano vale | Escritórios acima do limite sem aviso → 0; novos cadastros acima do limite (com a chave ligada) → 0 |

## 2. Usuários e cenário

| Papel | O que faz | Frequência |
|---|---|---|
| Admin da plataforma (`@PlatformAdminOnly`) | Vincula, troca, encerra; libera a partir de um pedido com o plano preenchido | Na contratação e em cada troca |
| ADMIN do escritório | Vê "Seu plano" (plano, faixa, valor, ciclo, limites, uso, memória de cálculo); pede troca pelo pedido de contratação que já existe | Raro |
| FISCAL (e demais perfis) | Vê "Seu plano" sem o valor, só leitura | Raro |

**Escritório bloqueado** (BLOCKED, SUSPENDED, CANCELED): `/billing-taxify/**` continua liberado (F1-RN-09) e mostra o
plano. Limite não importa: escrita já está bloqueada. Vínculo novo só com o escritório ficando ACTIVE (VP-RN-02).

**Serviço do plano:** não entra em `PlanServiceEnum` (seção 3 da spec de contratação).

## 3. Histórias

- H1. Como admin da plataforma, quero escolher no "Gerenciar" do escritório o plano, a faixa, o ciclo, o início e uma
  observação, e ver o valor calculado antes de confirmar.
- H2. Como admin da plataforma, quero liberar um escritório a partir do pedido de contratação com o plano já preenchido.
- H3. Como admin da plataforma, quero trocar o plano (para cima ou para baixo) e ver o histórico de todos os vínculos.
- H4. Como admin da plataforma, quero ser avisado quando o escritório já passa do limite do plano escolhido.
- H5. Como ADMIN do escritório, quero ver meu plano, o valor, o ciclo e como o valor foi calculado.
- H6. Como Tony, quero que o limite do plano valha sem apagar nada do cliente.

---

## 4. Regras de negócio

### 4.1 Vínculo

- **VP-RN-01 O que é o vínculo.** Uma linha em `firm_plan_assignments` diz: este escritório tem este plano, nesta
  versão, neste ciclo, nesta faixa, por este valor, a partir desta data. Há **no máximo um vínculo atual** por escritório
  (`ended_at` nulo), garantido por índice único numa coluna gerada (seção 7), também com duas instâncias. Os anteriores
  ficam como histórico, nunca são apagados nem editados. O vínculo **não cobra nada**: é o registro do contrato.
- **VP-RN-02 Quando pode vincular.**

  | Situação efetiva do escritório | Pode? | Como |
  |---|---|---|
  | ACTIVE ou PAST_DUE | Sim | `PUT /platform/firms/{id}/plan` (vínculo novo ou troca) |
  | TRIAL, BLOCKED (qualquer motivo exceto `MANUAL`) | Só junto com "Liberar" | `POST /platform/firms/{id}/access/release` com `plan` no corpo: libera e vincula na mesma transação |
  | SUSPENDED, CANCELED, PENDING_VERIFICATION | Não | 409 `error.platform.plan.assignment.status` (+`firmStatus`). Reativar primeiro |
  | Isento (CS Hub) | Nunca | 409 `error.platform.plan.assignment.exempt` |

- **VP-RN-03 Plano e versão escolhíveis.** Só o que o escritório poderia ver na vitrine (mesma regra da CC-RN-03,
  `PlanShowcaseService.offerFor`): plano `active`, `PUBLIC` ou `PRIVATE` liberado para o escritório, com a versão
  **`PUBLISHED` vigente**. O corpo manda `planId` e `planVersionId`:
  - plano fora dessas condições: 400 `error.platform.plan.assignment.plan.unavailable`;
  - `planVersionId` não é mais a publicada (publicaram outra enquanto a tela estava aberta): 409
    `error.platform.plan.assignment.version.changed` (+`currentVersionId`, `currentVersionNumber`). A tela recarrega a
    cotação. Se a publicação comitar no mesmo instante, depois da leitura, o vínculo fica na versão lida: é o mesmo
    efeito de "o assinante fica na versão dele" e não é erro;
  - versão `TO_DEFINE` (sem valor): 400 `error.platform.plan.assignment.price.missing`. `PROVISIONAL` e `FINAL` podem
    (P-VP-04); o vínculo guarda o `price_status` e a tela mostra o selo "Preço provisório";
  - ciclo `ANNUAL` com `annual_enabled = false`: 400 `error.platform.plan.assignment.cycle.unavailable`.
- **VP-RN-04 Faixa** (só `TIERED_BY_COMPANIES`; em `FIXED`, `tierFromCompanies` precisa vir nulo, senão 400
  `error.platform.plan.assignment.tier.invalid`).
  - **Faixa calculada** = a da contagem de empresas em uso no momento do vínculo (CC-RN-01b; 0 empresas cai na
    primeira), contada com trava, depois de travar o escritório.
  - O admin pode **escolher uma faixa acima** da calculada (`tierFromCompanies` = `from_companies` de uma faixa da
    versão), por exemplo um escritório que negociou 51–100 porque vai crescer (P-VP-01). Faixa que não existe na versão:
    400 `error.platform.plan.assignment.tier.invalid`. Faixa abaixo da calculada: 409
    `error.platform.plan.assignment.tier.below.usage` (+`companiesInUse`, `calculatedTierFrom`, `calculatedTierTo`).
  - Sem `tierFromCompanies`: vale a calculada.
  - A faixa **não é limite**. O limite de empresas é o `MAX_COMPANIES` da versão (VP-RN-09).
  - Quando o uso muda de faixa depois do vínculo, nada muda sozinho nesta entrega (sem cobrança, não há "próximo
    período"). O console e a tela mostram o alerta "faixa divergente" (VP-RN-14) e a plataforma atualiza com uma troca
    de faixa (VP-RN-07). A recontagem automática por período é da Entrega 3 (CC-RN-01d).
- **VP-RN-05 Valor calculado e guardado (snapshot).** O valor é calculado pelo Taxify com o mesmo cálculo da vitrine
  (`PlanQuote`; CC-RN-01b/01c), nunca digitado:
  - `monthly_amount` = valor mensal da versão (`FIXED`) ou da faixa contratada (`TIERED_BY_COMPANIES`);
  - ciclo `MONTHLY`: `cycle_amount = monthly_amount`;
  - ciclo `ANNUAL`: `annual_gross = monthly_amount × 12`; `cycle_amount = round(annual_gross × (1 − desconto/100), 2,
    HALF_UP)`, desconto nulo = 0 (CC-RN-01c);
  - tudo `BigDecimal`, `decimal(15,2)`;
  - **memória de cálculo** gravada em `quote_memory` (linhas em pt, mesmo formato de `PlanQuoteTexts`), por exemplo:
    1. "Plano Faixa Teste, versão 1 (preço provisório)."
    2. "Modelo: por faixa de empresas."
    3. "Empresas em uso em 30/11/2026 10:15 (Recife): 37. Faixa calculada: 1 a 50."
    4. "Faixa contratada: 51 a 100 (escolhida pela CS Hub): R$ 180,00 por mês."
    5. "Ciclo anual: 180,00 × 12 = 2.160,00; desconto de 15%: 2.160,00 × 0,85 = 1.836,00."
  - Também ficam no vínculo, como cópia da versão: `plan_code`, `plan_name`, `version_number`, `price_status`,
    `pricing_model`, `tier_from`, `tier_to`, `annual_discount_percent`, `max_companies`, `max_users` e os módulos. A
    versão já é imutável (CC-RN-01); a cópia existe para a tela e o histórico não dependerem de junção e para
    sobreviver à exclusão lógica do plano.
  - Nenhum ajuste manual do valor nesta entrega (P-VP-03). Preço negociado = plano privado no catálogo.
- **VP-RN-06 Início e observação.**
  - `startsOn` (data, obrigatória, padrão hoje em Recife) é o **início comercial**: desde quando o escritório paga
    este valor. Na Entrega 2 vira a âncora do período (CC-RN-15).
  - Primeiro vínculo: de `hoje − 365 dias` até `hoje + 60 dias` (registrar contrato que já existia; contrato que começa
    no mês que vem). Troca: de `max(hoje, startsOn do atual)` até `hoje + 60 dias`. Fora disso: 400
    `error.platform.plan.assignment.start.invalid` (+`minDate`, `maxDate`).
  - **Plano, limites e tela valem na hora em que o vínculo é gravado** (`recorded_at`), seja qual for o `startsOn`
    (P-VP-05). Assim não há agendador nesta entrega.
  - `note` (até 500, opcional): observação interna da plataforma ("negociado pelo comercial em 28/11"). **Não aparece
    para o escritório.** Não pode ter CNPJ nem dado de empresa cliente (texto de ajuda no campo).
  - `reason` (até 500): obrigatório na troca e no encerramento (400 `error.platform.reason.required`, code que já existe).
- **VP-RN-07 Troca de plano (upgrade, downgrade, faixa, ciclo, versão).** Gravar um vínculo com outro já atual é troca:
  - o atual recebe `ended_at = agora`, `ends_on = startsOn do novo − 1 dia` e `end_reason = REPLACED`. Se o atual
    ainda não tinha começado (`ends_on < starts_on`), a tela mostra "Substituído antes de começar";
  - o novo recebe `kind` e `direction`, só informativos:

    | `kind` | Quando |
    |---|---|
    | `INITIAL` | Não havia vínculo atual |
    | `PLAN_CHANGE` | Outro plano |
    | `VERSION_MIGRATION` | Mesmo plano, versão publicada mais nova (a "migração explícita" da P-CC-16, feita escritório a escritório) |
    | `TIER_CHANGE` | Mesmo plano e versão, outra faixa |
    | `CYCLE_CHANGE` | Mesmo plano, versão e faixa, outro ciclo |

    `direction` = `UP`, `DOWN` ou `LATERAL`, comparando o `monthly_amount` novo com o atual (igual = `LATERAL`;
    `INITIAL` não tem direção);
  - mesma versão, faixa e ciclo do atual: 409 `error.platform.plan.assignment.unchanged` (não cria histórico vazio);
  - concorrência: o corpo manda `expectedCurrentAssignmentId` (o id do atual que a tela mostrou, ou nulo se não havia).
    Diferente do atual lido com a trava: 409 `error.platform.plan.assignment.stale` (+`currentAssignmentId`). Dois
    admins trocando o mesmo escritório ao mesmo tempo: o segundo recebe esse 409, nunca dois vínculos atuais;
  - downgrade acima do limite: VP-RN-10.
- **VP-RN-08 Encerrar o vínculo e efeito das outras ações.**
  - `POST /platform/firms/{id}/plan/end {reason}`: o atual recebe `ended_at = agora`, `ends_on = hoje`, `end_reason =
    ENDED`. O escritório volta a "sem plano" (continua ACTIVE, sem limite, como o legado). Sem vínculo atual: 409
    `error.platform.plan.assignment.none`.
  - Ações de acesso que já existem (`FirmAccessActions`), na mesma transação:

    | Ação | Efeito no vínculo |
    |---|---|
    | `release` sem `plan` | Mantém o atual (renovar o `accessUntil` não mexe no plano) |
    | `release` com `plan` | Vincula ou troca (VP-RN-02, 07) e fecha os pedidos abertos (já existe) |
    | `suspend`, `reactivate`, `mark-reviewed`, `extend-trial` | Não mexe |
    | `convert-to-trial` | Encerra com `end_reason = CONVERTED_TO_TRIAL` (no teste valem os limites do teste) |
    | `cancel` | Encerra com `end_reason = CANCELED` |

### 4.2 Limites

- **VP-RN-09 Qual limite vale.** Decidido a cada conferência, depois de travar o escritório (como já é hoje):

  | Escritório | Limite de empresas e usuários | Origem (`limitSource`) |
  |---|---|---|
  | Isento | Nenhum | — |
  | TRIAL | `TAXIFY_TRIAL_MAX_COMPANIES` / `_USERS` (5 e 2, sem mudança) | `TRIAL` |
  | ACTIVE ou PAST_DUE **com** vínculo atual | `max_companies` / `max_users` do vínculo (nulo = ilimitado) | `PLAN` |
  | ACTIVE ou PAST_DUE **sem** vínculo (legado, liberado antes desta entrega) | Nenhum (como hoje) | — |
  | BLOCKED, SUSPENDED, CANCELED | Não se aplica: a escrita já é recusada (F1-RN-08) | — |

  - Contagem: a da F1-RN-10a, sem mudança.
  - Pontos de conferência: os que já existem e nenhum novo: `POST /companies` e o `PUT` que reativa
    (`validation/CompanyValidation.java:63`, `:84`), `POST /users` (`validation/UserValidation.java:86`) e a importação
    da Acessórias (`AcessoriasImportService.java:177`, `:196`, que pula a empresa e conta em `skippedByLimit`).
  - Concorrência: igual à de hoje (`PlanLimitService.hasSlot`): trava o escritório, relê a situação **e o vínculo
    atual** sob a trava, conta com trava. Troca de plano também trava o escritório, então as duas se serializam.
  - **Chave `TAXIFY_PLAN_LIMITS_ENFORCED`** (padrão `false`): só vale para `limitSource = PLAN`. Desligada, o cadastro
    passa e o log registra `plan.limit.would.block firm={id} kind={…} limit={n} inUse={n}`; a tela já mostra o aviso
    de limite (VP-RN-10). Ligada, recusa com o 409. O limite do teste não depende dessa chave.
  - Resposta ao estouro (com a chave ligada): o mesmo 409 de hoje, `error.plan.limit.companies` ou
    `error.plan.limit.users`, com os campos extras de hoje (`kind`, `limit`, `inUse`, `planName` = nome atual do plano)
    **mais** `limitSource: "PLAN"` (o do teste passa a mandar `limitSource: "TRIAL"`). O texto muda pela origem:
    - `TRIAL` (sem mudança): "O teste grátis permite {limite} empresas e o escritório já tem {emUso}. Fale com a CS Hub
      para contratar.";
    - `PLAN` (novo): "O plano {plano} permite {limite} empresas e o escritório tem {emUso} em uso. Inative as que não usa
      ou peça a troca de plano em Assinatura." (usuários: "… permite {limite} usuários … Exclua os que não usa ou peça a
      troca de plano em Assinatura.").
    - Mantém o mesmo `code` para o front e os clientes da API não quebrarem; a diferença vai no `limitSource`.
- **VP-RN-10 Escritório que já passa do limite** (no vínculo, no downgrade ou na troca de versão). **Nunca apaga, nunca
  inativa, nunca bloqueia leitura nem rotina.** Só os **novos** cadastros ficam recusados enquanto `emUso >= limite`:
  - na hora de gravar, se `companiesInUse > max_companies` ou `usersInUse > max_users`, a API responde 409
    `error.platform.plan.assignment.over.limit` (+`companiesInUse`, `maxCompanies`, `usersInUse`, `maxUsers`) **a menos
    que** o corpo traga `acknowledgeOverLimit: true`. O console mostra: "O escritório tem 34 empresas em uso e o plano
    permite 30. Nada será apagado; novos cadastros ficam bloqueados até o uso ficar abaixo do limite ou o plano mudar."
    e o botão "Vincular mesmo assim" (P-VP-02);
  - igual ao limite (`emUso == limite`) não é "acima": vincula sem aviso, e o próximo cadastro é recusado;
  - o vínculo grava `over_limit_at_assignment` (sim/não) e o evento leva os números;
  - o escritório vê em `/assinatura` e nas listas de empresas e usuários: "Seu escritório tem 34 empresas em uso e o
    plano Fixo Maior permite 30. Novos cadastros ficam bloqueados até ficar abaixo do limite." (com a chave desligada:
    "… a partir de quando a CS Hub ativar os limites, novos cadastros ficam bloqueados …");
  - sair do limite é com o próprio escritório: inativar empresa (não ocupa vaga) ou excluir usuário. Reativar empresa
    passa pela mesma conferência.
- **VP-RN-11 Usuário admin.** O ADMIN conta como usuário (F1-RN-10a). O limite nunca impede login, troca de perfil nem
  edição de usuário que já existe; só a criação.

### 4.3 Módulos

- **VP-RN-12 Módulos do plano são só vitrine nesta entrega.** O vínculo guarda os módulos da versão e a tela mostra
  "Incluído no seu plano", mas **nenhum módulo liga ou desliga funcionalidade**. Por quê:
  - quem liga captura e auditoria hoje é o `PlanServiceEnum` **por empresa**, pelo Plano de honorário
    (`enumerated/PlanServiceEnum.java`). Fazer o plano do escritório mandar nisso é mudar quem decide, e isso é a fase 3b
    da spec SaaS, com spec própria;
  - desligar captura por engano perde dado: a SEFAZ só devolve 90 dias (NFeDistribuicaoDFe). Um vínculo errado no
    console pararia a captura de SIEG ou SEFAZ de uma carteira inteira, e a perda pode não ter volta;
  - os preços ainda são provisórios, e os escritórios legados usam módulos que o plano escolhido talvez não tenha;
  - o bloqueio por módulo precisa de período de paralelo (mostrar "fora do plano" antes de bloquear), que é trabalho
    próprio.
  - Recomendação para a fase 3b: primeiro um aviso no console "usa módulo fora do plano" (contagem por escritório),
    depois o bloqueio, desligado por chave.

### 4.4 Escritório sem plano, tela e console

- **VP-RN-13 Escritório ACTIVE sem vínculo** (legado, migrado, liberado antes desta entrega): **continua como hoje**,
  sem limite e sem mudança de acesso. `/assinatura` mostra "Liberado pela CS Hub" (P-CC-14). O console ganha o filtro
  "Sem plano" para a CS Hub vincular um a um (P-VP-06). Nenhuma migration cria vínculo automático.
- **VP-RN-14 Faixa divergente.** Para vínculo `TIERED_BY_COMPANIES`, a leitura (tela e console) recalcula a faixa pela
  contagem atual. Se a faixa calculada for **maior** que a contratada, devolve `tierMismatch` com a faixa e o valor
  mensal calculados ("Seu uso agora está na faixa 51 a 100. A CS Hub vai ajustar o valor."). Faixa calculada menor que a
  contratada (escolhida acima) não é divergência. Nada muda sozinho (VP-RN-04).
- **VP-RN-15 Tela `/assinatura` do escritório.** Bloco **"Seu plano"** acima da vitrine, quando há vínculo atual:
  - nome atual do plano, versão, selo "Preço provisório" se `PROVISIONAL`, ciclo ("Mensal" / "Anual"), início;
  - faixa contratada (se houver), valor do ciclo e, no anual, o equivalente mensal só como texto (`cycle_amount / 12`,
    HALF_UP, 2 casas, rótulo "equivale a");
  - limites e uso ("12 de 30 empresas", "3 de 5 usuários"; nulo = "ilimitado"), aviso de acima do limite (VP-RN-10) e
    de faixa divergente (VP-RN-14);
  - módulos incluídos (rótulos do enum), com a nota "Fronteira PE, Reforma, Pendências e Certidões estão em todos os
    planos" (catálogo decidido pelo Tony em 2026-11-29);
  - memória de cálculo expansível;
  - **ADMIN** vê o valor e a memória; **demais perfis** veem plano, ciclo, faixa, limites, uso e módulos, sem valor nem
    memória (os campos chegam nulos da API, não só escondidos; P-VP-07). Ninguém do escritório altera nada aqui;
  - o card do plano atual na vitrine ganha o selo "Seu plano", e o botão do ADMIN vira "Solicitar troca de plano"
    (mesmo `POST /billing-taxify/contact-request` da CC-RN-04, que já aceita ACTIVE);
  - sem cobrança: nada de "Pagar", fatura ou próximo vencimento. Texto fixo: "A cobrança é feita pela CS Hub. Dúvidas
    sobre valores: fale com a CS Hub."
- **VP-RN-16 Console, Escritórios → Gerenciar.** Seção nova "Plano":
  - sem vínculo: "Sem plano" e o botão "Vincular plano" (desabilitado com o motivo se VP-RN-02 não permitir);
  - com vínculo: o resumo da VP-RN-15 (com valor, memória e observação), e os botões "Trocar plano" e "Encerrar vínculo";
  - formulário: plano (lista de `/platform/plans/preview?firmId=`, só os vinculáveis), versão vigente (só leitura), faixa
    (calculada pré-selecionada; só faixas iguais ou acima), ciclo (anual só se a versão tiver), início, observação e, na
    troca, motivo. A cada mudança chama a cotação (`POST …/plan/quote`) e mostra valor, memória, `kind`, `direction` e o
    aviso de acima do limite antes de confirmar;
  - histórico: tabela dos vínculos (mais novo primeiro) com plano e versão do snapshot, ciclo, faixa, valor, início,
    fim, `kind`/`direction`, motivo de fim, quem e quando;
  - "Liberar" no Gerenciar ganha o bloco opcional "Vincular plano agora" (mesmos campos);
  - lista de Escritórios: coluna "Plano" ("Fixo Teste · Mensal", "Sem plano", "Acima do limite") e filtro `plan`
    (`NONE`, `ANY`, ou um `planId`).
- **VP-RN-17 Liberar a partir de um pedido de contratação.** Em "Pedidos de contratação", o botão "Liberar com este
  plano" abre o Gerenciar do escritório com o formulário preenchido: plano e ciclo do pedido, versão = a **publicada
  vigente** (se o pedido foi feito numa versão anterior, aviso "O pedido foi feito na versão 1; a vigente é a versão
  2" e o valor cotado no pedido ao lado, para comparar) e `contactRequestId`. Plano do pedido que não está mais
  vinculável (inativo, privado retirado): o formulário abre sem plano e com o aviso. Ao gravar, o pedido vira `HANDLED`
  com a nota "Plano vinculado" (pela liberação, como já é hoje; por `PUT …/plan` num escritório já ACTIVE, também).
  `contactRequestId` de outro escritório: 400 `error.platform.plan.assignment.request.invalid`.

### 4.5 Trilha, logs e duas instâncias

- **VP-RN-18 Trilha.** Cada vínculo, troca e encerramento grava em `firm_subscription_events` (tipos novos
  `PLAN_ASSIGNED`, `PLAN_CHANGED`, `PLAN_ENDED`) com `before_json` e `after_json` do vínculo (plano, versão, ciclo,
  faixa, valor do ciclo, limites, `kind`, `direction`, `overLimit`, uso contado), `reason`, `actor` (login) e data e
  hora. É dado do escritório como cliente da CS Hub (CC-RN-22): não precisa de exceção à F1-RN-15. O histórico do
  console vem da própria `firm_plan_assignments`; os eventos aparecem na trilha do escritório que já existe
  (`GET /platform/firms/{id}/events`).
- **VP-RN-19 Duas instâncias.** Nenhum agendador nesta entrega. Toda escrita roda numa transação que começa com
  `firmRepository.lock(firmId)` e `findForUpdate` da `firm_subscription` (padrão de `PlatformFirmService.apply`), lê o
  vínculo atual sob a trava e confere `expectedCurrentAssignmentId`. O índice único em `current_firm_id` é a última
  defesa: violação vira o 409 `error.platform.plan.assignment.stale`. Espera da trava acima de 5 s: 409
  `error.plan.limit.busy` (code que já existe).

---

## 5. Contrato da API

Base `/taxify-service/api/v1`. Erro no formato único `{timestamp, status, code, message, details}`, campos extras no
topo. Criação responde 200 (convenção do projeto). Datas `yyyy-MM-dd`; data e hora em ISO com o fuso de Recife
(como `PlatformPlanMapper.recife`). Rotas `/platform/**` são `@PlatformAdminOnly` (o ADMIN de escritório comum recebe **403**, como em todas as rotas do console hoje, `security/PlatformAdminOnly.java:11-13`;
a rota não é recurso de tenant e o 403 não revela nada de outro escritório). Escritório inexistente ou excluído: 404 com o code que o console já usa.

### Objeto `Assignment`

`{id, planId, planCode, planName (snapshot), currentPlanName, versionId, versionNumber, priceStatus, pricingModel, cycle
(MONTHLY|ANNUAL), startsOn, endsOn, recordedAt, endedAt, endReason (REPLACED|ENDED|CONVERTED_TO_TRIAL|CANCELED|null),
kind, direction, tier: {from, to} | null, tierChosen, calculatedTier: {from, to} | null, monthlyAmount, annualGross,
annualDiscountPercent, cycleAmount, limits: {maxCompanies, maxUsers}, modules: [{code, label}], companiesCounted,
usersCounted, overLimitAtAssignment, memory: [string], note, reason, contactRequestId, createdBy}`

### Rotas novas e alteradas

| Método e rota | Quem | Corpo / parâmetros | Resposta |
|---|---|---|---|
| `GET /platform/firms/{id}/plan` | Plataforma | — | `{current: Assignment \| null, usage: {companiesInUse, usersInUse}, overLimit: {companies, users}, tierMismatch: {from, to, monthlyAmount} \| null, assignable: bool, notAssignableReason: code \| null, limitsEnforced: bool}` |
| `GET /platform/firms/{id}/plan/history` | Plataforma | `page` (0), `size` (20, máx. 100); ordem `recordedAt desc` | Página de `Assignment` |
| `POST /platform/firms/{id}/plan/quote` | Plataforma | `AssignmentRequest` (abaixo), sem gravar | `{quote: Assignment (sem id), warnings: {overLimit: {companiesInUse, maxCompanies, usersInUse, maxUsers} \| null, versionChanged: bool}}`. Mesmos 400/409 do `PUT`, exceto `over.limit` (vira `warnings`) |
| `PUT /platform/firms/{id}/plan` | Plataforma | `AssignmentRequest` | `{current: Assignment, previous: Assignment \| null}` |
| `POST /platform/firms/{id}/plan/end` | Plataforma | `{reason, expectedCurrentAssignmentId}` | `{ended: Assignment}` |
| `POST /platform/firms/{id}/access/release` (alterada) | Plataforma | corpo de hoje + `plan?: AssignmentRequest` | `PlatformFirmDTO` de hoje + `plan` (o `GET …/plan`). Com `plan` inválido nada é gravado (nem a liberação) |
| `GET /platform/firms` (alterada) | Plataforma | + `plan?` (`NONE`, `ANY` ou `planId`) | cada linha + `currentPlan: {planName, versionNumber, cycle, overLimit} \| null`, em **uma** consulta para a página (sem N+1) |
| `GET /platform/plans` (alterada) | Plataforma | — | `subscriptionsCount` = vínculos atuais do plano. `DELETE` continua recusando com vínculo atual (409 `error.platform.plan.in.use`) |
| `GET /billing-taxify` (alterada) | Usuário do escritório | — | + `currentPlan: null \| {planName, versionNumber, priceStatus, cycle, startsOn, tier, limits, usage, overLimit, tierMismatch, modules, cycleAmount, monthlyAmount, monthlyEquivalent, memory, limitsEnforced}`. Para não-ADMIN: `cycleAmount`, `monthlyAmount`, `monthlyEquivalent`, `memory` e `tierMismatch.monthlyAmount` nulos. `subscription` continua nulo |
| `GET /billing-taxify/plans` (alterada) | Usuário do escritório | — | Cada `PlanCard` + `current: bool` |

`AssignmentRequest = {planId, planVersionId, cycle, tierFromCompanies?, startsOn, note?, reason?, contactRequestId?,
expectedCurrentAssignmentId?, acknowledgeOverLimit (padrão false)}`

`GET /billing-taxify` opera só no escritório do usuário logado; não existe rota do escritório que receba id de vínculo.

### Codes novos (pt)

| Status | Code | Extras | Texto |
|---|---|---|---|
| 409 | `error.platform.plan.assignment.status` | `firmStatus` | "Só dá para vincular plano a escritório ativo. Libere ou reative o escritório antes." |
| 409 | `error.platform.plan.assignment.exempt` | — | "O escritório da CS Hub não tem plano." |
| 400 | `error.platform.plan.assignment.plan.unavailable` | — | "Este plano não está disponível para este escritório." |
| 409 | `error.platform.plan.assignment.version.changed` | `currentVersionId`, `currentVersionNumber` | "Uma versão nova deste plano foi publicada. Confira o valor de novo." |
| 400 | `error.platform.plan.assignment.price.missing` | — | "Esta versão está com preço a definir. Publique uma versão com preço antes de vincular." |
| 400 | `error.platform.plan.assignment.cycle.unavailable` | — | "Esta versão não tem ciclo anual." |
| 400 | `error.platform.plan.assignment.tier.invalid` | — | "Faixa inválida para esta versão." |
| 409 | `error.platform.plan.assignment.tier.below.usage` | `companiesInUse`, `calculatedTierFrom`, `calculatedTierTo` | "O escritório tem {n} empresas em uso: a faixa mínima é {de} a {até}." |
| 400 | `error.platform.plan.assignment.start.invalid` | `minDate`, `maxDate` | "Informe um início entre {minDate} e {maxDate}." |
| 409 | `error.platform.plan.assignment.over.limit` | `companiesInUse`, `maxCompanies`, `usersInUse`, `maxUsers` | "O escritório passa do limite deste plano. Confirme para vincular mesmo assim." |
| 409 | `error.platform.plan.assignment.unchanged` | — | "O escritório já está neste plano, versão, faixa e ciclo." |
| 409 | `error.platform.plan.assignment.stale` | `currentAssignmentId` | "O plano deste escritório mudou enquanto você editava. Recarregue." |
| 409 | `error.platform.plan.assignment.none` | — | "O escritório não tem plano vinculado." |
| 400 | `error.platform.plan.assignment.request.invalid` | — | "Pedido de contratação não encontrado para este escritório." |

Reaproveitados: `error.platform.reason.required` (400), `error.plan.limit.busy` (409), `error.plan.limit.companies` e
`error.plan.limit.users` (409, + `limitSource`, texto por origem na VP-RN-09).

## 6. Telas (front)

- **Console → Escritórios:** coluna e filtro "Plano"; no Gerenciar, seção "Plano" (VP-RN-16), formulário com cotação ao
  vivo (debounce 300 ms), confirmação "Vincular mesmo assim" no 409 `over.limit`, recarga no `stale`/`version.changed`,
  histórico paginado; bloco "Vincular plano agora" no diálogo de "Liberar".
- **Console → Pedidos de contratação:** botão "Liberar com este plano" (VP-RN-17).
- **`/assinatura`:** bloco "Seu plano" (VP-RN-15), selo "Seu plano" no card, botão "Solicitar troca de plano".
- **Listas de empresas e usuários:** aviso de limite também para `limitSource = PLAN`; o toast do 409 usa o `message`
  da API e, sem ele, monta a frase pela origem (`planLimitSentence` hoje só conhece o teste,
  `core/models/api-error.model.ts:74-82`). Link "Ver planos" continua.

## 7. Modelo de dados

Migrations Java em `src/main/java/db/migration/`. Próximas livres depois de `V91_15__CaptureReadFailureRootNamespace`
(conferir na hora do merge). Tabela pequena (uma linha atual por escritório mais o histórico; milhares de linhas).
Nenhuma tabela grande é alterada.

| Migration | O quê |
|---|---|
| `V91_16__FirmPlanAssignments` | Cria `firm_plan_assignments` |
| `V91_17__FirmEventTypesPlan` | Só se o tipo do evento for coluna com lista fechada no banco; se for `varchar`, só o enum `FirmEventType` (conferir) |

`firm_plan_assignments`:

| Coluna | Tipo | Nota |
|---|---|---|
| `id` | varchar(36) PK | |
| `accounting_firm_id` | varchar(36) not null | FK `accounting_firms` |
| `platform_plan_id`, `plan_version_id` | varchar(36) not null | FK; a versão é imutável |
| `plan_code` (40), `plan_name` (150), `version_number` int | snapshot | |
| `price_status`, `pricing_model`, `cycle` | varchar(30) | |
| `starts_on` date not null, `ends_on` date null | | comercial |
| `recorded_at` datetime(6) not null, `ended_at` datetime(6) null | | sistema |
| `end_reason` varchar(30) null | | REPLACED, ENDED, CONVERTED_TO_TRIAL, CANCELED |
| `kind` varchar(30) not null, `direction` varchar(10) null | | |
| `companies_counted`, `users_counted` int not null | | no momento |
| `tier_from` int null, `tier_to` int null, `tier_chosen` bit not null | | |
| `calculated_tier_from`, `calculated_tier_to` int null | | |
| `monthly_amount` decimal(15,2) not null, `annual_gross` decimal(15,2) null, `annual_discount_percent` decimal(5,2) null, `cycle_amount` decimal(15,2) not null | | |
| `max_companies`, `max_users` int null | | nulo = ilimitado |
| `modules` varchar(400) not null | | códigos do enum separados por vírgula |
| `quote_memory` TEXT not null | | linhas da memória |
| `over_limit_at_assignment` bit not null | | |
| `contact_request_id` varchar(36) null | | FK `billing_contact_requests` |
| `note` (500), `reason` (500) null | | |
| `created_by` varchar(50), auditoria padrão, `version` (otimista) | | |
| `current_firm_id` varchar(36) **gerada** | `IF(ended_at IS NULL, accounting_firm_id, NULL)` STORED | |

Índices: único `current_firm_id`; (`accounting_firm_id`, `recorded_at`); (`platform_plan_id`, `ended_at`) para o
`subscriptionsCount` e o filtro da lista; (`plan_version_id`).

Imutabilidade: o serviço só faz `insert` e o fechamento (`ended_at`, `ends_on`, `end_reason`) da linha atual; teste de
repositório confere que nenhum outro campo é atualizado.

`firm_subscriptions.platform_plan_id`: preenchido com o plano do vínculo atual (nulo sem vínculo) na mesma transação.

## 8. Variáveis de ambiente

| Variável | Padrão | Quem liga | Efeito |
|---|---|---|---|
| `TAXIFY_PLAN_LIMITS_ENFORCED` | `false` | Tony (EC2) | Liga a recusa de cadastro acima do limite do plano contratado (VP-RN-09). Desligada: só aviso e log. Não mexe no limite do teste |

## 9. Logs (só ids e contagens, nunca valor, CNPJ, nome ou observação)

`platform.firm.plan.assigned firm= assignment= plan= version= kind= direction= overLimit=`,
`platform.firm.plan.ended firm= assignment= reason=`, `plan.limit.blocked firm= kind= limit= inUse= path= source=`
(o que existe, + `source`), `plan.limit.would.block firm= kind= limit= inUse=`.

---

## 10. Critérios de aceite

| # | RN | Dado / Quando / Então |
|---|---|---|
| CA-VP-01 | 01, 03, 05 | Dado um escritório ACTIVE sem plano e a versão publicada do "Fixo Teste", quando o admin vincula mensal, então existe 1 vínculo atual com `cycleAmount = 123,45`, snapshot da versão, memória de cálculo, `kind = INITIAL`, evento `PLAN_ASSIGNED` e `firm_subscriptions.platform_plan_id` preenchido |
| CA-VP-02 | 02 | Dado um escritório TRIAL, quando o admin chama `PUT …/plan`, então 409 `assignment.status`; quando libera com `plan` no corpo, então fica ACTIVE e vinculado na mesma transação |
| CA-VP-03 | 03 | Dado que a v2 foi publicada depois de a tela carregar a v1, quando o admin grava com `planVersionId` da v1, então 409 `assignment.version.changed` com o número da v2 e nada é gravado |
| CA-VP-04 | 03 | Dado um plano privado não liberado para o escritório, quando o admin tenta vincular, então 400 `assignment.plan.unavailable` |
| CA-VP-05 | 04 | Dado 37 empresas em uso no "Faixa Teste", quando vincula sem faixa, então a faixa é 1–50; com `tierFromCompanies = 51`, então 51–100 com `tierChosen = true`; com 120 em uso e faixa 51, então 409 `assignment.tier.below.usage` |
| CA-VP-06 | 05 | Dado um vínculo na v1, quando a v2 com outro preço e limite é publicada, então o vínculo, a tela e o limite continuam os da v1 |
| CA-VP-07 | 07 | Dado um vínculo atual, quando o admin troca para outro plano com motivo, então o anterior fica com `ended_at`, `ends_on = início novo − 1` e `REPLACED`, o novo tem `kind = PLAN_CHANGE` e `direction` correta, e o histórico lista os dois |
| CA-VP-08 | 07, 19 | Dado dois admins com a mesma tela aberta, quando os dois trocam o plano ao mesmo tempo (duas instâncias), então um grava e o outro recebe 409 `assignment.stale`; existe 1 vínculo atual |
| CA-VP-09 | 09, 10 | Dado 34 empresas em uso, quando o admin vincula plano com máximo 30 sem confirmar, então 409 `assignment.over.limit` com os números; com `acknowledgeOverLimit = true`, então grava, nenhuma empresa é inativada ou apagada e as capturas continuam |
| CA-VP-10 | 09 | Dado o vínculo da CA-VP-09 e `TAXIFY_PLAN_LIMITS_ENFORCED=true`, quando o ADMIN cria uma empresa, então 409 `error.plan.limit.companies` com `limitSource = PLAN`, `limit = 30`, `inUse = 34` e o texto do plano; com a chave `false`, então a empresa é criada e o log tem `plan.limit.would.block` |
| CA-VP-11 | 09, 13 | Dado um escritório ACTIVE sem vínculo com 500 empresas, quando cria a 501ª, então passa (como hoje); dado o isento, então nunca há limite nem vínculo (409 `assignment.exempt`) |
| CA-VP-12 | 08 | Dado um vínculo, quando o admin faz `convert-to-trial`, então o vínculo é encerrado com `CONVERTED_TO_TRIAL` e valem os limites do teste; quando faz `suspend`, então o vínculo continua |
| CA-VP-13 | 12 | Dado um vínculo num plano sem `SIEG_INTEGRATION` e empresas com SIEG ligado no Plano de honorário, quando a rotina do SIEG roda, então captura como antes |
| CA-VP-14 | 15 | Dado um vínculo, quando o FISCAL abre `/assinatura`, então vê plano, ciclo, faixa, limites e uso, e a API devolve `cycleAmount`, `monthlyAmount` e `memory` nulos; quando o ADMIN abre, então vê valor e memória |
| CA-VP-15 | 17 | Dado um pedido de contratação aberto do "Fixo Teste" anual feito na v1 e a v2 vigente, quando o admin clica em "Liberar com este plano", então o formulário vem com o plano, o ciclo anual, a v2 e o aviso da versão; ao gravar, o pedido vira `HANDLED` |
| CA-VP-16 | 14 | Dado um vínculo 1–50 e o uso subindo para 51, quando o ADMIN abre `/assinatura`, então vê o aviso de faixa divergente e o valor continua o do vínculo |
| CA-VP-17 | todos | Dado um usuário do escritório A, quando chama qualquer `/platform/firms/{B}/plan`, então 403 (`@PlatformAdminOnly`, sem nenhum dado no corpo); e `GET /billing-taxify` só traz o vínculo do próprio escritório |
| CA-VP-18 | 18, logs | Depois do fluxo completo, a trilha do escritório tem os eventos com antes, depois, autor e motivo, e nenhuma linha de log tem valor, CNPJ, nome do escritório ou observação |

## 11. Casos de teste (dados fictícios)

Escritório "Contábil Exemplo Ltda", CNPJ fictício 11.222.333/0001-81, ADMIN `admin@exemplo.test`, admin da
plataforma `plataforma@exemplo.test`. Planos só de teste:
- "Fixo Teste" (`FIXED`): R$ 123,45/mês, máx. 10 empresas e 2 usuários, anual com 10%.
- "Fixo Maior" (`FIXED`): R$ 234,56/mês, máx. 30 empresas e 5 usuários, anual com 10%.
- "Faixa Teste" (`TIERED_BY_COMPANIES`): 1–50 R$ 100,00; 51–100 R$ 180,00; 101–200 R$ 300,00; máx. 200 empresas e 10
  usuários; anual com 15%.

| # | Cenário | Esperado | RN |
|---|---|---|---|
| CT-VP-01 | "Fixo Teste" mensal / anual | 123,45 / 123,45 × 12 = 1.481,40 × 0,90 = 1.333,26 | 05 |
| CT-VP-02 | "Fixo Maior" anual | 234,56 × 12 = 2.814,72 × 0,90 = 2.533,248 → 2.533,25 (HALF_UP); equivalente mensal 2.533,25 / 12 = 211,104… → 211,10 | 05, 15 |
| CT-VP-03 | "Faixa Teste", 37 empresas, mensal, sem faixa | Faixa 1–50, R$ 100,00 | 04, 05 |
| CT-VP-04 | Mesmo, faixa escolhida 51, anual | 180,00 × 12 = 2.160,00 × 0,85 = 1.836,00; `tierChosen = true`; memória com as duas faixas | 04, 05 |
| CT-VP-05 | Bordas: 0, 50, 51, 100, 101 empresas | 0 → 1–50; 50 → 1–50; 51 → 51–100; 100 → 51–100; 101 → 101–200 | 04 |
| CT-VP-06 | 120 empresas, faixa escolhida 51 | 409 `tier.below.usage`, `calculatedTierFrom = 101` | 04 |
| CT-VP-07 | `FIXED` com `tierFromCompanies = 1` / faixa 60 (não existe) no "Faixa Teste" | 400 `tier.invalid` nos dois | 04 |
| CT-VP-08 | Versão `TO_DEFINE` / anual em versão sem anual | 400 `price.missing` / 400 `cycle.unavailable` | 03 |
| CT-VP-09 | Início: hoje 2026-11-30; primeiro vínculo em 2025-11-30, 2025-11-29, 2027-01-29, 2027-01-30 | ok, 400, ok, 400 (com `minDate`/`maxDate`) | 06 |
| CT-VP-10 | Fuso: gravar em 2026-11-30 23:30 de Recife (2026-12-01 02:30 UTC) sem `startsOn` explícito na tela | Padrão do formulário e "hoje" do backend = 2026-11-30; `maxDate = 2027-01-29` | 06 |
| CT-VP-11 | Troca com início futuro 2026-12-15, vínculo atual desde 2026-11-01 | Atual `ends_on = 2026-12-14`; limites do novo valem já | 06, 07 |
| CT-VP-12 | Troca de um vínculo que começaria em 2026-12-20 por outro com início 2026-12-20 | Anterior `ends_on = 2026-12-19` (< início): "Substituído antes de começar" | 07 |
| CT-VP-13 | "Fixo Teste" → "Fixo Maior" / volta / "Faixa Teste" v1 → v2 / 1–50 → 51–100 / mensal → anual | `PLAN_CHANGE UP` / `PLAN_CHANGE DOWN` / `VERSION_MIGRATION` / `TIER_CHANGE UP` / `CYCLE_CHANGE LATERAL` (o mensal da faixa é o mesmo) | 07 |
| CT-VP-14 | Gravar igual ao atual | 409 `unchanged`; nenhuma linha nova | 07 |
| CT-VP-15 | Troca sem motivo / encerrar sem motivo | 400 `error.platform.reason.required` | 06, 08 |
| CT-VP-16 | Duas instâncias: dois `PUT` simultâneos com o mesmo `expectedCurrentAssignmentId` | 1 grava; o outro 409 `stale`; índice único intacto | 07, 19 |
| CT-VP-17 | Duas instâncias: troca para "Fixo Teste" (máx. 10, 9 em uso) e `POST /companies` ao mesmo tempo, chave ligada | Serializados pela trava: se a troca vem antes, a empresa entra (9 < 10 → 10); a seguinte recusa. Nunca 11 | 09, 19 |
| CT-VP-18 | 34 empresas, downgrade para "Fixo Maior" com confirmação, chave ligada; inativa 5 (29); cria 1 (30); cria outra | Grava com `overLimitAtAssignment = true`; criar com 34 → 409; com 29 → ok (30); com 30 → 409 | 10 |
| CT-VP-19 | "Fixo Teste" com 3 usuários (máx. 2), chave ligada | `POST /users` 409 `error.plan.limit.users` `limitSource = PLAN`; login e edição dos 3 continuam | 10, 11 |
| CT-VP-20 | Igual ao limite: 10 empresas no "Fixo Teste" | Vincula sem aviso de acima do limite; próxima criação 409 | 10 |
| CT-VP-21 | Importação da Acessórias com 15 empresas num plano máx. 10, 8 em uso, chave ligada | 2 criadas, 13 em `skippedByLimit` | 09 |
| CT-VP-22 | TRIAL com 5 empresas e a chave desligada | Limite do teste vale como hoje (`limitSource = TRIAL`) | 09 |
| CT-VP-23 | `release` sem `plan` num escritório com vínculo / `cancel` / `reactivate` | Mantém / encerra `CANCELED` / continua sem vínculo depois do cancel (reativar não recria) | 08 |
| CT-VP-24 | `release` com `plan` inválido (versão trocada) | 409; o escritório continua na situação anterior (nada gravado) | 02, 03 |
| CT-VP-25 | Plano privado: vínculo feito; depois o escritório sai da lista do privado e o plano é desativado | Vínculo continua; nova troca para ele → 400 `plan.unavailable` | 03, 05 |
| CT-VP-26 | Isolamento: ADMIN de A chama `/platform/firms/{A}/plan` e `/platform/firms/{B}/plan` | 403 nos dois, corpo sem dado de vínculo (não é plataforma); `GET /billing-taxify` de A nunca traz o vínculo de B | 5 |
| CT-VP-27 | Escritório bloqueado (BLOCKED/`ACCESS_EXPIRED`) com vínculo abre `/assinatura` | Vê "Seu plano" e a faixa de somente leitura | 15 |
| CT-VP-28 | Lista de escritórios com 300 escritórios, página de 20, filtro `plan=NONE` | 1 consulta de vínculos para a página (sem N+1); só os sem plano | 16 |
| CT-VP-29 | `DELETE /platform/plans/{id}` com 1 vínculo atual | 409 `in.use`, `subscriptionsCount = 1` | 5 |
| CT-VP-30 | Log e trilha depois de CT-VP-01 a 18 | Log sem valor, CNPJ, nome, observação; eventos com antes e depois | 18 |

## 12. Tarefas por agente

O contrato da seção 5 está fechado: backend e front podem rodar em paralelo.

| # | Tarefa | Tamanho | Depende |
|---|---|---|---|
| B-VP-01 | Migration `firm_plan_assignments` (coluna gerada e índices), entidade, repositório (atual por escritório, histórico paginado, atuais por lista de escritórios e por plano), tipos `PLAN_ASSIGNED/CHANGED/ENDED` em `FirmEventType` | P | — |
| B-VP-02 | `PlanAssignmentCalculator` puro: faixa calculada e escolhida, cotação por faixa (estende o cálculo do `PlanQuote` para uma faixa dada), `cycleAmount`, memória em pt, `kind`/`direction`, validações de início; testes unitários com CT-VP-01 a 09, 13 | M | — |
| B-VP-03 | `PlatformFirmPlanService`: `GET`, histórico, `quote`, `PUT`, `end`, com trava, `expectedCurrentAssignmentId`, `over.limit`/`acknowledge`, pedido de contratação, `platform_plan_id`, trilha e logs; `release` com `plan` e o efeito de `convert-to-trial`/`cancel` (VP-RN-08); `subscriptionsCount` | M | B-VP-01, 02 |
| B-VP-04 | `PlanLimitService`: origem do limite (TRIAL/PLAN), leitura do vínculo sob a trava, chave `TAXIFY_PLAN_LIMITS_ENFORCED`, `limitSource` no 409, textos novos em `errors_pt/en.properties`, `FirmAccessLimitsDTO` com máximos nulos (ilimitado) e `limitSource` | M | B-VP-01 |
| B-VP-05 | `GET /billing-taxify` com `currentPlan` (valor nulo para não-ADMIN), `tierMismatch`, `current` no `PlanCard`; `GET /platform/firms` com `currentPlan` e filtro `plan` sem N+1 | P | B-VP-03 |
| F-VP-01 | Console, Gerenciar: seção "Plano", formulário com cotação ao vivo, confirmação de acima do limite, recarga no `stale`/`version.changed`, histórico, encerrar; bloco no diálogo de "Liberar" | M | contrato |
| F-VP-02 | Console: coluna e filtro "Plano" na lista; "Liberar com este plano" em Pedidos de contratação | P | F-VP-01 |
| F-VP-03 | `/assinatura`: bloco "Seu plano" (ADMIN × demais perfis), selo no card, "Solicitar troca de plano", avisos de limite e de faixa | M | contrato |
| F-VP-04 | Aviso e toast de limite por origem (`limitSource`), listas de empresas e usuários com máximo nulo | P | contrato |
| Q-VP-01 | CT-VP-01 a 30 e CA-VP-01 a 18, com foco em concorrência (CT-VP-16/17), chave ligada e desligada, isolamento e logs | M | B-VP-01..05, F-VP-01..04 |

Ordem do backend: B-VP-01 → (B-VP-02 ∥ B-VP-04) → B-VP-03 → B-VP-05.

## 13. Riscos, pré-requisitos e fora do escopo

- **Limite pegando cliente de surpresa:** nasce desligado; antes de ligar, a CS Hub confere a coluna "Acima do limite"
  do console e avisa os escritórios. Pré-requisito de ligar: Tony.
- **Vínculo errado no console** (plano ou faixa trocados): não cobra nada e não apaga nada; corrige-se com uma troca,
  e o histórico mostra o erro e a correção.
- **Valor provisório:** o vínculo guarda o `PROVISIONAL`; quando o Tony publicar a versão `FINAL`, os escritórios só
  mudam por troca explícita (`VERSION_MIGRATION`), escritório a escritório (P-CC-16).
- **Sem pré-requisito de jurídico, SES ou infra:** nenhum e-mail novo, nenhuma chamada externa.
- **Fora do escopo (fica para a Entrega 2/3):** cobrança, fatura, `paid_through`, período e renovação; recontagem da
  faixa no início de cada período (CC-RN-01d); pró-rata; agendar troca para uma data futura (aqui os limites valem na
  hora); migração em massa de versão com aviso por e-mail (`SUBSCRIBERS_MIGRATED`, P-CC-16); bloqueio por módulo (fase
  3b); valor negociado digitado; e-mail ao escritório avisando a troca.

**O que a Entrega 2 (gateway) faz com o vínculo** (recomendação para a spec dela, não decidido aqui):
- o vínculo vira o "contrato" único, qualquer que seja a origem: o checkout cria o vínculo (`source = GATEWAY`) e a
  `billing_subscriptions` aponta para ele (`plan_assignment_id`), em vez de guardar o plano duas vezes;
- `startsOn` vira a âncora do período (CC-RN-15) e `cycle_amount` o valor da cobrança;
- a troca pelo console num escritório `GATEWAY` passa pela regra da CC-RN-23 (409 `gateway.managed`) e pela troca da
  CC-RN-19a;
- escritório com vínculo `MANUAL` que passa a pagar pelo gateway: o checkout fecha o vínculo manual (`REPLACED`).

## 14. Perguntas em aberto

**Bloqueiam:** nenhuma bloqueia o desenvolvimento. P-VP-01 e P-VP-02 devem ser confirmadas pelo Tony **antes do
primeiro vínculo real** em produção.

| # | Pergunta | Opções | Recomendação | Impacto se for diferente |
|---|---|---|---|---|
| P-VP-01 | Faixa: só a calculada pelo uso, ou a CS Hub pode escolher uma acima? | (a) só calculada; (b) calculada ou acima; (c) livre | **(b)**: respeita a CC-RN-01d (nunca abaixo do uso) e cobre o escritório que negocia uma faixa maior | (a): tirar o campo da tela e o `tierChosen`; (c): aceitar faixa abaixo do uso, perdendo receita sem aviso |
| P-VP-02 | Vincular escritório que já passa do limite? | (a) aviso e confirmação, bloqueio só de novos cadastros; (b) recusar | **(a)**: nunca apaga dado do cliente e não trava a venda; o escritório se ajusta inativando empresas | (b): a CS Hub teria de pedir ao cliente para inativar empresas antes de vender |
| P-VP-03 | Valor digitado à mão (negociado)? | (a) não, só o calculado; (b) sim, com motivo | **(a)**: mantém "o Taxify calcula" e a memória confiável; negociação vira plano privado | (b): campo `negotiatedAmount`, memória com "substitui o calculado" e conferência extra |
| P-VP-04 | Versão `PROVISIONAL` pode ser vinculada? | sim / não | **Sim**, com o selo; hoje todos os planos são provisórios | Não: nenhum vínculo até o Tony publicar `FINAL` |
| P-VP-05 | Início futuro: limites na hora ou no início? | na hora / no início | **Na hora**: sem agendador; o início é só comercial nesta entrega | No início: agendador diário com reserva entre instâncias e "plano agendado" na tela |
| P-VP-06 | Escritórios ACTIVE legados: vincular um a um ou em massa? | um a um / em massa | **Um a um**, pelo filtro "Sem plano": cada um tem a sua negociação | Em massa: rota de lote e conferência prévia de faixa e limite por escritório |
| P-VP-07 | FISCAL vê o valor do plano? | sim / não | **Não**: valor é assunto do contrato do escritório com a CS Hub; o FISCAL precisa só do limite | Sim: tirar o filtro de campos na API |
| P-VP-08 | Módulos bloqueiam funcionalidade? | agora / fase 3b | **Fase 3b** (VP-RN-12): risco de parar captura e perder a janela de 90 dias da SEFAZ | Agora: spec própria de gating, paralelo e chave |

## Decisões do Tony (2026-11-29)
- **P-VP-01:** a CS Hub pode escolher faixa ACIMA da calculada pelo uso, nunca abaixo (recomendação aceita).
- **P-VP-02:** pode vincular escritório acima do limite do plano, com confirmação explícita (recomendação aceita).
- **Trava de limites:** `TAXIFY_PLAN_LIMITS_ENFORCED=true` **junto com o deploy** desta entrega (vale só para escritórios com plano vinculado; sem vínculo segue como hoje).
- **NSU perdido (NOT_DELIVERED expirado):** só aviso "buraco não recuperado" no painel por 24 h, sem contar contra a saída do paralelo (como a spec).
