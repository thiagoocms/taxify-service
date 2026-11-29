# Contratação e cobrança do Taxify (agnóstica de gateway)

> Feature nova. Pedido do Tony (2026-11-28): "depois que expirar os 14 dias do teste grátis, o que acontece se clicar
> em contratar? Planeje como vai funcionar e deixe agnóstico para qualquer gateway de pagamento." Complemento do mesmo
> dia: "quero ver como ficam os planos no ambiente, só não deixe fazer checkout".
>
> **Substitui a seção 8 (fase 2)** de [Taxify SaaS: teste grátis, assinatura e limites](2026-11-26-taxify-saas-assinatura-do-escritorio.md).
> A fase 1 daquela spec continua valendo como está, e as RNs dela são citadas aqui pelo nome (F1-RN-xx). O comparativo
> Asaas × Iugu da seção 8 continua como material de apoio para a P-CC-02.
>
> É **regra comercial**, não fiscal. Nenhum preço, faixa, prazo de régua, multa ou juros está decidido aqui. Onde falta
> decisão, o valor é parâmetro sem padrão (o sistema recusa ligar sem ele) ou placeholder marcado "a definir".
>
> Caminhos relativos a `C:\workspace\taxify` (backend, pacote `br.com.cshub.taxify`, abreviado `…`) e
> `C:\workspace\taxify-front\src\app` (frontend).

## 0. Status e decisões

| Entrega | O que é | Situação |
|---|---|---|
| **1. Vitrine de planos** | Tela real de planos e contratação, em produção, com o checkout **desligado**: o botão final registra o interesse e avisa a CS Hub. **Catálogo dinâmico** no console (decisão do Tony de 2026-11-29): preço fixo ou por faixa de empresas, mensal e anual, plano público ou privado, versões imutáveis, trilha | **Pronta para implementar já.** Não depende de gateway, preço ou jurídico. Os valores aparecem como "a definir" ou "provisório" até o Tony decidir (P-CC-01, modelo já decidido) |
| **1b. Vínculo escritório × plano** | Console vincula e troca o plano do escritório (versão vigente, faixa, ciclo, início), valor calculado e guardado, limites do plano (desligados por chave), "Seu plano" em `/assinatura`. Sem gateway. Spec própria: [2026-11-29-vinculo-escritorio-plano.md](2026-11-29-vinculo-escritorio-plano.md) | **Pronta para implementar** |
| 2. Checkout e liberação | Porta `PaymentGateway`, adaptador FAKE, checkout hospedado, webhook idempotente, liberação imediata | Pode ser desenvolvida e testada com o FAKE. **Ligar** depende de P-CC-01 a P-CC-03, P-CC-11 |
| 3. Régua, troca, cancelamento, conciliação | Inadimplência com bloqueio e reativação, troca de plano, cancelamento, conciliação diária, estorno | Desenvolvimento com o FAKE. Ligar depende de P-CC-04 e P-CC-05 |
| 4. Adaptador do gateway real | Implementação do provedor escolhido e homologação no sandbox dele | **Bloqueada por P-CC-02** |
| 5. NFS-e da CS Hub | Emissão da nota da mensalidade | Fase própria, spec separada depois de P-CC-09 (questão fiscal da CS Hub) |

O que contradiz ou muda a spec anterior (dito de forma explícita):
- **F2-RN-04** permitia tokenização de cartão no navegador. Aqui, por pedido do Tony, **só checkout hospedado**: o
  Taxify nunca recebe número, validade, CVV nem token de cartão (CC-RN-07).
- **F2-RN-02** previa uma interface fechada para Asaas/Iugu. Aqui a porta é por **capacidades**, com adaptador FAKE e
  escolha por configuração (CC-RN-05).
- `SubscriptionSource` tem hoje `MANUAL`, `ASAAS` e `IUGU` (`enumerated/SubscriptionSource.java:6-7`). Passa a ser
  `MANUAL` ou `GATEWAY`, e o nome do provedor vai numa coluna própria (seção 9). Nenhuma linha usa `ASAAS`/`IUGU` hoje
  (só a migração da F1-RN-13 grava `MANUAL`), então a troca não tem dado a converter; a migration confere.

---

## 1. O que acontece HOJE ao fim do teste (código em master, 2026-11-28)

| Momento | Comportamento | Onde |
|---|---|---|
| D-3, D-1 e D0 | E-mail às 09:00 de Recife para os ADMIN, com "Para continuar usando o Taxify, fale com a CS Hub" e o link do Taxify. Idempotente por `firm_notifications` | `service/firmaccess/TrialNoticeScheduler.java:69` e `:91-109`; texto em `FirmMailTemplates.java:55-68` |
| Durante o teste | Faixa "Teste grátis: faltam N dias" e botão **"Contratar"**, que é só um link para o WhatsApp da CS Hub | `shared/layout/access-banner/access-banner.component.html:21-33` |
| D+1 (00:00 de Recife) | A situação vira BLOCKED/`TRIAL_EXPIRED` **na hora**, calculada a cada requisição; `blockedSince = trial_ends_on + 1` | `service/firmaccess/FirmAccessRules.java:53-63` |
| D+1, 00:10 | O agendador só grava o BLOCKED, o motivo e o evento | `FirmAccessScheduler.java:52`, `:98-117` |
| Bloqueado | Somente leitura: passam GET/HEAD/OPTIONS, os POST `@ReadOnlyOperation` e as rotas `@AllowedWhenBlocked`; o resto recebe 403 `error.firm.access.blocked` | `security/FirmAccessInterceptor.java:47-75`; toast no front em `core/interceptors/auth.interceptor.ts:62` |
| Bloqueado | Todas as rotinas automáticas param: só rodam para isento, TRIAL, ACTIVE e PAST_DUE | `service/firmaccess/FirmAccess.java:39-42` |
| Bloqueado | Faixa "Somente leitura: o teste grátis terminou desde …", dias de captura parada, aviso dos 90 dias da SEFAZ e botão **"Fale com a CS Hub"** (WhatsApp) | `access-banner.component.html:2-19`, `.ts:10-23` |
| Depois do D0 | **Nenhum e-mail.** Não há aviso de "bloqueado" | (não existe) |
| Clique em "Contratar"/"Fale com a CS Hub" | Abre `https://wa.me/551151920080` com o texto fixo "Olá! Quero conhecer o Taxify." **Não chama o backend**, não tem rota nem tela, e a CS Hub não fica sabendo qual escritório clicou | `shared/components/auth-side-panel/auth-links.ts:5-6` |
| Limite do teste | Toast "… Fale com a CS Hub para contratar." | `core/models/api-error.model.ts:81`, `features/companies/company-list/company-list.component.html:47` |
| Como sai do bloqueio | Só pelo admin da plataforma no console (`release`, `extend-trial`…), que agenda a recuperação dos meses parados (decisão 20) | `service/firmaccess/PlatformFirmService.java:189-227` (recuperação em `:221-226`) |
| Cobrança | **Não existe.** Não há `PaymentGateway`, `/billing-taxify`, `platform_plans` nem webhook. Só as colunas `gateway_customer_id`/`gateway_subscription_id` (V58) e o enum `SubscriptionSource` | `domain/firmaccess/FirmSubscription.java:78-87`, `db/migration/V58__FirmSubscriptions.java:25` |

Pontos a corrigir que a Entrega 1 resolve: o clique não identifica o escritório; a CS Hub não é avisada; a página de
planos não existe; o escritório bloqueado não recebe nenhum e-mail.

---

## 2. Problema e objetivo

O escritório que termina o teste e quer pagar não tem como: cai num WhatsApp genérico, e a CS Hub precisa descobrir
quem é, combinar o preço e liberar à mão. Quem não chama some.

| Entrega | Objetivo | Medida |
|---|---|---|
| 1 | Todo clique em "Contratar" vira um pedido identificado para a CS Hub, e o Tony vê os planos no ambiente real | Pedidos registrados × cliques (100%); tempo do pedido até a liberação manual (console) |
| 2 | Pagamento confirmado libera o escritório sem ação humana | Pagamentos confirmados que não liberaram em até 10 min = 0 |
| 3 | Inadimplência bloqueia e reativa sozinha | Divergências na conciliação diária = 0; bloqueios por engano = 0 |

## 3. Usuários e cenário

| Papel | O que faz | Frequência |
|---|---|---|
| ADMIN do escritório (teste, bloqueado, ativo) | Vê planos, contrata, paga, troca, cancela | Na conversão; depois mensal |
| FISCAL do escritório | Vê a faixa; na tela de planos vê "peça ao administrador" | Raro |
| Admin da plataforma (`@PlatformAdminOnly`) | Edita o catálogo, vê a vitrine como o cliente vê, trata pedidos, acompanha assinaturas, libera à mão | Diário no início |
| Gateway | Webhooks | A cada evento |
| Agendadores | Processa webhooks, régua, conciliação | Contínuo e diário |

**Escritório bloqueado:** `/billing-taxify/**` é sempre liberado (já decidido na F1-RN-09). Todo o resto continua em
somente leitura.

**Serviço do plano:** não entra em `PlanServiceEnum`. Aquele enum é do Plano de honorário (o escritório vendendo ao
cliente dele; seção 1 da spec anterior). A contratação é do escritório com a CS Hub e vale para todos.

## 4. Histórias

- H1. Como ADMIN em teste ou bloqueado, quero ver os planos, o que cada um inclui e as formas de pagamento, para decidir.
- H2. Como ADMIN, quero clicar em "Contratar" e a CS Hub saber que fui eu, sem precisar me apresentar no WhatsApp.
- H3. Como Tony, quero ver a vitrine em produção sem que ninguém consiga pagar ainda.
- H4. Como admin da plataforma, quero editar o catálogo e ver os pedidos de contratação.
- H5. Como ADMIN, quero pagar por Pix, boleto ou cartão numa página do gateway e ter o acesso de volta na hora.
- H6. Como ADMIN inadimplente, quero ser avisado antes do bloqueio e voltar sozinho quando pagar.
- H7. Como ADMIN, quero trocar de plano ou cancelar sem falar com ninguém.
- H8. Como admin da plataforma, quero ver assinaturas, faturas e webhooks com falha, e continuar podendo liberar à mão.

---

## 5. Regras de negócio

### 5.1 Entrega 1: vitrine de planos (sem gateway)

- **CC-RN-01 Catálogo dinâmico (decisão do Tony de 2026-11-29).** Os planos são criados e editados no console da
  plataforma, sem deploy. Tabelas na seção 9. São duas camadas:
  - **Plano** (`platform_plans`): `code` (único, imutável), `name`, `description`, `display_order`, `visibility` e
    `active`. Esses campos podem ser editados, e toda edição vai para a trilha (CC-RN-01e). A vitrine sempre mostra o
    nome e a descrição atuais.
    - `visibility = PUBLIC`: o plano aparece na vitrine de todos os escritórios.
    - `visibility = PRIVATE`: o plano só aparece para os escritórios listados em `platform_plan_firms`, por exemplo uma
      proposta feita para um escritório específico.
    - `active = false`: o plano sai da venda, e as assinaturas em curso continuam.
  - **Versão** (`platform_plan_versions`): tudo o que vai para o contrato, ou seja, preço, limites e módulos.
    - Fluxo de estados: `DRAFT` (editável, só o admin da plataforma vê), depois `PUBLISHED` (imutável e vendável),
      depois `SUPERSEDED` (substituída por uma versão publicada mais nova e imutável).
    - Cada plano tem **no máximo uma versão PUBLISHED** e uma DRAFT.
    - Mudar preço, limite ou módulo de uma versão publicada não é permitido: 409 `error.platform.plan.version.immutable`.
      Para mudar, cria-se uma versão nova (cópia da atual em DRAFT) e publica-se essa versão.
    - O número da versão é sequencial por plano (v1, v2…).
  - **O assinante fica na versão dele** (`billing_subscriptions.plan_version_id`) até a renovação ou até ser migrado
    pela plataforma. A regra de renovação é a P-CC-16; até lá, vale "mantém a versão".
  - **Nenhum seed.** O catálogo nasce vazio. Com o catálogo vazio, a vitrine mostra "Planos em definição. Fale com a
    CS Hub".
  - Excluir um plano que tem assinatura: 409 `error.platform.plan.in.use` (nesse caso, só `active = false`).
- **CC-RN-01a Limites e módulos: só o que já existe no código.** O console liga e desliga módulos e ajusta números. Ele
  **não cria regra**: a lista é um enum fechado no backend, e item novo só entra por código.

  | Item | Tipo | De onde vem no código | Conferido hoje? |
  |---|---|---|---|
  | `MAX_COMPANIES` | número (nulo = ilimitado) | Contagem de empresas em uso da F1-RN-10a (`service/firmaccess/PlanLimitService.java`) | Só no teste |
  | `MAX_USERS` | número (nulo = ilimitado) | Contagem de usuários da F1-RN-10a (mesmo serviço) | Só no teste |
  | `FISCAL_XML_IMPORT`, `SIEG_INTEGRATION`, `SEFAZ_INTEGRATION`, `SEFAZ_MANIFESTATION`, `NFSE_NATIONAL_INTEGRATION`, `INVOICE_AUDIT` | liga/desliga | `enumerated/PlanServiceEnum.java:9-22` (serviços conferidos pelas rotinas) | Por empresa, pelo Plano de honorário |

  - `REPORTS` e `MULTI_USER_ACCESS` ficam **fora** da lista, porque não são conferidos em lugar nenhum (seção 1 da
    spec SaaS, P3-08). `MAX_USERS` já cobre o multiusuário.
  - **Na Entrega 1 isso é só vitrine e contrato.** Nenhum limite ou módulo do catálogo muda o acesso de um escritório.
    A cobrança desses itens é da fase 3 da spec SaaS (3a para os limites, 3b para os módulos), que passa a ler a versão
    da assinatura.
  - Cada módulo ligado aparece no card com o rótulo em pt definido no código (ex.: "Captura SEFAZ"), e não com um texto
    livre do console.
- **CC-RN-01b Modelo de preço da versão.** `pricing_model`:
  - `FIXED`: um valor mensal `monthly_amount`.
  - `TIERED_BY_COMPANIES`: faixas em `platform_plan_version_tiers` (`from_companies`, `to_companies` com nulo = sem
    teto, `monthly_amount`).
    - O valor é o **da faixa inteira** onde cai a contagem de empresas: não é um valor por empresa.
    - Contagem 0 entra na primeira faixa.
    - As faixas começam em 1, são contíguas e não se sobrepõem. A última pode ficar aberta só se `MAX_COMPANIES` for
      nulo. Se não for, a última termina em `MAX_COMPANIES`.
    - Faixa inválida responde 400 `error.platform.plan.tiers.invalid`, com `details` indicando a faixa.
  - Valores: `decimal(15,2)`, maiores que zero, com no máximo 2 casas na entrada. Mais casas responde 400
    `error.platform.plan.price.invalid`, sem arredondar em silêncio.
  - `price_status` da versão:
    - `TO_DEFINE`: sem valores, e a vitrine mostra **"Preço a definir"**;
    - `PROVISIONAL`: com valores e o selo **"Preço provisório"**;
    - `FINAL`: com valores. É o único status vendável no checkout (Entrega 2).
  - Os valores do Tony ainda não existem. A versão publicada pode ser `TO_DEFINE` ou `PROVISIONAL` para a vitrine.
- **CC-RN-01c Periodicidade.** `MONTHLY` sempre. `ANNUAL` é opcional por versão (`annual_enabled`), com
  `annual_discount_percent` opcional (de 0 a 100, até 2 casas; nulo = 0).
  - Fórmula: `anual = round(mensal_da_faixa × 12 × (1 − desconto/100), 2, HALF_UP)`.
  - Exemplo fictício: mensal R$ 123,45 e desconto de 10%. Então 123,45 × 12 = 1.481,40; vezes 0,90 = 1.333,26.
- **CC-RN-01d O Taxify calcula, o gateway só cobra.**
  - O valor de cada cobrança é calculado no Taxify (CC-RN-01b e CC-RN-01c), a partir da versão da assinatura e da
    contagem de empresas em uso.
  - A contagem é feita no início do período, às 00:00 de Recife. No checkout, conta o momento do checkout.
  - O gateway recebe só o valor e a descrição ("Taxify – {plano} – {período}"). O plano não precisa existir no gateway.
  - Toda cotação devolve a **memória de cálculo**, com versão, modelo, empresas contadas, faixa, mensal, desconto e
    anual, para o escritório e a plataforma conferirem.
  - Mudança de faixa no meio do período não gera ajuste: o valor novo vale no próximo período (Entrega 3).
  - Cobrança por uso (notas, consultas) e cupom ficam **fora** do escopo.
- **CC-RN-01e Trilha do catálogo.** Toda ação grava em `platform_plan_events`: criar e editar plano, mudar visibilidade
  ou lista de escritórios privados, criar, editar, publicar e substituir versão, ativar e desativar.
  - Cada evento tem antes e depois em JSON, `actor` (login), `reason` (obrigatório ao publicar uma versão e ao migrar
    assinantes) e data e hora.
  - O console mostra o histórico por plano.
  - O log registra `platform.plan.changed plan={id} version={n} type={…}`, sem valores.
- **CC-RN-02 Formas de pagamento previstas.** A vitrine mostra as formas da configuração `TAXIFY_BILLING_METHODS`
  (lista de `PIX`, `BOLETO`, `CARD`), padrão vazio. Vazio mostra "Formas de pagamento a definir". Decisão em P-CC-03.
- **CC-RN-03 Quem vê a vitrine.**
  - ADMIN do escritório: em TRIAL, BLOCKED (qualquer motivo exceto `MANUAL`), PAST_DUE, ACTIVE e CANCELED. Vê os
    planos `active` com versão `PUBLISHED` que sejam `PUBLIC` ou `PRIVATE` liberados para o escritório dele, com a
    cotação para o uso atual (CC-RN-01d), "Cabe no seu uso" ou "Seu uso passa do limite deste plano" (empresas em uso
    pela regra da F1-RN-10a). Plano privado de outro escritório nunca aparece, e o id dele responde 404.
  - Outros perfis do escritório: a mesma vitrine, sem o botão; texto "Peça ao administrador do escritório para contratar".
  - Escritório SUSPENDED (`MANUAL`): vê a situação e "Fale com a CS Hub"; sem botão (contratar não tira suspensão manual).
  - Admin da plataforma: `/platform/plans/preview?firmId=` mostra a vitrine como aquele escritório veria (inclui os
    privados dele; sem `firmId`, como um escritório qualquer), com a opção de incluir versões `DRAFT`, e o selo
    "Pré-visualização". O escritório isento (CS Hub) não contrata: não vê o botão.
- **CC-RN-04 Contratação desligada: pedido de contratação.** Com `TAXIFY_BILLING_CHECKOUT_ENABLED=false` (padrão) ou
  `TAXIFY_PAYMENT_GATEWAY=NONE`, o fluxo vai até o resumo (plano, ciclo, preço ou "a definir", dados de cobrança já
  cadastrados) e o botão final **"Solicitar contratação"**:
  - não chama gateway nenhum, não pede nem recebe dado de pagamento, não cobra nada;
  - grava `billing_contact_requests` (escritório, usuário, plano e ciclo escolhidos, situação do escritório no momento),
    o evento `CONTACT_REQUESTED` na trilha do escritório e o log `billing.contact.requested firm={id} plan={id}`;
  - **um pedido aberto por escritório**: repetir com pedido aberto atualiza o plano escolhido e responde
    `alreadyOpen=true`, sem novo e-mail (chave única parcial, seção 9; corrida entre duas instâncias resolvida pela
    chave: quem perde relê a linha);
  - envia e-mail a `TAXIFY_PLATFORM_SALES_EMAIL` (vazio = sem e-mail, só console, e aviso no log no startup): assunto
    "Pedido de contratação do Taxify", corpo com o **nome do escritório**, o nome do plano, a situação e o link do
    console. Sem CNPJ, sem valor, sem e-mail ou telefone do cliente (estão no console). Em sandbox do SES, o endereço
    precisa estar na allowlist;
  - a tela confirma: "Recebemos seu pedido. A contratação online chega em breve; a CS Hub vai falar com você pelo
    e-mail ou telefone cadastrados." e mantém o link do WhatsApp.
  - O admin da plataforma marca o pedido como tratado (`HANDLED`, com nota curta) e libera o escritório pelas ações que
    já existem (F1-RN-14). Liberar o escritório fecha os pedidos abertos dele automaticamente.
- **CC-RN-05 Pontos de entrada apontam para a vitrine.** No front:
  - o "Contratar" da faixa do teste e o botão da faixa de bloqueio (exceto `MANUAL`) levam a `/assinatura` (rota
    interna, liberada no bloqueio);
  - os toasts de limite ("Fale com a CS Hub para contratar") ganham o link "Ver planos";
  - o WhatsApp continua na vitrine como segunda opção.
  - Os e-mails D3/D1/D0 trocam "fale com a CS Hub" por "veja os planos em {TAXIFY_PUBLIC_URL}/assinatura".
  - Novo e-mail **no dia seguinte ao fim do teste** (`TRIAL_EXPIRED`, ao ADMIN, 09:00 de Recife, só se o escritório
    continuar BLOCKED/`TRIAL_EXPIRED`): "O teste terminou; o escritório está em somente leitura e as capturas pararam.
    Veja os planos em …". Mesma idempotência de `firm_notifications` (tipo novo, `reference_date = trial_ends_on`).

### 5.2 Entregas 2 e 3: cobrança agnóstica de gateway

#### Porta e adaptadores

- **CC-RN-05a Porta `PaymentGateway`** (pacote `…integration.payment`). Separada de `integration/billing/BillingProvider`
  (papel diferente: Conta Azul do escritório). Métodos, todos com tipos neutros do Taxify (nenhum DTO do provedor sai
  do adaptador):

  | Método | Para quê | Capacidade |
  |---|---|---|
  | `upsertCustomer(BillingCustomerData, idemKey)` → `externalCustomerId` | Cliente = escritório | `CUSTOMER` |
  | `createHostedCheckout(CheckoutRequest, idemKey)` → `{externalCheckoutId, externalSubscriptionId?, redirectUrl, expiresAt}` | Página do gateway que cria a assinatura recorrente e cobra o 1º ciclo | `HOSTED_CHECKOUT` + `RECURRING_SUBSCRIPTION` |
  | `createOneTimeCharge(...)` | Cobrança avulsa (diferença, reativação manual) | `ONE_TIME_CHARGE` |
  | `fetchSubscription(id)`, `fetchPayment(id)` | Fonte da verdade após webhook | obrigatória |
  | `listPayments(query)` (paginado, por período e assinatura) | Conciliação | `LIST_PAYMENTS` |
  | `cancelSubscription(id, AT_PERIOD_END \| NOW)` | Cancelamento | `CANCEL` (`CANCEL_AT_PERIOD_END` opcional) |
  | `changeSubscription(id, PlanChange, idemKey)` | Troca de plano/valor | `CHANGE_PLAN` (`PRORATION` opcional) |
  | `refund(paymentId, amount, idemKey)` | Reembolso | `REFUND` (opcional) |
  | `verifyWebhook(headers, rawBody)` → `GatewayEvent{eventId, kind, objectType, objectId}` ou rejeição | Autenticação do webhook | `WEBHOOK_HMAC` ou `WEBHOOK_TOKEN` |
  | `capabilities()` | Conjunto declarado pelo adaptador | — |

  Formas: `METHOD_PIX`, `METHOD_BOLETO`, `METHOD_CARD`. `TRANSPARENT_CHECKOUT` pode ser declarada, mas o Taxify **não
  usa** (CC-RN-07).
  Estados normalizados que o adaptador devolve: pagamento `PENDING`, `CONFIRMED`, `OVERDUE`, `CANCELED`, `REFUNDED`,
  `CHARGEBACK`, `FAILED`; assinatura `PENDING`, `ACTIVE`, `PAST_DUE`, `CANCELED`. O mapa de cada provedor fica no
  adaptador, com teste. Erro do provedor vira `GatewayException(kind=TIMEOUT|REJECTED|UNAVAILABLE|AUTH)`, **sem o texto
  cru do provedor** (só o código dele, se houver, no log).
- **CC-RN-06 Escolha por configuração.** `TAXIFY_PAYMENT_GATEWAY` = `NONE` (padrão), `FAKE` ou o id de um adaptador
  real (ex.: `ASAAS`, `PAGARME`, `STRIPE`, `IUGU`, `MERCADOPAGO`, só como exemplos). Um adaptador por vez.
  - No startup, com gateway diferente de `NONE`, o sistema confere as capacidades **obrigatórias** (`CUSTOMER`,
    `HOSTED_CHECKOUT`, `RECURRING_SUBSCRIPTION`, `CANCEL`, `LIST_PAYMENTS`, uma de `WEBHOOK_*`) e as formas de
    `TAXIFY_BILLING_METHODS`. Faltou: **não sobe** (falha explícita no log, sem segredo).
  - Capacidade opcional ausente degrada de forma definida: sem `PRORATION`, troca vale no próximo ciclo; sem
    `CANCEL_AT_PERIOD_END`, o Taxify cancela já no gateway e mantém o acesso local até `paid_through`; sem `REFUND`, o
    reembolso é feito no painel do gateway e o Taxify só reflete (webhook/conciliação).
  - **FAKE**: só sobe com `TAXIFY_PAYMENT_FAKE_ALLOWED=true` (padrão `false`; nunca na EC2 de produção, item do
    checklist do devops). Guarda tudo em memória/banco local, gera uma página própria
    (`/assinatura/checkout-fake?c={id}` no front) com "Simular pagamento aprovado/recusado/boleto pendente", e emite
    webhooks assinados com HMAC (`TAXIFY_PAYMENT_FAKE_SECRET`) para o **mesmo** endpoint público, passando por todo o
    pipeline real. Simulações extras para QA (vencer, estornar, chargeback) em
    `POST /platform/billing/fake/{subscriptionId}/simulate`, que só existe com FAKE.
- **CC-RN-07 PCI: o Taxify nunca vê cartão.** Só checkout **hospedado** pelo gateway (redirecionamento). Nenhum DTO,
  log, tabela ou script do front do Taxify tem campo de número, validade, CVV ou token de cartão; o front não carrega
  SDK de pagamento. Teste-guarda: varredura dos DTOs por nomes proibidos (`card`, `cvv`, `pan`, `expiry`…). Alvo: SAQ A
  (a confirmar com o gateway escolhido).

#### Fluxo ponta a ponta

- **CC-RN-08 Dados de cobrança.** Vêm do escritório (F1-RN-02): razão social (`accounting_firms.name`), CNPJ
  (`document_number`), e-mail financeiro e telefone. Escritório migrado sem algum deles: o resumo pede, e o ADMIN
  preenche em `PUT /billing-taxify/billing-data` (mesmas validações e codes da F1-RN-02). O CNPJ só pode ser
  preenchido se estiver nulo; trocar CNPJ já preenchido é com a CS Hub (409 `error.billing.document.locked`). Só esses
  dados vão ao gateway (nunca dado de empresa cliente nem CPF do ADMIN), como suboperador citado na política (P-CC-11).
- **CC-RN-09 Início do checkout.** `POST /billing-taxify/checkout {planId, cycle}`, só ADMIN, com header
  `Idempotency-Key` (UUID gerado pelo front por intenção de compra).
  1. Pré-condições: checkout ligado (senão 409 `error.billing.checkout.disabled` com `fallback: "CONTACT_REQUEST"`);
     plano visível ao escritório com versão `PUBLISHED`, `price_status = FINAL` e o ciclo habilitado (400 `error.billing.plan.unavailable`); uso cabe no plano
     (409 `error.billing.plan.below.usage` com `companiesInUse`, `maxCompanies`, `usersInUse`, `maxUsers`); sem
     assinatura `ACTIVE`/`PAST_DUE` (409 `error.billing.subscription.exists`: use a troca de plano); escritório não
     `SUSPENDED`/`MANUAL` (409 `error.billing.firm.suspended`); dados de cobrança completos (400
     `error.billing.data.missing` com `missing: ["documentNumber", …]`).
  2. Em transação com `accounting_firms` travado (`firmRepository.lock`, mesmo padrão do `PlatformFirmService:196`):
     mesma `Idempotency-Key` devolve o mesmo checkout; checkout `OPEN` anterior com outra chave é cancelado (no
     gateway também, para não sobrar boleto duplicado); cria `billing_subscriptions` em `PENDING` com
     `plan_version_id` (versão imutável, CC-RN-01), o valor calculado e a memória de cálculo gravados (o reajuste do
     catálogo não muda assinatura em curso) e `billing_checkouts` `OPEN`.
  3. Fora da transação, chama `upsertCustomer` (reaproveita `billing_gateway_customers`) e `createHostedCheckout`,
     com idempotency key derivada do id do checkout. Falha do gateway: checkout `FAILED`, resposta 502
     `error.billing.gateway.unavailable` ("Não conseguimos abrir o pagamento agora. Tente de novo em alguns minutos.").
  4. Resposta: `{checkoutId, redirectUrl, expiresAt}`. O front redireciona. `redirectUrl` nunca vai para log.
  - A situação do escritório **não muda** no início do checkout.
- **CC-RN-10 Retorno do gateway não libera nada.** O gateway devolve o navegador para
  `{TAXIFY_PUBLIC_URL}/assinatura/retorno?checkout={id}`. A tela consulta `GET /billing-taxify/checkouts/{id}` a cada
  3 s por até 2 min e mostra "Confirmando o pagamento…". Só o webhook (CC-RN-11) ou a conciliação (CC-RN-20) liberam.
  Boleto: "Boleto gerado. O acesso volta quando o banco confirmar (pode levar até 3 dias úteis)".
- **CC-RN-11 Webhook seguro e idempotente.** `POST /webhooks/payments/{gateway}` (público, `permitAll`, fora do
  interceptor de tenant, contexto de sistema).
  1. `{gateway}` diferente do configurado: 404. Corpo acima de 64 KB: 413.
  2. `verifyWebhook` (HMAC ou token, comparação em tempo constante; aceita `..._WEBHOOK_SECRET_PREVIOUS` durante a
     rotação). Falhou: 401 `error.webhook.unauthorized`, nada gravado, log `billing.webhook.rejected gateway={g}`.
  3. Insere `payment_webhook_events` (`gateway`, `event_id` únicos) com o **hash** do corpo, o tipo e o id do objeto;
     **o corpo não é gravado**. Duplicado (inclusive chegando nas duas instâncias ao mesmo tempo): a chave única
     segura, responde 200.
  4. Responde 200 em menos de 2 s. O processamento é assíncrono.
  5. Restrição de IP no Caddy, se o provedor publicar a lista (tarefa de infra).
- **CC-RN-12 Processamento do evento.** Um worker (`fixedDelay` `TAXIFY_BILLING_WEBHOOK_POLL_MS`, padrão 15000) reserva
  eventos com `UPDATE … SET claimed_by, claimed_until WHERE status IN ('RECEIVED','RETRY') AND next_attempt_at <= now
  AND (claimed_until IS NULL OR claimed_until < now) LIMIT 20` (reserva atômica; duas instâncias nunca pegam o mesmo).
  - Para cada evento: **consulta o objeto na API** (`fetchPayment`/`fetchSubscription`) e aplica o estado lido, não o
    do payload. Isso resolve eventos fora de ordem e token vazado.
  - A aplicação roda em transação com o escritório travado e a `firm_subscription` lida com `findForUpdate` (mesmo
    padrão de `FirmAccessScheduler.java:98-117`). Aplicar o mesmo estado duas vezes não muda nada (idempotente).
  - Falha: `RETRY` com espera 1, 5, 30 e 120 min; depois `FAILED`, visível no console. A conciliação cobre.
- **CC-RN-13 Liberação imediata.** Quando a 1ª cobrança da assinatura fica `CONFIRMED`:
  - `billing_subscriptions` → `ACTIVE`, `current_period_start`, `paid_through` (CC-RN-15);
  - `firm_subscriptions` → `status = ACTIVE`, `source = GATEWAY`, `platform_plan_id`, `billing_subscription_id`,
    `paid_through`, `access_until = null`, `blocked_since`/`blocked_reason` limpos; eventos `PAYMENT_CONFIRMED` e
    `SUBSCRIPTION_ACTIVATED` com `actor = gateway` (ou `reconciliation`);
  - se o escritório estava em somente leitura: agenda a **recuperação dos meses parados** pela regra que já existe
    (decisão 20, F1-RN-10; `BlockedPeriodRecoveryService.schedule`, chamada como em `PlatformFirmService.java:221-226`),
    até `TAXIFY_UNBLOCK_RECOVERY_MONTHS`;
  - fecha os pedidos de contratação abertos e o checkout (`COMPLETED`);
  - a próxima requisição de escrita já passa (situação calculada por requisição).
  - Pagamento confirmado de checkout já `EXPIRED`/`CANCELED` **libera do mesmo jeito** (o dinheiro entrou). Dois
    pagamentos para o mesmo período: o segundo vira alerta `DUPLICATE_PAYMENT` ao admin da plataforma (reembolso
    manual), sem efeito no acesso.
  - Pagamento confirmado de escritório `SUSPENDED`/`MANUAL`: registra a fatura, **não** tira a suspensão e alerta a
    plataforma.
- **CC-RN-14 Contratar durante o teste** (proposta, P-CC-06): cobra na hora; o 1º período pago começa no dia seguinte a
  `trial_ends_on` (o escritório não perde dias de teste); a situação vira ACTIVE na confirmação, sem o limite do teste.
  Depois do teste: o período começa na data da confirmação.

#### Estados e acesso

- **CC-RN-15 Período pago.** Âncora = 1º dia do 1º período. Período `n` (1, 2, …) = de `âncora.plusMonths(n−1)` até
  `âncora.plusMonths(n) − 1 dia` (mensal; anual com `plusYears`). Sempre a partir da âncora, nunca encadeado (o dia 31
  não "escorrega"). `paid_through` = fim do último período com cobrança `CONFIRMED`; nunca recua sozinho (estorno é
  CC-RN-21). Se o gateway informar outra data de vencimento, a conciliação registra divergência (não corrige sozinha).
- **CC-RN-16 Estados da assinatura de cobrança** (`billing_subscriptions.status`):

  | Estado | Quando | Acesso do escritório (`firm_subscriptions`) |
  |---|---|---|
  | `PENDING` | Checkout aberto, 1ª cobrança não confirmada | Não muda (TRIAL ou BLOCKED/`TRIAL_EXPIRED`) |
  | `ACTIVE` | Hoje <= `paid_through` | ACTIVE |
  | `PAST_DUE` | `paid_through` < hoje <= `paid_through + C` (+ adiamento) | PAST_DUE: acesso total, faixa "pagamento em atraso" |
  | `SUSPENDED` | Hoje > `paid_through + C` (+ adiamento), com a régua ligada | BLOCKED/`NON_PAYMENT`, `blocked_since = paid_through + C + 1`: somente leitura e rotinas paradas (F1-RN-08 a 10) |
  | `CANCELED` | Cancelada (CC-RN-19) | ACTIVE até `paid_through`, depois CANCELED (somente leitura) |
  | `EXPIRED` | Checkout `PENDING` abandonado depois do prazo | Não muda |

  - É **calculado na hora** em `FirmAccessRules.evaluate` para `source = GATEWAY` (um ramo novo ao lado de
    `FirmAccessRules.java:64-71`), sem depender de agendador; o `FirmAccessScheduler` só grava a mudança e o evento,
    como já faz. Datas em `America/Recife`.
  - `C` = `TAXIFY_BILLING_GRACE_DAYS`, **sem padrão** (P-CC-04). Com a régua desligada
    (`TAXIFY_BILLING_DUNNING_ENABLED=false`), não há passagem automática para SUSPENDED: fica PAST_DUE e o admin da
    plataforma é alertado.
  - Suspensão manual (`SUSPENDED`/`MANUAL`) vence qualquer estado do gateway.
- **CC-RN-17 Régua de inadimplência.** Agendador diário (`TAXIFY_BILLING_NOTICE_CRON`, padrão `0 0 9 * * *`, Recife),
  uma execução por dia entre instâncias pela `RoutineRunReservation` (`service/routine/RoutineRunReservation.java`).
  E-mails ao ADMIN e ao e-mail financeiro, idempotentes em `firm_notifications` (tipo, `reference_date = paid_through`),
  **reservando a linha antes de enviar** (evita e-mail duplicado com duas instâncias):
  `OVERDUE_D1` (dia seguinte ao vencimento), `BLOCK_SOON` (1 dia antes do bloqueio), `BLOCKED_NON_PAYMENT` (no dia),
  `REACTIVATED` (na liberação). O aviso **antes** do vencimento fica com o gateway (ele já envia a fatura). Textos sem
  valor, CNPJ nem dado de cliente: nome do escritório, data e link `/assinatura`. Prazos de aviso e cancelamento por
  inadimplência: P-CC-04.
- **CC-RN-18 Reativação automática.** Pagamento em atraso confirmado: `paid_through` avança, o estado volta a ACTIVE,
  e, se estava BLOCKED/`NON_PAYMENT`, agenda a recuperação (como na CC-RN-13). Meta: < 10 min após a confirmação no
  gateway.
- **CC-RN-18a Adiar bloqueio.** O admin da plataforma adia o bloqueio de um escritório até uma data (`block_postponed_until`,
  no máximo `TAXIFY_BILLING_MAX_POSTPONE_DAYS`, padrão 30 dias à frente), com motivo obrigatório e evento `BLOCK_POSTPONED`.

#### Troca, cancelamento, estorno, conciliação

- **CC-RN-19 Cancelamento pelo escritório.** `POST /billing-taxify/cancel` (ADMIN, confirmação na tela): cancela no
  gateway ao fim do período (ou já, CC-RN-06), `billing_subscriptions.status = CANCELED`, `cancel_effective_on =
  paid_through`, evento `CANCEL_REQUESTED`. Acesso total até `paid_through`, depois CANCELED em somente leitura com as
  exportações que já existem (decisão 5). Recontratar depois é um checkout novo. Retenção dos dados: P-CC-10.
- **CC-RN-19a Troca de plano** (proposta, P-CC-07). `POST /billing-taxify/change-plan {planId, cycle}`:
  - upgrade: o limite novo vale na hora; o preço novo, a partir do próximo período, sem pró-rata;
  - downgrade: vale no próximo período; recusa se o uso atual passa do plano novo (409 `error.billing.plan.below.usage`);
  - troca de ciclo: no próximo período;
  - grava `scheduled_plan_id`/`scheduled_cycle` e o evento `PLAN_CHANGED`; com `PRORATION` disponível e decidido,
    aplica a regra do gateway.
- **CC-RN-20 Conciliação diária.** `TAXIFY_BILLING_RECONCILE_CRON` (padrão `0 30 6 * * *`, Recife), uma por dia pela
  `RoutineRunReservation`. Para cada assinatura não final (e `CANCELED` com `paid_through` nos últimos 40 dias):
  `fetchSubscription` + `listPayments` dos últimos 40 dias, com teto `TAXIFY_BILLING_RECONCILE_MAX_PER_MINUTE` (padrão
  60). Corrige faturas e estado (mesmo código da CC-RN-12, `actor = reconciliation`), grava `RECONCILED` quando mudou
  algo e loga `billing.reconcile.diverged firm={id} kind={…}`. Resumo do dia no console (verificadas, corrigidas,
  falhas). Também disponível sob demanda pelo admin da plataforma, por escritório.
- **CC-RN-21 Estorno e chargeback** (proposta, P-CC-08). Fatura `REFUNDED`/`CHARGEBACK` pelo webhook ou conciliação:
  alerta ao admin da plataforma (e-mail `TAXIFY_PLATFORM_SALES_EMAIL` + console), **sem bloqueio automático** e sem
  recuar `paid_through`. A plataforma decide (suspender, cobrar avulso). Reembolso é feito no painel do gateway nesta
  fase.

#### Console, LGPD, segredos, auditoria

- **CC-RN-22 Console da plataforma.** Catálogo (CRUD + preços + pré-visualização), pedidos de contratação, assinaturas
  (lista com filtro por estado e busca por nome/CNPJ do escritório, paginada no banco), detalhe do escritório com
  faturas e trilha, webhooks com falha (tipo, data, tentativas, erro normalizado; nunca o corpo), conciliação do dia.
  São dados do **escritório como cliente da CS Hub**, não de empresa cliente: não precisam de exceção à F1-RN-15.
- **CC-RN-23 Liberação manual continua.** As ações da F1-RN-14 seguem. Em escritório com `source = GATEWAY` e
  assinatura não final, `release`, `extend-trial` e `convert-to-trial` respondem 409
  `error.platform.action.gateway.managed` ("Assinatura cobrada pelo gateway: cancele a assinatura antes de liberar à
  mão"); `suspend`, `reactivate`, `cancel` e o adiamento valem. Com a assinatura cancelada, a liberação manual volta a
  `source = MANUAL`.
- **CC-RN-24 Segredos fora do código.** API key, segredo/token do webhook e URL base por variável de ambiente
  (`TAXIFY_PAYMENT_<GATEWAY>_API_KEY`, `…_WEBHOOK_SECRET`, `…_WEBHOOK_SECRET_PREVIOUS`, `…_BASE_URL`), no `.env` da
  EC2. Nunca no repositório, no banco ou no log. Sandbox e produção com credenciais diferentes.
- **CC-RN-25 LGPD e termos.** Os termos de assinatura (renovação automática, cancelamento, inadimplência, multa/juros
  se houver) e a política com o gateway como suboperador precisam existir antes de ligar o checkout (P-CC-11). O aceite
  da contratação grava versão, data e hora e IP (mesmo padrão de `terms_acceptances`, com `kind = SUBSCRIPTION`).
- **CC-RN-26 Auditoria.** Toda mudança de `billing_subscriptions`, `platform_invoices` e `firm_subscriptions` gera
  evento em `firm_subscription_events` com antes, depois e `actor` (login, `gateway`, `reconciliation`, `system`).

---

## 6. Contrato da API

Base `/taxify-service/api/v1`. Erros no formato único `{timestamp, status, code, message, details}`, campos extras no
topo. Criação responde 200 (convenção do projeto). Todas as rotas `/billing-taxify/**` são `@AllowedWhenBlocked` e
operam **só no escritório do usuário logado**; id de checkout/fatura de outro escritório responde 404.

### Entrega 1

| Método e rota | Quem | Corpo / parâmetros | Resposta |
|---|---|---|---|
| `GET /billing-taxify` | Usuário logado do escritório | — | `{firmStatus, readOnly, blockedReason, isAdmin, checkoutEnabled, methods[], subscription: null \| {id, planId, planName, cycle, amount, status, paidThrough, cancelEffectiveOn, scheduledPlanName}, openContactRequest: null \| {id, planId, cycle, createdAt}, billingData: {documentNumberMasked, billingEmail, contactPhoneMasked, missing[]}, canSubscribe}` |
| `GET /billing-taxify/plans` | Usuário logado | `companies?` (simular outra contagem, 1 a 100000; padrão = uso atual) | `{usage: {companiesInUse, usersInUse}, plans: [PlanCard]}`, por `displayOrder`, sem paginação. `PlanCard = {id, code, name, description, versionNumber, priceStatus, pricingModel, limits: {maxCompanies, maxUsers}, modules: [{code, label}], tiers: [{fromCompanies, toCompanies, monthlyAmount}] \| null, annualEnabled, annualDiscountPercent, fitsUsage, quote: {companiesCounted, tier: {from, to} \| null, monthlyAmount, annualAmount, memory: [string]} \| null}` (`quote` nulo com `TO_DEFINE`) |
| `POST /billing-taxify/contact-request` | ADMIN | `{planId?, cycle?}` | `{id, createdAt, alreadyOpen}`. Grava também `plan_version_id` e a cotação mostrada |
| `GET /platform/plans` | `@PlatformAdminOnly` | `active?`, `visibility?` | `[{id, code, name, visibility, active, privateFirmsCount, publishedVersion: {id, number, priceStatus, publishedAt} \| null, draftVersion: {id, number} \| null, subscriptionsCount}]` |
| `POST /platform/plans` | `@PlatformAdminOnly` | `{code, name, description, displayOrder, visibility}` | Plano com a v1 em DRAFT vazia |
| `PUT /platform/plans/{id}` | `@PlatformAdminOnly` | `{name, description, displayOrder, visibility, active}` (`code` imutável) | Plano |
| `PUT /platform/plans/{id}/firms` | `@PlatformAdminOnly` | `{firmIds: [uuid]}` (lista completa) | `{firmIds}`; escritório inexistente → 400 `error.platform.plan.firm.invalid` |
| `POST /platform/plans/{id}/versions` | `@PlatformAdminOnly` | — (copia a publicada em DRAFT) | Versão; 409 `error.platform.plan.draft.exists` |
| `PUT /platform/plans/{id}/versions/{versionId}` | `@PlatformAdminOnly` | `{priceStatus, pricingModel, monthlyAmount?, tiers?: [{fromCompanies, toCompanies, monthlyAmount}], annualEnabled, annualDiscountPercent?, limits: {maxCompanies?, maxUsers?}, modules: [code]}` | Versão; 409 `error.platform.plan.version.immutable` se não for DRAFT; 400 `error.platform.plan.tiers.invalid`, `error.platform.plan.price.invalid`, `error.platform.plan.module.invalid` |
| `POST /platform/plans/{id}/versions/{versionId}/publish` | `@PlatformAdminOnly` | `{reason}` | Versão PUBLISHED; a anterior vira SUPERSEDED |
| `GET /platform/plans/{id}/history` | `@PlatformAdminOnly` | `page`, `size` (20), ordem `createdAt desc` | `{type, versionNumber, actor, reason, before, after, createdAt}` |
| `GET /platform/plans/modules` | `@PlatformAdminOnly` | — | Enum fechado `[{code, label, kind: LIMIT\|MODULE}]` (CC-RN-01a) |
| `DELETE /platform/plans/{id}` | `@PlatformAdminOnly` | — | 200; 409 `error.platform.plan.in.use` |
| `GET /platform/plans/preview` | `@PlatformAdminOnly` | `firmId?`, `includeDrafts?`, `companies?` | Mesmo formato de `/billing-taxify/plans`, com `visibility` e `versionStatus` |
| `GET /platform/billing/contact-requests` | `@PlatformAdminOnly` | `status? (OPEN\|HANDLED)`, `page`, `size` (padrão 20, máx. 100), ordem `createdAt desc` | Página `{id, firmId, firmName, planName, cycle, firmStatus, requestedBy (nome do ADMIN), createdAt, status, handledBy, handledAt, note}` |
| `POST /platform/billing/contact-requests/{id}/handle` | `@PlatformAdminOnly` | `{note?}` (até 300) | Linha atualizada |

Codes novos (entrega 1), com texto pt:

| Status | Code | Texto |
|---|---|---|
| 403 | `error.billing.admin.only` | "Só o administrador do escritório pode contratar." |
| 409 | `error.billing.firm.suspended` | "O acesso do escritório está suspenso. Fale com a CS Hub." |
| 400 | `error.billing.plan.unavailable` | "Este plano não está disponível para contratação." |
| 400 | `error.platform.plan.price.invalid` | "Informe valores maiores que zero, com até 2 casas." |
| 400 | `error.platform.plan.tiers.invalid` | "As faixas precisam começar em 1, ser contínuas e não se sobrepor." |
| 400 | `error.platform.plan.module.invalid` | "Módulo ou limite desconhecido." |
| 400 | `error.platform.plan.firm.invalid` | "Escritório não encontrado." |
| 409 | `error.platform.plan.version.immutable` | "Versão publicada não muda. Crie uma nova versão." |
| 409 | `error.platform.plan.draft.exists` | "Já existe uma versão em rascunho para este plano." |
| 404 | `error.billing.plan.not.found` | "Plano não encontrado." (inclui privado de outro escritório) |
| 409 | `error.platform.plan.code.exists` | "Já existe um plano com este código." |
| 409 | `error.platform.plan.in.use` | "Este plano tem assinaturas. Retire-o da venda em vez de excluir." |

### Entregas 2 e 3

| Método e rota | Quem | Corpo | Resposta / erros |
|---|---|---|---|
| `PUT /billing-taxify/billing-data` | ADMIN | `{documentNumber?, billingEmail?, contactPhone?}` | `billingData`; codes da F1-RN-02; 409 `error.billing.document.locked` |
| `POST /billing-taxify/checkout` | ADMIN, header `Idempotency-Key` | `{planId, cycle}` | `{checkoutId, redirectUrl, expiresAt}`; 409 `error.billing.checkout.disabled` (+`fallback`), 400 `error.billing.plan.unavailable`, 409 `error.billing.plan.below.usage` (+`companiesInUse, maxCompanies, usersInUse, maxUsers`), 409 `error.billing.subscription.exists`, 409 `error.billing.firm.suspended`, 400 `error.billing.data.missing` (+`missing`), 400 `error.billing.idempotency.key.required`, 502 `error.billing.gateway.unavailable` |
| `GET /billing-taxify/checkouts/{id}` | Usuário do escritório | — | `{id, status (OPEN\|COMPLETED\|EXPIRED\|CANCELED\|FAILED), subscriptionStatus, firmStatus, readOnly}`; 404 `error.billing.checkout.not.found` |
| `GET /billing-taxify/invoices` | ADMIN | `page`, `size` (20, máx. 100), ordem `dueDate desc` | Página `{id, periodStart, periodEnd, dueDate, amount, status, method, paidAt, invoiceUrl}` |
| `POST /billing-taxify/change-plan` | ADMIN | `{planId, cycle}` | `{effectiveOn, limitsEffectiveOn, scheduledPlanName}`; mesmos 400/409 do checkout; 409 `error.billing.subscription.not.active` |
| `POST /billing-taxify/cancel` | ADMIN | `{confirm: true}` | `{cancelEffectiveOn}`; 409 `error.billing.subscription.not.active` |
| `POST /webhooks/payments/{gateway}` | Público | Corpo do provedor | 200; 401 `error.webhook.unauthorized`; 404; 413 |
| `GET /platform/billing/subscriptions` | `@PlatformAdminOnly` | `status?`, `search?`, `page`, `size`, ordem `paidThrough asc` | Página `{firmId, firmName, planName, cycle, amount, status, paidThrough, gracedUntil, postponedUntil, gateway}` |
| `GET /platform/firms/{id}/billing` | `@PlatformAdminOnly` | — | Assinatura, faturas (20 últimas), eventos de cobrança |
| `POST /platform/firms/{id}/billing/postpone-block` | `@PlatformAdminOnly` | `{until, reason}` | Linha; 400 `error.platform.billing.postpone.invalid` |
| `POST /platform/firms/{id}/billing/reconcile` | `@PlatformAdminOnly` | — | Resumo `{checked, corrected, failed}` |
| `GET /platform/billing/webhook-events` | `@PlatformAdminOnly` | `status? (FAILED\|RETRY)`, `page`, `size` | `{id, gateway, eventType, receivedAt, attempts, lastErrorKind}` |
| `POST /platform/billing/webhook-events/{id}/retry` | `@PlatformAdminOnly` | — | Linha |
| `POST /platform/billing/fake/{subscriptionId}/simulate` | `@PlatformAdminOnly`, **só com FAKE** | `{event: CONFIRM\|OVERDUE\|REFUND\|CHARGEBACK\|RENEW}` | 200 |

Textos dos codes da entrega 2/3: `checkout.disabled` "A contratação online ainda não está disponível. Solicite a
contratação e a CS Hub fala com você."; `plan.below.usage` "Seu escritório usa {companiesInUse} empresas e o plano
permite {maxCompanies}. Escolha um plano maior."; `subscription.exists` "O escritório já tem uma assinatura. Use a
troca de plano."; `data.missing` "Complete os dados de cobrança do escritório."; `gateway.unavailable` "Não
conseguimos abrir o pagamento agora. Tente de novo em alguns minutos."; `document.locked` "Para trocar o CNPJ, fale
com a CS Hub."; `checkout.not.found` "Pagamento não encontrado."; `subscription.not.active` "Não há assinatura ativa
para alterar."; `platform.action.gateway.managed` (CC-RN-23).

## 7. Telas (front)

- `/assinatura` (rota interna, liberada no bloqueio): situação atual; cards dos planos (nome, o que inclui, limites,
  preço por ciclo ou "Preço a definir"/"Preço provisório", "Cabe no seu uso"); formas de pagamento previstas; seleção
  → resumo (plano, ciclo, dados de cobrança mascarados) → botão final. Com checkout desligado: "Solicitar contratação"
  e a confirmação da CC-RN-04. Com checkout ligado: aceite dos termos de assinatura + "Ir para o pagamento".
- `/assinatura/retorno`: espera da confirmação (CC-RN-10).
- `/assinatura/checkout-fake`: só com FAKE.
- Console: "Planos do Taxify" (CRUD + pré-visualização), "Pedidos de contratação", depois "Assinaturas" e "Webhooks".
- Faixas (`access-banner`): os botões levam a `/assinatura` (CC-RN-05); PAST_DUE ganha "Pagar" (link da fatura em aberto).

## 8. Variáveis de ambiente

| Variável | Padrão | Quem liga | Efeito |
|---|---|---|---|
| `TAXIFY_BILLING_CHECKOUT_ENABLED` | `false` | Tony (EC2) | Liga o passo de pagamento. Desligado = pedido de contratação (CC-RN-04) |
| `TAXIFY_PAYMENT_GATEWAY` | `NONE` | Tony | `NONE`, `FAKE` ou o adaptador real |
| `TAXIFY_PAYMENT_FAKE_ALLOWED` | `false` | Dev/QA (nunca EC2) | Permite o FAKE |
| `TAXIFY_PAYMENT_FAKE_SECRET` | vazio | Dev/QA | HMAC dos webhooks do FAKE |
| `TAXIFY_PAYMENT_<GATEWAY>_API_KEY`, `_WEBHOOK_SECRET`, `_WEBHOOK_SECRET_PREVIOUS`, `_BASE_URL` | vazio | Devops com aprovação do Tony | Credenciais (CC-RN-24) |
| `TAXIFY_BILLING_METHODS` | vazio | Tony | Formas oferecidas (CC-RN-02) |
| `TAXIFY_PLATFORM_SALES_EMAIL` | vazio | Tony | Destino dos pedidos e alertas |
| `TAXIFY_BILLING_DUNNING_ENABLED` | `false` | Tony | Passagem automática para bloqueio por inadimplência |
| `TAXIFY_BILLING_GRACE_DAYS` | **sem padrão** (obrigatória com a régua ligada; o startup recusa) | Tony | Carência `C` (P-CC-04) |
| `TAXIFY_BILLING_MAX_POSTPONE_DAYS` | `30` | — | Teto do adiamento |
| `TAXIFY_BILLING_CHECKOUT_TTL_HOURS` | `72` | — | Validade do checkout `OPEN` no Taxify |
| `TAXIFY_BILLING_NOTICE_CRON` | `0 0 9 * * *` | — | Régua (Recife) |
| `TAXIFY_BILLING_RECONCILE_ENABLED` | `false` | Tony | Conciliação diária |
| `TAXIFY_BILLING_RECONCILE_CRON` | `0 30 6 * * *` | — | Horário (Recife) |
| `TAXIFY_BILLING_RECONCILE_MAX_PER_MINUTE` | `60` | — | Teto de chamadas ao gateway |
| `TAXIFY_BILLING_WEBHOOK_POLL_MS` | `15000` | — | Intervalo do worker |

## 9. Modelo de dados

Próximas migrations livres depois de `V90_6__CteReparseStatus` (conferir na hora; a fase 2 do NSU reservou V90_7 a
V90_11). Todas pequenas (dezenas a milhares de linhas); nenhuma mexe em tabela grande.

| Tabela | Entrega | Colunas principais | Índices |
|---|---|---|---|
| `platform_plans` | 1 | `id`, `code` (40), `name` (150), `description` (1000), `display_order`, `visibility` (PUBLIC/PRIVATE), `active`, auditoria, `deleted` | único `code`; (`active`, `display_order`) |
| `platform_plan_firms` | 1 | PK (`platform_plan_id`, `accounting_firm_id`) | (`accounting_firm_id`) |
| `platform_plan_versions` | 1 | `id`, `platform_plan_id`, `number`, `status` (DRAFT/PUBLISHED/SUPERSEDED), `price_status`, `pricing_model` (FIXED/TIERED_BY_COMPANIES), `monthly_amount decimal(15,2) null`, `annual_enabled`, `annual_discount_percent decimal(5,2) null`, `max_companies`, `max_users`, `published_at`, `published_by`, `superseded_at`, auditoria. Gerada `published_plan_id` (plano se PUBLISHED) e `draft_plan_id` (plano se DRAFT) | único (`platform_plan_id`, `number`); único `published_plan_id`; único `draft_plan_id` (garante uma de cada, também com duas instâncias) |
| `platform_plan_version_tiers` | 1 | `id`, `plan_version_id`, `from_companies`, `to_companies null`, `monthly_amount decimal(15,2)` | (`plan_version_id`, `from_companies`) único |
| `platform_plan_version_modules` | 1 | PK (`plan_version_id`, `module` varchar(40)), enum fechado da CC-RN-01a | — |
| `platform_plan_events` | 1 | `id`, `platform_plan_id`, `plan_version_id null`, `type` (PLAN_CREATED, PLAN_UPDATED, VISIBILITY_CHANGED, PRIVATE_FIRMS_CHANGED, VERSION_CREATED, VERSION_UPDATED, VERSION_PUBLISHED, VERSION_SUPERSEDED, ACTIVATED, DEACTIVATED, SUBSCRIBERS_MIGRATED), `before_json`, `after_json` (TEXT), `reason` (500), `actor`, `created_date` | (`platform_plan_id`, `created_date`) |

Imutabilidade: o serviço recusa qualquer escrita em versão que não seja DRAFT e em tiers e módulos dessa versão.
O teste de repositório confere que nenhum caminho de código faz update nelas.
| `billing_contact_requests` | 1 | `id`, `accounting_firm_id`, `user_id`, `platform_plan_id`, `plan_version_id`, `quoted_amount decimal(15,2) null`, `cycle`, `firm_status`, `status` (OPEN/HANDLED), `open_firm_id` (gerada: firm id se OPEN, senão nulo), `handled_by`, `handled_at`, `note` (300), auditoria | único `open_firm_id`; (`status`, `created_date`) |
| `firm_notifications` (+tipos) | 1 | `TRIAL_EXPIRED`; na entrega 3 `OVERDUE_D1`, `BLOCK_SOON`, `BLOCKED_NON_PAYMENT`, `REACTIVATED` | já tem o único |
| `firm_subscription_events` (+tipos) | 1-3 | `CONTACT_REQUESTED`, `CHECKOUT_STARTED`, `PAYMENT_CONFIRMED`, `SUBSCRIPTION_ACTIVATED`, `PAYMENT_OVERDUE`, `PLAN_CHANGED`, `CANCEL_REQUESTED`, `REFUNDED`, `CHARGEBACK`, `RECONCILED`, `BLOCK_POSTPONED` | — |
| `firm_subscriptions` (+colunas) | 2 | `paid_through`, `billing_subscription_id`, `block_postponed_until`; `source` passa a MANUAL/GATEWAY | — |
| `billing_gateway_customers` | 2 | `id`, `accounting_firm_id`, `gateway`, `external_customer_id` | único (`gateway`, `accounting_firm_id`) |
| `billing_subscriptions` | 2 | `id`, `accounting_firm_id`, `gateway`, `external_subscription_id`, `platform_plan_id`, `plan_version_id`, `cycle`, `amount decimal(15,2)` (calculado), `quote_memory` (TEXT), `status`, `anchor_date`, `paid_through`, `scheduled_plan_id`, `scheduled_cycle`, `cancel_effective_on`, `open_firm_id` (gerada para PENDING/ACTIVE/PAST_DUE/SUSPENDED), `version`, auditoria | único `open_firm_id`; único (`gateway`, `external_subscription_id`); (`status`, `paid_through`) |
| `billing_checkouts` | 2 | `id`, `accounting_firm_id`, `billing_subscription_id`, `gateway`, `external_checkout_id`, `idempotency_key`, `status`, `expires_at`, `created_by` | único (`accounting_firm_id`, `idempotency_key`) |
| `platform_invoices` | 2 | `id`, `accounting_firm_id`, `billing_subscription_id`, `gateway`, `external_payment_id`, `period_start`, `period_end`, `due_date`, `amount`, `status`, `method`, `paid_at`, `invoice_url`, `last_synced_at`, `nfse_status`, `nfse_number` (entrega 5) | único (`gateway`, `external_payment_id`); (`accounting_firm_id`, `due_date`) |
| `payment_webhook_events` | 2 | `id`, `gateway`, `event_id`, `event_type`, `object_type`, `object_id`, `payload_sha256`, `received_at`, `status` (RECEIVED/RETRY/PROCESSED/IGNORED/FAILED), `attempts`, `next_attempt_at`, `claimed_by`, `claimed_until`, `last_error_kind` | único (`gateway`, `event_id`); (`status`, `next_attempt_at`) |
| `terms_acceptances` (+coluna) | 2 | `kind` (SIGNUP/SUBSCRIPTION), padrão SIGNUP | — |

## 10. Logs (só ids e contagens)

`billing.contact.requested firm= plan=`, `billing.checkout.started firm= checkout=`, `billing.checkout.failed firm=
kind=`, `billing.webhook.rejected gateway=`, `billing.webhook.duplicate gateway=`, `billing.event.applied firm=
event= from= to=`, `billing.event.failed event= kind= attempt=`, `billing.firm.activated firm= actor=`,
`billing.firm.blocked firm= reason=NON_PAYMENT`, `billing.reconcile.done checked= corrected= failed=`,
`billing.reconcile.diverged firm= kind=`. Nunca: corpo do webhook, `redirectUrl`, `invoiceUrl`, CNPJ, e-mail,
telefone, valor, segredo, texto cru do provedor.

---

## 11. Critérios de aceite

| # | RN | Dado / Quando / Então |
|---|---|---|
| CA-01 | CC-RN-01, 01b, 03 | Dado um plano público com versão publicada `TO_DEFINE`, quando o ADMIN abre `/assinatura`, então vê o plano com "Preço a definir", sem número e sem `quote` |
| CA-02 | CC-RN-01, 03 | Dado um plano só com versão DRAFT, quando o ADMIN do escritório lista planos, então ele não aparece; quando o admin da plataforma abre a pré-visualização com `includeDrafts`, então aparece com o selo |
| CA-02a | CC-RN-01 | Dado a v1 publicada, quando o admin tenta mudar o preço dela, então 409 `error.platform.plan.version.immutable`; quando cria a v2, altera e publica com motivo, então a v1 vira SUPERSEDED, a vitrine mostra a v2 e o histórico tem os eventos com antes, depois, autor e motivo |
| CA-02b | CC-RN-01 | Dado um pedido de contratação gravado na v1, quando a v2 é publicada, então o pedido continua apontando para a v1 e a cotação gravada não muda |
| CA-02c | CC-RN-01, 03 | Dado um plano `PRIVATE` liberado só para o escritório A, quando o ADMIN de B lista planos, então ele não aparece, e `contact-request` com o id dele responde 404 `error.billing.plan.not.found` |
| CA-02d | CC-RN-01a | Quando o admin envia o módulo `REPORTS` ou um código inventado, então 400 `error.platform.plan.module.invalid`; e nenhum limite ou módulo do catálogo muda o acesso de um escritório na Entrega 1 |
| CA-02e | CC-RN-01b, 01c, 01d | Dado faixas 1–10 R$ 100,00, 11–50 R$ 250,00 e 51+ R$ 400,00 (fictícias), desconto anual de 10% e 37 empresas em uso, quando o ADMIN vê o plano, então a cotação é a faixa 11–50, com mensal R$ 250,00, anual R$ 2.700,00 e a memória de cálculo com os passos |
| CA-03 | CC-RN-04 | Dado `TAXIFY_BILLING_CHECKOUT_ENABLED=false` e um escritório BLOCKED/`TRIAL_EXPIRED`, quando o ADMIN conclui o fluxo, então nenhuma chamada sai para gateway, é gravado 1 pedido aberto, o evento `CONTACT_REQUESTED` e 1 e-mail à plataforma sem CNPJ nem valor |
| CA-04 | CC-RN-04 | Dado um pedido aberto, quando o ADMIN pede de novo com outro plano, então a resposta é `alreadyOpen=true`, o plano do pedido muda e nenhum e-mail novo sai |
| CA-05 | CC-RN-03, 04 | Dado um FISCAL, quando chama `POST /billing-taxify/contact-request`, então 403 `error.billing.admin.only`; dado um escritório SUSPENDED/`MANUAL`, então 409 `error.billing.firm.suspended` |
| CA-06 | CC-RN-05 | Dado um escritório em teste, quando clica em "Contratar" na faixa, então abre `/assinatura` (não o WhatsApp) |
| CA-07 | CC-RN-05 | Dado um teste que terminou ontem e o escritório continua bloqueado, quando o agendador das 09:00 roda, então sai 1 e-mail `TRIAL_EXPIRED` e nenhum na rodada seguinte |
| CA-08 | CC-RN-06 | Dado `TAXIFY_PAYMENT_GATEWAY=FAKE` sem `TAXIFY_PAYMENT_FAKE_ALLOWED=true`, quando a aplicação sobe, então falha com mensagem clara |
| CA-09 | CC-RN-07 | Quando o teste-guarda varre os DTOs e o front, então nenhum campo de cartão existe e nenhum SDK de pagamento é carregado |
| CA-10 | CC-RN-09 | Dado o mesmo `Idempotency-Key` enviado duas vezes ao mesmo tempo (duas instâncias), então existe 1 assinatura `PENDING` e 1 checkout, e as duas respostas trazem o mesmo `checkoutId` |
| CA-11 | CC-RN-10 | Dado o retorno do gateway sem webhook, quando a tela consulta o checkout, então continua `OPEN` e o escritório continua em somente leitura |
| CA-12 | CC-RN-11 | Dado um webhook com assinatura inválida, então 401 e nada gravado; dado o mesmo evento válido 3 vezes, então 3 respostas 200 e 1 aplicação |
| CA-13 | CC-RN-12 | Dado um evento "pago" cujo `fetchPayment` diz `PENDING`, quando processado, então a fatura fica `PENDING` |
| CA-14 | CC-RN-13 | Dado um escritório BLOCKED/`TRIAL_EXPIRED` desde 2026-12-10 que paga em 2027-01-05, quando o webhook é processado, então fica ACTIVE, `source = GATEWAY`, e a recuperação é agendada desde 2026-12-10 (limitada a `TAXIFY_UNBLOCK_RECOVERY_MONTHS`) |
| CA-15 | CC-RN-13 | Dado um escritório SUSPENDED/`MANUAL`, quando um pagamento é confirmado, então a fatura fica PAID, o escritório continua suspenso e a plataforma é alertada |
| CA-16 | CC-RN-15, 16 | Dado `paid_through = 2027-02-27` e `C = 10` (valor só de teste), então 2027-02-27 23:59 de Recife é ACTIVE, 2027-02-28 00:00 é PAST_DUE, 2027-03-09 é PAST_DUE e 2027-03-10 é BLOCKED/`NON_PAYMENT` com `blocked_since = 2027-03-10` |
| CA-17 | CC-RN-16 | Dado a régua desligada, quando passa da carência, então o escritório continua PAST_DUE e a plataforma é alertada |
| CA-18 | CC-RN-18 | Dado BLOCKED/`NON_PAYMENT`, quando o pagamento é confirmado, então volta a ACTIVE em menos de 10 min e a recuperação é agendada |
| CA-19 | CC-RN-19 | Dado `paid_through = 2026-12-31`, quando o ADMIN cancela em 2026-12-10, então o acesso segue até 2026-12-31 e em 2027-01-01 é CANCELED em somente leitura |
| CA-20 | CC-RN-20 | Dado um pagamento confirmado no gateway sem webhook, quando a conciliação roda, então a fatura vira PAID, o escritório é liberado e há o evento `RECONCILED` |
| CA-21 | CC-RN-23 | Dado um escritório `source = GATEWAY` ativo, quando o admin da plataforma tenta `release`, então 409 `error.platform.action.gateway.managed` |
| CA-22 | CC-RN-08, 25 | Quando o cliente é criado no gateway, então o payload tem só razão social, CNPJ, e-mail financeiro e telefone |
| CA-23 | todos | Dado um usuário do escritório A, quando pede `GET /billing-taxify/checkouts/{id}` de um checkout do escritório B, então 404 |

## 12. Casos de teste (dados fictícios)

Escritório "Contábil Exemplo Ltda", CNPJ fictício 11.222.333/0001-81, ADMIN `admin@exemplo.test`, plataforma
`vendas@exemplo.test`. Valores só de teste: plano "Faixa Teste" R$ 123,45 mensal, `maxCompanies = 10`.

| # | Cenário | Esperado | RN |
|---|---|---|---|
| CT-01 | Catálogo vazio | Vitrine "Planos em definição. Fale com a CS Hub"; botão de pedido sem plano | CC-RN-01, 04 |
| CT-02 | `FIXED` `PROVISIONAL` R$ 123,45, anual com 10% | Card "R$ 123,45 / mês" e "R$ 1.333,26 / ano" (123,45 × 12 = 1.481,40 × 0,90), com selo "Preço provisório"; checkout recusa (exige `FINAL`) | CC-RN-01b, 01c, 09 |
| CT-03 | Admin grava preço 123,456 | 400 `error.platform.plan.price.invalid` | CC-RN-01b |
| CT-03a | Faixas 1–10, 12–50 (buraco) / 1–10, 10–50 (sobreposição) / começa em 2 / última aberta com `maxCompanies = 50` | 400 `error.platform.plan.tiers.invalid` com a faixa em `details` | CC-RN-01b |
| CT-03b | Bordas da faixa (tiers da CA-02e): 10, 11, 50, 51 e 0 empresas | 10 → R$ 100,00; 11 → R$ 250,00; 50 → R$ 250,00; 51 → R$ 400,00; 0 → faixa 1–10 (mínimo) | CC-RN-01b |
| CT-03c | Desconto anual 33,33% sobre R$ 99,99 | 99,99 × 12 = 1.199,88 × 0,6667 = 799,959996 → R$ 799,96 (HALF_UP) | CC-RN-01c |
| CT-03d | Dois admins publicam a DRAFT do mesmo plano ao mesmo tempo (duas instâncias) | Uma publica; a outra recebe 409 `error.platform.plan.version.immutable` (já não é DRAFT); uma PUBLISHED só (índice único) | CC-RN-01 |
| CT-03e | Dois admins criam versão nova ao mesmo tempo | Uma DRAFT; a outra 409 `error.platform.plan.draft.exists` | CC-RN-01 |
| CT-03f | Simulação `companies=120` num plano com `maxCompanies = 100` | `fitsUsage = false`, `quote` nulo, aviso "passa do limite" | CC-RN-01d, 03 |
| CT-03g | Plano privado: preview `firmId=A` mostra; `firmId=B` não mostra | Conforme visibilidade | CC-RN-03 |
| CT-03h | Histórico após criar → editar DRAFT → publicar → nova versão → publicar | 5 eventos na ordem, com `actor` e `reason` nas publicações; log sem valores | CC-RN-01e |
| CT-04 | Pedido com checkout desligado, escritório bloqueado | 200; pedido OPEN; 1 e-mail; nenhuma chamada HTTP de saída (mock verifica) | CC-RN-04 |
| CT-05 | Dois pedidos simultâneos (duas instâncias) | 1 linha OPEN; uma resposta `alreadyOpen=true`; 1 e-mail | CC-RN-04 |
| CT-06 | Liberação manual do escritório com pedido aberto | Pedido vira HANDLED | CC-RN-04 |
| CT-07 | Uso 12 empresas, plano máx. 10 | "Seu uso passa do limite"; checkout 409 `plan.below.usage` com `companiesInUse=12, maxCompanies=10` | CC-RN-03, 09 |
| CT-08 | FAKE: contratar no teste em 2026-12-05, teste até 2026-12-09, pago na hora | ACTIVE em 2026-12-05; âncora 2026-12-10; `paid_through = 2027-01-09` | CC-RN-14, 15 |
| CT-09 | FAKE: contratar bloqueado, confirmação em 2027-01-31 | Período 1: 2027-01-31 a 2027-02-27; período 2: 2027-02-28 a 2027-03-30 | CC-RN-15 |
| CT-10 | Virada de dia: `paid_through = 2027-02-27`, relógio 2027-02-28 01:00 UTC (22:00 de Recife do dia 27) | ACTIVE; às 03:00 UTC do dia 28 (00:00 Recife), PAST_DUE | CC-RN-16 |
| CT-11 | Webhook token errado / HMAC alterado em 1 byte | 401; tabela vazia | CC-RN-11 |
| CT-12 | Mesmo evento entregue às duas instâncias no mesmo milissegundo | 1 linha; 2 × 200; 1 aplicação | CC-RN-11, 12 |
| CT-13 | Eventos fora de ordem (OVERDUE depois de CONFIRMED) | Estado final PAID (API) | CC-RN-12 |
| CT-14 | Gateway fora do ar no processamento | RETRY 1, 5, 30, 120 min; depois FAILED no console; conciliação corrige | CC-RN-12, 20 |
| CT-15 | Boleto pago depois do checkout expirar | Libera; checkout COMPLETED | CC-RN-13 |
| CT-16 | Dois checkouts pagos | 1º libera; 2º alerta `DUPLICATE_PAYMENT`; `paid_through` não dobra | CC-RN-13 |
| CT-17 | Inadimplência completa com `C = 10` (teste) | 02-28 PAST_DUE + e-mail `OVERDUE_D1`; 03-09 `BLOCK_SOON`; 03-10 BLOCKED, capturas paradas, e-mail; pagamento 03-15 → ACTIVE, recuperação agendada desde 03-10, e-mail `REACTIVATED` | CC-RN-16 a 18 |
| CT-18 | Adiamento até 03-20 | Sem bloqueio até 03-20; 03-21 BLOCKED | CC-RN-18a |
| CT-19 | Régua nas duas instâncias às 09:00 | 1 reserva da rotina; 1 e-mail por tipo | CC-RN-17 |
| CT-20 | Upgrade no meio do período | Limite novo na hora; valor novo no próximo período | CC-RN-19a |
| CT-21 | Downgrade com uso acima | 409 `plan.below.usage` | CC-RN-19a |
| CT-22 | Cancelamento | CA-19; gateway sem `CANCEL_AT_PERIOD_END` → cancelado já no gateway, acesso local até `paid_through` | CC-RN-19, 06 |
| CT-23 | Estorno | Fatura REFUNDED; alerta; acesso não muda | CC-RN-21 |
| CT-24 | Escritório bloqueado chama checkout e `POST /companies` | Checkout passa; `/companies` 403 `error.firm.access.blocked` | CC-RN-09, F1-RN-08 |
| CT-25 | Isolamento: escritório A lê checkout/fatura de B | 404 | CA-23 |
| CT-26 | Log após o fluxo completo | Nenhuma linha com CNPJ, e-mail, valor, URL do gateway, segredo ou corpo | CC-RN-24, seção 10 |
| CT-27 | Adaptador declara sem `LIST_PAYMENTS` | Aplicação não sobe | CC-RN-06 |

## 13. Tarefas por agente (ordem de entrega)

**Entrega 1 (sai sozinha, sem gateway):**

| # | Tarefa | Tamanho | Depende |
|---|---|---|---|
| B-CC-01a | Migrations do catálogo (planos, escritórios privados, versões, faixas, módulos, eventos), com os índices únicos gerados; enum fechado de limites e módulos; CRUD do plano, lista de privados e trilha (CC-RN-01, 01a, 01e) | M | — |
| B-CC-01b | Versões: criar DRAFT por cópia, editar, validar faixas e valores, publicar com motivo e passar a anterior para SUPERSEDED, imutabilidade e concorrência (CC-RN-01, 01b) | M | B-CC-01a |
| B-CC-01c | Cálculo da cotação (`PlanQuoteCalculator`, puro e com `BigDecimal`), memória de cálculo, `GET /billing-taxify/plans` com visibilidade e `companies`, `/platform/plans/preview` (CC-RN-01c, 01d, 03) | M | B-CC-01b |
| B-CC-02 | `GET /billing-taxify`, `POST /billing-taxify/contact-request` com versão e cotação, `billing_contact_requests`, e-mail à plataforma, console de pedidos, fechamento ao liberar (CC-RN-02 a 04) | M | B-CC-01c |
| B-CC-03 | Textos D3/D1/D0 com o link `/assinatura`, e-mail `TRIAL_EXPIRED` e a correção da reserva antes do envio (CC-RN-05) | P | — |
| F-CC-01 | `/assinatura`: situação, cards (limites, módulos, faixas, mensal e anual, selos), simulador de número de empresas, memória de cálculo expansível, resumo, "Solicitar contratação" e confirmação; textos para não-ADMIN e suspenso (CC-RN-01b a 04) | G | contrato da seção 6 |
| F-CC-02 | Faixas e toasts de limite levam a `/assinatura` (CC-RN-05) | P | F-CC-01 |
| F-CC-03a | Console "Planos do Taxify": lista, criar e editar plano, visibilidade, escritórios privados, histórico | M | contrato |
| F-CC-03b | Console: editor de versão (modelo, faixas, anual e desconto, limites, módulos do enum), publicar com motivo, pré-visualização por escritório; "Pedidos de contratação" | M | F-CC-03a |
| Q-CC-01 | CT-01 a CT-07 e CT-03a a 03h; CA-01 a CA-07 e CA-02a a 02e; conferir que nenhuma chamada de saída existe e que o catálogo não muda o acesso | M | B-CC-01a..03, F-CC-01..03b |

Ordem: B-CC-01a → 01b → 01c → 02 (B-CC-03 em paralelo). O front pode começar pelo contrato da seção 6, com F-CC-03a/b
antes de F-CC-01 para o Tony cadastrar os planos.

**Entrega 2 (porta + FAKE + checkout + webhook):** B-CC-04 Porta, capacidades, registry, validação no startup e
adaptador FAKE (M) → B-CC-05 Dados de cobrança, checkout, idempotência, `billing_subscriptions`/`checkouts`/`customers`
(G) → B-CC-06 Webhook, `payment_webhook_events`, worker com reserva, aplicação de estado, liberação e recuperação,
ramo `GATEWAY` em `FirmAccessRules` (G) → B-CC-07 Console de assinaturas/webhooks e regra da CC-RN-23 (M). Front:
F-CC-04 Fluxo de pagamento, retorno e checkout FAKE (M); F-CC-05 Console de assinaturas e webhooks (M). QA: Q-CC-02
CT-08 a CT-16, CT-24 a CT-27.

**Entrega 3 (régua, troca, cancelamento, conciliação):** B-CC-08 Régua, e-mails, adiamento (M); B-CC-09 Conciliação
(M); B-CC-10 Troca de plano e cancelamento (M); B-CC-11 Estorno/chargeback e alertas (P). F-CC-06 Faturas, troca,
cancelamento, "Pagar" no PAST_DUE (M). Q-CC-03 CT-17 a CT-23.

**Entrega 4 (gateway real, depois de P-CC-02):** B-CC-12 Adaptador do provedor com testes contra mock da API e
homologação no sandbox (G); B-CC-13 Devops: rota do webhook no Caddy, lista de IPs se houver, segredos no `.env` (P,
deploy só com aprovação do Tony); Q-CC-04 ponta a ponta no sandbox do provedor (M).

**Entrega 5:** spec própria da NFS-e da CS Hub depois de P-CC-09.

## 14. Riscos e pré-requisitos de go-live

- **Entrega 1:** só o e-mail da plataforma (SES; em sandbox, o endereço na allowlist). Expectativa do cliente: a tela
  diz claramente "contratação online em breve".
- **Checkout ligado:** termos de assinatura e política com o gateway (P-CC-11); preço `FINAL` (P-CC-01); formas
  (P-CC-03); régua (P-CC-04, P-CC-05); conta PJ e sandbox homologado; NFS-e resolvida por fora (P-CC-09); webhook
  publicado no Caddy.
- **Webhook perdido ou falso:** mitigado por consulta à API e conciliação diária.
- **Bloqueio por engano** (falha nossa de webhook): a régua só liga com a conciliação ligada; o bloqueio é calculado
  por `paid_through + C` e a conciliação roda antes da régua (06:30 × 09:00).
- **Boleto compensando depois do fim do teste:** o escritório fica bloqueado até a confirmação (até 3 dias úteis).
  Recomendação na tela: Pix ou cartão para liberar na hora.
- **E-mail duplicado do aviso do teste com duas instâncias** (achado no código): `TrialNoticeScheduler.java:125-139`
  envia antes de gravar `firm_notifications`; duas instâncias podem mandar o mesmo aviso. A régua nova reserva antes de
  enviar; recomendo a mesma correção no aviso do teste dentro da B-CC-03.
- **Fora do escopo:** checkout transparente/tokenização; cupom, desconto, afiliados, split; Pix Automático como
  capacidade própria (se o gateway oferecer, entra pelo checkout hospedado); integração com a Conta Azul da CS Hub;
  exclusão de dados após cancelamento; vários gateways ao mesmo tempo; cobrança dos clientes do escritório.

## 15. Perguntas em aberto

**Bloqueiam (ligar o checkout ou uma tarefa):**

| # | Pergunta | Opções | Recomendação | Impacto | Bloqueia |
|---|---|---|---|---|---|
| P-CC-01 | Planos e preço | **Modelo decidido pelo Tony em 2026-11-29:** catálogo dinâmico no console, preço fixo ou por faixa de empresas, mensal e anual com desconto opcional, plano público ou privado, versão imutável (CC-RN-01 a 01e). **Ainda em aberto:** quais planos, faixas, valores, limites e módulos de cada um | O Tony cadastra pelo console como `PROVISIONAL` e passa a `FINAL` quando decidir | Sem valores `FINAL`, não há o que vender no checkout | Ligar o checkout. **Não bloqueia a Entrega 1** |
| P-CC-02 | Gateway inicial | Asaas, Iugu, Pagar.me, Stripe, Mercado Pago… | Asaas (comparativo da spec anterior: Pix/boleto mais baratos, NFS-e nativa), sujeito a proposta comercial e a ter checkout hospedado para assinatura | Define B-CC-12 | B-CC-12 |
| P-CC-03 | Formas de pagamento | Pix, boleto, cartão recorrente | As três, cartão em destaque (renova sozinho, libera na hora); boleto com aviso de compensação | `TAXIFY_BILLING_METHODS` | Ligar checkout |
| P-CC-04 | Régua: carência `C`, cancelamento após `X` dias bloqueado | — | Carência que cubra a compensação do boleto e um fim de semana; **sem cancelamento automático** nesta fase (só alerta) | `TAXIFY_BILLING_GRACE_DAYS` | Ligar a régua |
| P-CC-05 | Multa e juros por atraso | Nenhum; configurados no gateway | Não cobrar no início; se cobrar, configurar no gateway e citar nos termos. O Taxify só exibe o valor do gateway | Termos e e-mails | Ligar a régua |
| P-CC-09 | NFS-e da CS Hub (quem emite, enquadramento, ISS, Caruaru) | Pelo gateway; pelo processo atual da CS Hub | Fase própria; até lá, o processo atual da CS Hub, com a lista de faturas pagas no console | Obrigação fiscal da venda | Go-live da venda (não o código) |
| P-CC-11 | Termos de assinatura e política com o gateway | — | Tony/jurídico | Aceite do CC-RN-25 | Ligar checkout |

**Com recomendação aceitável (não bloqueiam):**

| # | Pergunta | Recomendação |
|---|---|---|
| P-CC-06 | Contratar no teste: cobra quando e começa quando? | Cobra na hora; o período começa depois do fim do teste (CC-RN-14) |
| P-CC-07 | Troca de plano e pró-rata | Upgrade: limite na hora, preço no próximo período, sem pró-rata; downgrade no próximo período (CC-RN-19a) |
| P-CC-08 | Estorno/chargeback | Só alerta, sem bloqueio automático (CC-RN-21) |
| P-CC-10 | Retenção após cancelamento (era P2-08) | Somente leitura sem prazo até o jurídico decidir |
| P-CC-12 | Destino dos pedidos (entrega 1) | Um e-mail comercial da CS Hub em `TAXIFY_PLATFORM_SALES_EMAIL`, mais o console |
| P-CC-13 | Quem contrata | Só ADMIN (CC-RN-03) |
| P-CC-14 | Escritório migrado (liberado sem plano) vê a vitrine? | Sim, com "Liberado pela CS Hub"; ao pagar, passa a `GATEWAY` |
| P-CC-15 | Seed do catálogo | Nenhum seed; o admin cadastra os planos pelo console (assim nenhum preço ou faixa é inventado) |
| P-CC-16 | Na renovação, o assinante passa para a versão publicada mais nova? | Recomendação: **mantém a versão dele** em toda renovação. A troca só acontece por migração explícita da plataforma (`SUBSCRIBERS_MIGRATED`, com motivo), aplicada a partir do próximo período e avisada por e-mail com antecedência configurável. Assim não há reajuste surpresa. Não bloqueia a Entrega 1, porque ainda não há assinantes; entra na Entrega 3 |
| P-CC-17 | Mudar limite ou módulo numa versão nova vale para quem já assina? | Recomendação: a mesma regra da P-CC-16 (o assinante fica na versão dele). Não bloqueia |

- **Decisões de 2026-11-29 (2):** P-CC-16 e P-CC-17 → na renovação o assinante fica na versão dele (preço, limites e módulos), salvo migração explícita da plataforma. Avisos internos (pedido de contratação) vão para o e-mail do admin da plataforma, configurado por variável no servidor (nunca no código).

## Catálogo inicial decidido pelo Tony (2026-11-29, preços provisórios)
Base: mini pesquisa de mercado (Fiscal.io Básico R$ 255 / Avançado R$ 479; Qive R$ 169–426; HubStrom R$ 527 / R$ 957; SIEG, e-Auditoria, Kolossus e Acessórias sob consulta).
| Plano | Visibilidade | Empresas | Usuários | Módulos | Mensal | Anual |
|---|---|---|---|---|---|---|
| Essencial | Público | até 10 (fixo) | 2 | FISCAL_XML_IMPORT, SEFAZ_INTEGRATION, SEFAZ_MANIFESTATION, NFSE_NATIONAL_INTEGRATION | R$ 197,00 | 10% |
| Escritório | Público | até 30 (fixo) | 5 | os do Essencial + INVOICE_AUDIT | R$ 397,00 | 10% |
| Profissional | Público | faixas 1–50 / 51–100 / 101–200 | 10 | todos, inclusive SIEG_INTEGRATION | R$ 697 / 997 / 1.497 | 15% |
| Corporativo | Privado (negociado) | 201+ | 25 | todos | a partir de R$ 1.997 | 15% |
Todos com status de preço "Provisório". Fronteira PE, Reforma, Pendências e Certidões não são módulos do catálogo e valem em todos.
