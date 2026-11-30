# Cobrança da assinatura do Taxify pelo Asaas (adaptador do gateway, troca de provedor e NFS-e da CS Hub)

> Feature nova. Pedido do Tony (2026-11-30): "o que é preciso para integrar o Asaas como gateway de cobrança da
> assinatura do Taxify?". Requisito do mesmo dia: **tem que ser fácil trocar de gateway depois** (Iugu, Stripe,
> Pagar.me…).
>
> Esta spec **não substitui** [Contratação e cobrança (agnóstica de gateway)](2026-11-29-contratacao-e-cobranca.md)
> (CC-RN-xx). Ela é a **Entrega 4** daquela spec (adaptador real) e fecha a P-CC-02 com o Asaas. Ela também ajusta
> quatro pontos daquela spec, ditos de forma explícita na seção 0. As RNs da spec agnóstica valem como estão, salvo onde
> esta spec diz o contrário.
>
> É **regra comercial**, não fiscal. A única parte fiscal (NFS-e da CS Hub) não traz regra nenhuma: está em P-AS-07.
> Tarifas do Asaas citadas aqui são **as informadas pelo Tony** (sem mensalidade; Pix e boleto R$ 1,99; cartão à vista
> R$ 0,49 + 2,99%; parcelado 3,49% e 3,99%; antecipação 1,25% a.m.) e precisam ser conferidas no contrato da conta.
>
> Caminhos relativos a `C:\workspace\taxify` (backend, pacote `br.com.cshub.taxify`, abreviado `…`) e
> `C:\workspace\taxify-front\src\app` (frontend). Documentação do Asaas consultada em 2026-11-30 (links na seção 16).

## 0. Status e decisões

| Item | Situação |
|---|---|
| Gateway | **Asaas** (decisão do Tony de 2026-11-30). Fecha a P-CC-02 |
| Troca fácil de gateway | **Requisito do Tony de 2026-11-30**, regras AS-RN-01 a AS-RN-05 |
| Desenvolvimento | **Pronto para implementar** com o adaptador FAKE e com o sandbox do Asaas, desligado. Nenhuma pergunta bloqueia o código |
| Ligar em produção | Bloqueado por: P-AS-01 (preços `FINAL`), P-AS-02 (carência), P-AS-07 (quem emite a NFS-e), P-CC-11 (termos de assinatura e política com o Asaas como suboperador), conta Asaas da CS Hub aprovada (seção 1) e as verificações D-AS-01 a D-AS-06 no sandbox |
| Pré-requisito de código | As Entregas 2 e 3 da spec agnóstica **não existem ainda** no código (conferido: não há `PaymentGateway`, `billing_subscriptions`, `payment_webhook_events` nem `/webhooks`; `TaxifyBillingProperties.isCheckoutActive()` devolve sempre `false`). Esta spec reorganiza as tarefas delas (B-AS-xx) junto com o adaptador |

**O que muda na spec agnóstica (2026-11-29), dito de forma explícita:**

| Regra de lá | O que diz | O que passa a valer | Motivo |
|---|---|---|---|
| CC-RN-06 | "Um adaptador por vez" | **Um provedor para novas contratações e vários em operação ao mesmo tempo**: cada assinatura lembra o provedor dela (AS-RN-03) | Requisito do Tony: trocar de gateway sem migrar todo mundo no mesmo dia |
| CC-RN-08 | Só dados do escritório (CNPJ) vão ao gateway, "nunca CPF do ADMIN" | **O pagador pode ser PF (CPF) ou PJ (CNPJ)**, informado pelo ADMIN na contratação (AS-RN-10). O padrão continua sendo o CNPJ do escritório | Pedido do Tony: pagador PF ou PJ. Isso traz CPF (dado pessoal) para o Taxify e para o Asaas, e precisa estar na política de privacidade (P-AS-05) |
| CC-RN-14 | Contratar no teste "cobra na hora" | **A cobrança vence no 1º dia do período pago** (dia seguinte ao fim do teste), e o ADMIN **pode pagar já** (AS-RN-14) | No Asaas, as próximas cobranças seguem a data da 1ª; cobrar hoje e começar o período depois deixaria os vencimentos desalinhados do período |
| CC-RN-05a | Lista de métodos da porta | A porta ganha `translateWebhook` separado de `verifyWebhook`, `createHostedPayment` passa a cobrir os dois caminhos do Asaas (checkout e fatura), e a migração entre provedores (AS-RN-01) | Asaas tem dois tipos de página hospedada; requisito de troca |

---

## 1. O que o Tony precisa providenciar

| # | Item | Detalhe | Quem configura | Quando |
|---|---|---|---|---|
| T-01 | **Conta Asaas da CS Hub (PJ)** | Conta em nome do CNPJ da CS Hub, com documentos aprovados. A **chave Pix** cadastrada e o recebimento por Pix ativo são exigidos pelo Asaas para o Pix Automático | Tony | Antes da homologação |
| T-02 | **Conta sandbox** | Conta separada em `sandbox.asaas.com` (é outro cadastro, com outra chave) | Tony ou devops | Já, para o dev |
| T-03 | **Chave de API do sandbox** (começa com `$aact_hmlg_`) | Entregue ao devops por canal seguro; vai só para o `.env` do ambiente de teste. Nunca em chat, e-mail, repositório ou print | Tony → devops | Já |
| T-04 | **Chave de API de produção** (começa com `$aact_prod_`) | Só no `.env` da EC2, no dia de ligar | Tony → devops | Go-live |
| T-05 | **Token do webhook** (um por ambiente) | Texto aleatório de 32 a 255 caracteres, sem espaço, **diferente da chave de API** (regra do Asaas). O devops gera (ex.: 48 bytes aleatórios em base64url) e cadastra no Asaas e no `.env` | Devops, com ok do Tony | Homologação e go-live |
| T-06 | **URL pública do webhook** | `https://{DOMAIN}/taxify-service/api/v1/webhooks/payments/asaas` (passa pelo Caddy e pelo nginx do front, que já encaminha `/taxify-service/`; o `Caddyfile` atual já serve, sem mudança obrigatória). Restrição por IP de origem é opcional (AS-RN-22) | Devops | Go-live |
| T-07 | **E-mail para alertas do webhook** | O Asaas avisa por e-mail quando a fila do webhook é interrompida (15 falhas seguidas). Recomendo o mesmo de `TAXIFY_PLATFORM_SALES_EMAIL` | Tony | Go-live |
| T-08 | **Configurações da conta no painel do Asaas** | Antecedência de geração das cobranças da assinatura (40, 14 ou 7 dias; recomendo **7**, AS-RN-16); notificações do Asaas ao pagador **só por e-mail** (SMS/WhatsApp podem ter custo; P-AS-09); multa e juros (P-CC-05) | Tony | Antes da homologação |
| T-09 | **Dados fiscais para a NFS-e da CS Hub** (só se a P-AS-07 for "o Asaas emite") | Inscrição municipal, regime (Simples ou não), CNAE, código do serviço municipal ou do Portal Nacional, item da lista de serviço, série e número do RPS, ISS e retenções, e a credencial que a prefeitura exige (usuário e senha, token ou **certificado A1 da CS Hub**: o Asaas informa qual em "opções municipais"). **Quem define é o contador da CS Hub**, não o Taxify | Tony + contador da CS Hub, no painel do Asaas | Antes da 1ª venda |
| T-10 | **Termos de assinatura e política de privacidade** | Renovação automática, cancelamento, inadimplência, multa/juros, Asaas como suboperador, CPF do pagador PF (P-CC-11, P-AS-05) | Tony/jurídico | Antes de ligar |
| T-11 | **Preços `FINAL` no catálogo** | Hoje o catálogo está `PROVISIONAL` (spec agnóstica, "Catálogo inicial") | Tony, no console | Antes de ligar |
| T-12 | **Decisões das perguntas** | P-AS-01 a P-AS-10 (seção 15) | Tony | Ver a coluna "Bloqueia" |

---

## 2. O que acontece hoje no fim do teste (conferido no código em 2026-11-30)

| Momento | Comportamento | Onde |
|---|---|---|
| Verificação do e-mail | `firm_subscriptions.status = TRIAL`, `trial_ends_on = hoje + TAXIFY_TRIAL_DAYS − 1` (Recife) | `service/firmaccess/EmailVerificationService.java:138-143`, `FirmAccessRules.trialEndsOn` |
| D-3, D-1, D0 | E-mails do teste, idempotentes por `firm_notifications` | `service/firmaccess/TrialNoticeScheduler.java` |
| D+1, 00:00 de Recife | A situação vira **BLOCKED/`TRIAL_EXPIRED`** calculada a cada requisição, sem depender de agendador | `service/firmaccess/FirmAccessRules.java:53-63` |
| D+1, 00:10 | O agendador grava o BLOCKED e o evento | `service/firmaccess/FirmAccessScheduler.java` |
| D+1, 09:00 | E-mail `TRIAL_EXPIRED` ("o teste terminou… veja os planos") | `enumerated/FirmNotificationType.java:11` (CC-RN-05) |
| Bloqueado | Somente leitura (GET, POST `@ReadOnlyOperation`, rotas `@AllowedWhenBlocked`) e **todas as rotinas automáticas paradas** | `security/FirmAccessInterceptor.java`, `service/firmaccess/FirmAccess.java` (`allowsAutomaticRoutines`) |
| "Contratar" | Leva a `/assinatura`; o botão final grava um **pedido de contratação** e avisa a CS Hub por e-mail; **nenhum pagamento** | `rest/TaxifyBillingResource.java` (`/billing-taxify`, `/contact-request`, `/plans`), `service/taxifybilling/TaxifyBillingService.java` |
| Liberação | Só manual, pelo console: o admin vincula o plano (`firm_plan_assignments`, V91_16) e libera (`PlatformFirmService`), o que agenda a recuperação dos meses parados | `service/platformplan/PlatformFirmPlanService.java`, `service/firmaccess/PlatformFirmService.java` |
| Gateway | **Não existe.** Só as colunas `gateway_customer_id`/`gateway_subscription_id` em `firm_subscriptions` (V58, sem uso) e o enum `SubscriptionSource` (`MANUAL`, `ASAAS`, `IUGU`) | `domain/firmaccess/FirmSubscription.java:81-87` |

O cadastro **já pede** o CNPJ do escritório, o e-mail financeiro e o telefone (`dto/signup/SignupFirmDTO.java`,
`validation/SignupValidation.java:86-93`). O que **não existe** é o **pagador** separado do escritório (PF ou outro
CNPJ). Escritórios migrados da fase 1 podem estar sem CNPJ (CC-RN-08 já trata).

---

## 3. Problema e objetivo

Hoje a venda depende da CS Hub: o pedido chega por e-mail, o preço é combinado à mão, a cobrança sai por fora e o
escritório é liberado no console. Quem não paga continua liberado até alguém perceber.

| Objetivo | Medida |
|---|---|
| Pagamento confirmado libera sozinho | Pagamentos confirmados no Asaas sem liberação em até 10 min = 0 (console) |
| Inadimplência bloqueia e reativa sozinha | Divergências da conciliação diária = 0; bloqueios por engano = 0 |
| Trocar de gateway sem reescrever o sistema | Um segundo adaptador (o FAKE já é um) passa pela **mesma suíte de fluxo** sem mudar domínio, banco ou front (CA-AS-01) |
| Custo previsível | Tarifa por cobrança visível no console (estimativa, AS-RN-24) |
| Tempo da CS Hub | Liberações manuais por venda = 0 depois do go-live |

## 4. Usuários e cenário

| Papel | O que faz | Frequência |
|---|---|---|
| ADMIN do escritório (teste, bloqueado, ativo, em atraso) | Escolhe plano, ciclo e forma; informa o pagador; paga na página do Asaas; troca plano; cancela | Na conversão; depois mensal ou anual |
| FISCAL do escritório | Vê a faixa e "peça ao administrador" | Raro |
| Admin da plataforma (`@PlatformAdminOnly`) | Acompanha assinaturas, faturas, webhooks, conciliação; adia bloqueio; migra assinantes de provedor | Diário no início |
| Asaas | Hospeda o pagamento, gera as cobranças recorrentes, envia webhooks | A cada evento |
| Agendadores | Worker dos webhooks, conciliação diária, régua | Contínuo / diário |

**Escritório bloqueado:** `/billing-taxify/**` continua liberado (F1-RN-09); o resto em somente leitura.
**Plano:** não entra em `PlanServiceEnum` (é a CS Hub vendendo ao escritório, CC seção 3).
**Isento (CS Hub, `PLATFORM_FIRM_ID`):** não contrata.

## 5. Histórias

- H1. Como ADMIN, quero pagar o plano mensal no cartão, renovando sozinho todo mês, sem digitar o cartão no Taxify.
- H2. Como ADMIN, quero pagar por Pix ou boleto todo mês e, se o meu banco oferecer, autorizar o Pix Automático.
- H3. Como ADMIN, quero pagar o anual à vista por Pix ou boleto com desconto, ou em até 12x no cartão.
- H4. Como ADMIN, quero informar quem paga (o escritório, outro CNPJ ou um CPF), para a cobrança sair no nome certo.
- H5. Como ADMIN, quero o acesso de volta assim que o pagamento for confirmado.
- H6. Como ADMIN em atraso, quero ser avisado antes do bloqueio e voltar sozinho quando pagar.
- H7. Como ADMIN, quero trocar de plano ou cancelar sem falar com ninguém.
- H8. Como Tony, quero poder trocar de gateway no futuro sem reescrever a cobrança nem migrar todo mundo no mesmo dia.
- H9. Como admin da plataforma, quero ver por escritório o provedor, as faturas, os webhooks com falha e a conciliação.
- H10. Como CS Hub, quero a NFS-e de cada mensalidade paga emitida sem trabalho manual (depende de P-AS-07).

---

## 6. Regras de negócio

### 6.1 Independência de gateway (requisito do Tony de 2026-11-30)

- **AS-RN-01 Porta própria do Taxify.** Toda chamada a gateway passa pela interface `PaymentGateway`
  (`…integration.payment`), separada de `integration/billing/BillingProvider` (Conta Azul do escritório). O Asaas é
  **uma implementação** (`…integration.payment.asaas.AsaasPaymentGateway`); o FAKE é outra
  (`…integration.payment.fake.FakePaymentGateway`). Métodos (tipos neutros; nenhum DTO do provedor sai do pacote do
  adaptador):

  | Método | Para quê | Asaas (só dentro do adaptador) |
  |---|---|---|
  | `providerId()` | `ASAAS`, `FAKE`… | — |
  | `capabilities()` | Conjunto declarado (CC-RN-05a) + `INSTALLMENTS`, `PIX_AUTOMATIC` | — |
  | `upsertCustomer(PayerData, externalRef)` → `externalCustomerId` | Pagador | `POST /v3/customers`, `PUT /v3/customers/{id}` |
  | `createSubscription(SubscriptionRequest, externalRef)` → `{externalSubscriptionId, firstPaymentId?, hostedUrl?}` | Recorrência Pix/boleto | `POST /v3/subscriptions` + `GET /v3/subscriptions/{id}/payments` (fatura da 1ª) |
  | `createHostedCheckout(CheckoutRequest, externalRef)` → `{externalCheckoutId, hostedUrl, expiresAt}` | Página hospedada para cartão (recorrente ou parcelado) | `POST /v3/checkouts` |
  | `changeSubscription(externalId, SubscriptionChange)` | Valor ou próximo vencimento | `PUT /v3/subscriptions/{id}` |
  | `cancelSubscription(externalId, CancelMode)` | Cancelar | AS-RN-17 |
  | `fetchPayment(externalId)`, `fetchSubscription(externalId)`, `fetchCheckout(externalId)` | Fonte da verdade | `GET /v3/payments/{id}`, `GET /v3/subscriptions/{id}`, checkout |
  | `listPayments(PaymentQuery)` (paginado) | Conciliação | `GET /v3/payments?subscription=…` / `?customer=…` |
  | `findByExternalRef(kind, externalRef)` | Conferir antes de repetir uma criação (AS-RN-07) | filtros `externalReference` |
  | `verifyWebhook(headers, rawBody)` → ok/rejeitado | Autenticação | header `asaas-access-token` |
  | `translateWebhook(rawBody)` → `List<GatewayEvent>` | Traduzir para os eventos internos (AS-RN-04) | tabela da AS-RN-21 |

  Erros do provedor viram `GatewayException(kind = TIMEOUT | REJECTED | UNAVAILABLE | AUTH | RATE_LIMITED |
  NOT_FOUND)`, **sem o texto cru** (só o código do provedor, se houver, no log).
- **AS-RN-02 Domínio e banco neutros.** Nenhuma entidade, enum, coluna ou DTO fora do pacote do adaptador tem nome ou
  valor do Asaas. Ids externos ficam em colunas genéricas `provider` (varchar(20)) + `external_id` (varchar(100)).
  Estados são os internos (CC-RN-05a, CC-RN-16). Teste-guarda (ArchUnit ou varredura): nenhuma classe fora de
  `…integration.payment.asaas` importa algo de lá nem contém o texto `asaas` (salvo a configuração e o registry).
  O enum `SubscriptionSource` passa a `MANUAL`/`GATEWAY` (CC já decidiu); as colunas `gateway_customer_id` e
  `gateway_subscription_id` de `firm_subscriptions` (V58, sem uso) são **removidas** na migration (conferir que estão
  vazias; se não estiverem, a migration falha e avisa).
- **AS-RN-03 Convivência de provedores (muda a CC-RN-06).**
  - `TAXIFY_PAYMENT_GATEWAY` = provedor das **novas** contratações (`NONE`, `FAKE`, `ASAAS`…).
  - `TAXIFY_PAYMENT_GATEWAYS_ACTIVE` = lista dos provedores **em operação** (padrão: só o de cima). Cada um recebe
    webhook, é conciliado e atende troca e cancelamento das assinaturas dele.
  - Cada `billing_subscriptions` grava o `provider` dela e **sempre** é operada por ele. Webhook de um provedor fora da
    lista: 404.
  - Startup: com assinatura não final de um provedor que não está na lista ativa, **não sobe** (mensagem clara no log).
- **AS-RN-04 Eventos internos.** O worker (CC-RN-12) só entende eventos internos: `PAYMENT_CREATED`,
  `PAYMENT_UPDATED`, `PAYMENT_CONFIRMED`, `PAYMENT_OVERDUE`, `PAYMENT_CANCELED`, `PAYMENT_FAILED`, `PAYMENT_REFUNDED`,
  `PAYMENT_CHARGEBACK`, `SUBSCRIPTION_CREATED`, `SUBSCRIPTION_UPDATED`, `SUBSCRIPTION_CANCELED`, `CHECKOUT_COMPLETED`,
  `CHECKOUT_EXPIRED`, `INVOICE_ISSUED`, `INVOICE_FAILED`, `INVOICE_CANCELED`, `IGNORED`. Cada evento traz só
  `{provider, eventId, kind, objectType, externalObjectId, externalRef?, occurredAt}`. O estado aplicado vem sempre da
  consulta à API (`fetch*`), nunca do payload (CC-RN-12).
- **AS-RN-05 Migração de assinantes numa troca de gateway.** Ação do console por escritório ou em lote
  (`POST /platform/billing/migrations`), nunca automática:
  1. Pré-requisito: provedor novo em `TAXIFY_PAYMENT_GATEWAYS_ACTIVE` e `TAXIFY_PAYMENT_GATEWAY` já apontando para ele.
  2. Para cada assinatura `ACTIVE` do provedor antigo: o Taxify cria o cliente no novo e manda ao pagador um **link de
     adesão** (novo checkout hospedado) com **1º vencimento = `paid_through + 1`** (nada cobrado em dobro). O
     escritório segue ACTIVE pelo `paid_through` já pago.
  3. Quando o checkout novo completa: a assinatura antiga é cancelada no provedor antigo **sem** apagar cobrança vencida
     (AS-RN-17), a nova vira a vigente (`migrated_from_id`), evento `PROVIDER_MIGRATED`.
  4. Se o pagador não aderir até `paid_through`: segue a régua normal (a cobrança do provedor antigo continua valendo
     até a CS Hub cancelar; o console mostra "migração pendente").
  - Motivo: dado de cartão não é portável entre gateways sem processo PCI dos dois lados; o recadastro pelo pagador é o
    caminho seguro. Pix/boleto também usam o link.
  - O front não muda: recebe uma URL de pagamento como sempre.

### 6.2 Asaas: ambiente, cliente e contratação

- **AS-RN-06 Ambiente e credenciais.** `TAXIFY_PAYMENT_ASAAS_BASE_URL` (sandbox `https://api-sandbox.asaas.com/v3`;
  produção `https://api.asaas.com/v3`), `TAXIFY_PAYMENT_ASAAS_API_KEY` no header `access_token`, e `User-Agent:
  Taxify/<versão>` (obrigatório para contas criadas depois de 13/06/2024; **sem** nome, e-mail ou domínio da CS Hub).
  - Trava no startup: chave `$aact_hmlg_` só com a URL de sandbox; `$aact_prod_` só com a de produção; senão **não
    sobe**. Chave vazia com `ASAAS` ativo: não sobe.
  - Timeout de conexão 5 s, leitura 15 s. A chave nunca aparece em log, exceção, `toString` nem resposta.
- **AS-RN-07 Idempotência nas chamadas ao Asaas.** O Asaas **não documenta header de idempotência** (só recomenda
  `externalReference` e conferir antes de repetir). Então:
  - toda criação manda `externalReference` = id interno estável (`billing_checkouts.id` para checkout e assinatura;
    `billing_payers.id` para cliente);
  - timeout ou resposta inconclusiva **não** repete na hora: o registro fica `UNCERTAIN`, e uma nova tentativa só é
    feita depois de `findByExternalRef` (ou `fetch` pelo id externo, se gravado) confirmar que não existe;
  - existindo, o Taxify adota o que achou. Encontrado em duplicidade: mantém o mais antigo, cancela os outros e grava
    alerta `DUPLICATE_EXTERNAL` no console;
  - do lado do Taxify, `Idempotency-Key` do front + chave única (`accounting_firm_id`, `idempotency_key`) seguem a
    CC-RN-09.
- **AS-RN-08 Limites da API do Asaas.** Cota de 25.000 requisições por 12 h por conta e 50 GET simultâneos; 429 traz
  `RateLimit-Reset`. O adaptador: no máximo `TAXIFY_PAYMENT_ASAAS_MAX_CONCURRENCY` (padrão 4) chamadas simultâneas por
  instância; em 429, `RATE_LIMITED` com espera até o reset (sem retry imediato). Conta: conciliação ≈ 2 GET por
  assinatura/dia; 1.000 assinaturas = 2.000/dia, ≈ 4% da cota. Sem polling de status (a tela de retorno consulta o
  **banco do Taxify**, não o Asaas).
- **AS-RN-09 Mapa ciclo × forma → mecanismo do Asaas.** O Taxify nunca recebe dado de cartão (CC-RN-07): cartão é
  sempre no **Asaas Checkout** (página do Asaas); Pix e boleto são na **fatura** do Asaas (`invoiceUrl`).

  | Ciclo | Forma escolhida | Mecanismo | Renovação |
  |---|---|---|---|
  | Mensal | Cartão | Checkout `chargeTypes=[RECURRENT]`, `billingTypes=[CREDIT_CARD]`, `subscription.cycle=MONTHLY`, `nextDueDate` da AS-RN-14 | Automática no cartão (3 tentativas no dia do vencimento, regra do Asaas) |
  | Mensal | Pix ou boleto | `POST /v3/subscriptions` `cycle=MONTHLY`, `billingType=UNDEFINED` (o pagador escolhe Pix ou boleto na fatura); redireciona para a `invoiceUrl` da 1ª cobrança | Asaas gera a fatura e manda ao pagador; Pix Automático oferecido (AS-RN-15) |
  | Anual | Pix ou boleto, à vista, com desconto | Igual, `cycle=YEARLY`; valor = anual da CC-RN-01c | Automática (nova fatura anual) |
  | Anual | Cartão em até 12x | Checkout `chargeTypes=[INSTALLMENT]`, `installment.maxInstallmentCount=TAXIFY_BILLING_MAX_INSTALLMENTS` (padrão 12; Asaas aceita 1 a 21), valor = anual (com ou sem o desconto, conforme P-AS-04; os exemplos desta spec usam o valor com desconto só como número de teste) | **Não renova sozinho**: 30 dias antes do fim, e-mail com link de nova contratação (AS-RN-18) |

  - Formas oferecidas seguem `TAXIFY_BILLING_METHODS` (CC-RN-02). Ciclo anual só se a versão do plano tem
    `annual_enabled` (CC-RN-01c).
  - **Nunca** se usa o campo de desconto do Asaas: o desconto anual já vai embutido no valor calculado pelo Taxify
    (CC-RN-01d). Isso também mantém a assinatura apta ao Pix Automático, que o Asaas recusa com desconto.
  - `UNDEFINED` deixa o pagador pagar uma fatura avulsa com cartão. Nesse caso só aquela fatura é paga no cartão; a
    próxima volta como fatura. Aceitável (D-AS-02 confirma no sandbox).
- **AS-RN-10 Pagador PF ou PJ (muda a CC-RN-08).** No resumo da contratação, o ADMIN escolhe o pagador:
  - `FIRM` (padrão): razão social, CNPJ, e-mail financeiro e telefone do escritório, como hoje;
  - `OTHER_COMPANY`: nome, CNPJ (dígitos verificadores válidos), e-mail e telefone;
  - `PERSON`: nome, CPF (dígitos verificadores válidos), e-mail e telefone.
  - Gravado em `billing_payers` (seção 9), um por escritório e provedor; trocar o pagador vale da **próxima** cobrança
    (`PUT /billing-taxify/payer`). Ao gateway vão **só** esses campos e `externalReference`; nunca CPF do ADMIN de
    login, nunca dado de empresa cliente.
  - Na tela e nas respostas, documento sempre mascarado (`***.456.789-**`, `11.222.***/0001-**`). Log: nunca.
  - Codes: 400 `error.billing.payer.document.invalid` ("CPF ou CNPJ inválido."), 400
    `error.billing.payer.email.invalid`, 400 `error.billing.payer.phone.invalid`, 400
    `error.billing.payer.type.invalid`.
  - Bloqueado até a P-AS-05 (CPF na política) só o tipo `PERSON`: com `TAXIFY_BILLING_PAYER_PERSON_ENABLED=false`
    (padrão), a tela não oferece e a API responde 400 `error.billing.payer.type.invalid`.
- **AS-RN-11 Início da contratação.** `POST /billing-taxify/checkout {planId, cycle, method, installments?}` (ADMIN,
  `Idempotency-Key`). Mantém todas as pré-condições e codes da CC-RN-09 e acrescenta:
  - `method` ∈ `CARD`, `PIX_BOLETO` e precisa estar em `TAXIFY_BILLING_METHODS` (`CARD` exige `CARD`; `PIX_BOLETO`
    exige `PIX` ou `BOLETO`); fora disso 400 `error.billing.method.unavailable`;
  - `installments` só com `cycle=ANNUAL` e `method=CARD`, de 1 a `TAXIFY_BILLING_MAX_INSTALLMENTS`; fora disso 400
    `error.billing.installments.invalid`;
  - pagador completo (AS-RN-10), senão 400 `error.billing.data.missing` com `missing`.
  - Em transação com o escritório travado: cria `billing_subscriptions` `PENDING` (com `provider`), `billing_checkouts`
    `OPEN`. Fora da transação: `upsertCustomer` → `createHostedCheckout` (cartão) ou `createSubscription` (Pix/boleto).
    Falha: checkout `FAILED`, 502 `error.billing.gateway.unavailable`; timeout: `UNCERTAIN` (AS-RN-07) e a mesma
    resposta 502 (o próximo clique com a mesma chave confere antes de criar).
  - Resposta: `{checkoutId, paymentUrl, expiresAt, method}`. O front só redireciona para `paymentUrl`; **não sabe** se é
    Asaas. `paymentUrl` nunca vai para log.
  - Validade: checkout de cartão `minutesToExpire = TAXIFY_PAYMENT_ASAAS_CHECKOUT_MINUTES` (padrão 1440, máximo do
    Asaas); a fatura de Pix/boleto vale até o vencimento. Checkout `OPEN` anterior com outra chave: cancelado também no
    Asaas (assinatura Pix/boleto ainda sem pagamento é removida; CC-RN-09).
  - `successUrl`/`cancelUrl`/`expiredUrl` = `{TAXIFY_PUBLIC_URL}/assinatura/retorno?checkout={id}`. O retorno **não
    libera nada** (CC-RN-10).
- **AS-RN-12 Liberação.** Vale a CC-RN-13: a 1ª cobrança da assinatura com estado interno `CONFIRMED` libera.
  - Asaas: `PAYMENT_CONFIRMED` **ou** `PAYMENT_RECEIVED` contam como `CONFIRMED` (no cartão o `RECEIVED` só chega
    cerca de 32 dias depois; no Pix vem logo). O segundo evento da mesma cobrança não muda nada (idempotente).
  - Parcelado: a liberação vem com a **1ª parcela** confirmada, e o `paid_through` cobre os 12 meses (no cartão, o
    parcelamento é autorizado de uma vez).
  - Ao ativar, grava também o vínculo de plano (`firm_plan_assignments`, VP-RN) com `kind` de origem gateway, para
    a tela "Seu plano" e os limites continuarem lendo do mesmo lugar.
- **AS-RN-13 Vínculo checkout × assinatura × cobrança.** O Asaas devolve `subscription` em cada cobrança. A assinatura
  criada pelo Checkout é ligada pelo `externalReference` do checkout; se o Asaas não propagar, pelo cliente + valor +
  `CHECKOUT_COMPLETED` (D-AS-01 decide no sandbox qual dos dois). Cobrança de assinatura desconhecida: `IGNORED` +
  alerta no console, nada aplicado.
- **AS-RN-14 Primeiro vencimento (muda a CC-RN-14).**
  - Contratando **durante o teste**: `nextDueDate = trial_ends_on + 1` (âncora). A fatura de Pix/boleto já fica
    disponível e **pode ser paga antes**; pagou → ACTIVE na hora, e o período 1 começa na âncora (nenhum dia de teste
    perdido). Cartão: o Asaas cobra na data da âncora; até lá o escritório segue em TRIAL. Recusa no dia: fica
    BLOCKED/`TRIAL_EXPIRED` com a faixa "pagamento recusado, tente outro cartão".
  - Contratando **depois do teste** (ou de um cancelamento): `nextDueDate = hoje` (Recife); a âncora é hoje.
  - Vencimentos seguintes: o Asaas segue `nextDueDate + ciclo`. O Taxify calcula o período pela CC-RN-15 (sempre a
    partir da âncora). Dia 29 a 31: se o Asaas gerar outra data, a conciliação registra divergência
    `DUE_DATE_MISMATCH` sem corrigir sozinha (D-AS-03).

### 6.3 Asaas: recorrência, atraso, troca e cancelamento

- **AS-RN-15 Pix Automático.** Desde 29/10/2026 o Asaas oferece sozinho o Pix Automático em assinaturas `PIX`,
  `BOLETO` ou `UNDEFINED`, mensais ou anuais, sem desconto e com a conta apta (T-01). O Taxify manda
  `pixAutomaticAuthorizationMode = TAXIFY_PAYMENT_ASAAS_PIX_AUTOMATIC` (padrão `OPTIONAL`; `DISABLED` desliga).
  - O acesso **nunca** depende da adesão: só do pagamento confirmado.
  - Eventos de autorização e instrução do Pix Automático são `IGNORED` (só contagem no log). O console mostra "Pix
    Automático: autorizado/não" lido sob demanda (`GET /v3/pix/automatic/authorizations?subscriptionId=`).
  - **Atenção:** alterar valor, ciclo ou vencimento da assinatura **cancela a autorização** (regra do Asaas). A troca de
    plano (AS-RN-19) avisa o ADMIN na tela: "Ao trocar de plano, o Pix Automático precisa ser autorizado de novo no
    próximo pagamento."
- **AS-RN-16 Geração antecipada e aviso antes do vencimento.** O Asaas cria cada cobrança da assinatura com antecedência
  configurável na conta (40, 14 ou 7 dias; recomendo **7**, T-08) e manda a fatura ao pagador. O aviso **antes** do
  vencimento é do Asaas (CC-RN-17 já previa). Cobrança `PENDING` do próximo período **não** muda o acesso.
- **AS-RN-17 Cancelamento no Asaas.** `DELETE /v3/subscriptions/{id}` apaga também as cobranças pendentes **e
  vencidas** da assinatura (regra do Asaas), o que faria a CS Hub perder a dívida. Por isso o adaptador cancela assim:
  1. `PUT /v3/subscriptions/{id}` com `status = INACTIVE` (para de gerar cobranças; as existentes ficam);
  2. remove (`DELETE /v3/payments/{id}`) só as cobranças `PENDING` com vencimento **depois** de `paid_through`;
  3. mantém as `OVERDUE` (dívida segue cobrável pela fatura do Asaas e aparece no console).
  - Cancelamento pelo escritório: CC-RN-19 (acesso até `paid_through`, depois CANCELED em somente leitura).
  - Parcelado anual: cancelar **não estorna** parcelas; o acesso vai até o fim do ano pago. Estorno é decisão da CS Hub
    no painel do Asaas (CC-RN-21).
- **AS-RN-18 Renovação do anual parcelado.** 30 dias antes de `paid_through`
  (`TAXIFY_BILLING_ANNUAL_RENEWAL_NOTICE_DAYS`, padrão 30), e-mail ao ADMIN e ao e-mail do pagador com o link
  `/assinatura` ("seu plano anual termina em {data}; renove para não ter interrupção") e de novo 7 e 1 dia antes. Sem
  renovação, vale a régua normal a partir de `paid_through`. Idempotente em `firm_notifications` (tipos
  `ANNUAL_RENEWAL_D30`, `_D7`, `_D1`, reserva antes de enviar).
- **AS-RN-19 Troca de plano (CC-RN-19a).** Sem pró-rata no Asaas (capacidade `PRORATION` ausente):
  - mesmo ciclo e mesma forma: `PUT /v3/subscriptions/{id} {value, updatePendingPayments}`, com
    `updatePendingPayments = true` só se a cobrança pendente for de período **ainda não iniciado**; vale no próximo
    período;
  - troca de ciclo ou de forma (cartão ↔ Pix/boleto): nova contratação com 1º vencimento = `paid_through + 1`, e a
    antiga é cancelada pela AS-RN-17 quando a nova for confirmada. Até lá, a antiga segue;
  - anual parcelado: troca só vale na renovação (409 `error.billing.change.at.renewal`, "No plano anual parcelado, a
    troca vale na renovação.").
- **AS-RN-20 Cartão recusado e troca de cartão.** O Asaas tenta 3 vezes no dia do vencimento; depois a cobrança fica
  vencida (`PAYMENT_OVERDUE` → régua da CC-RN-16/17). Para pagar, o ADMIN usa "Pagar agora" (link da fatura vencida,
  `invoiceUrl`), onde pode usar outro cartão, Pix ou boleto. **Trocar o cartão da recorrência** pela API exige mandar
  o cartão ao Asaas (proibido pela CC-RN-07); então "Trocar cartão" = nova contratação de cartão com 1º vencimento no
  próximo período, cancelando a antiga ao confirmar (mesmo mecanismo da AS-RN-19). Se o sandbox mostrar que pagar a
  fatura pelo Asaas com outro cartão já atualiza a recorrência (D-AS-04), a tela passa a usar só o "Pagar agora".

### 6.4 Webhook do Asaas

- **AS-RN-21 Tradução dos eventos.** Rota `POST /webhooks/payments/asaas` (CC-RN-11: público, fora do tenant, corpo
  até 64 KB, resposta 200 em menos de 2 s, corpo **não** gravado, só o SHA-256).
  - Autenticação: header `asaas-access-token` comparado em tempo constante com `TAXIFY_PAYMENT_ASAAS_WEBHOOK_TOKEN`
    ou `…_WEBHOOK_TOKEN_PREVIOUS` (rotação). Faltou ou errado: 401 `error.webhook.unauthorized`, nada gravado. O
    Asaas **não assina** o corpo; por isso o estado sempre vem da API (AS-RN-04), o que neutraliza corpo forjado.
  - Idempotência: `id` do evento (`evt_…`) único por provedor em `payment_webhook_events`. Entrega "pelo menos uma vez":
    duplicado responde 200 sem reprocessar, também com as duas instâncias ao mesmo tempo.
  - Ordem não garantida: irrelevante, porque o estado vem da API.

  | Evento do Asaas | Evento interno |
  |---|---|
  | `PAYMENT_CREATED`, `PAYMENT_RESTORED` | `PAYMENT_CREATED` |
  | `PAYMENT_UPDATED` | `PAYMENT_UPDATED` |
  | `PAYMENT_CONFIRMED`, `PAYMENT_RECEIVED` | `PAYMENT_CONFIRMED` |
  | `PAYMENT_OVERDUE` | `PAYMENT_OVERDUE` |
  | `PAYMENT_DELETED` | `PAYMENT_CANCELED` |
  | `PAYMENT_CREDIT_CARD_CAPTURE_REFUSED`, `PAYMENT_REPROVED_BY_RISK_ANALYSIS` | `PAYMENT_FAILED` |
  | `PAYMENT_REFUNDED`, `PAYMENT_PARTIALLY_REFUNDED`, `PAYMENT_RECEIVED_IN_CASH_UNDONE` | `PAYMENT_REFUNDED` |
  | `PAYMENT_CHARGEBACK_REQUESTED`, `PAYMENT_CHARGEBACK_DISPUTE`, `PAYMENT_AWAITING_CHARGEBACK_REVERSAL` | `PAYMENT_CHARGEBACK` |
  | `SUBSCRIPTION_CREATED` | `SUBSCRIPTION_CREATED` |
  | `SUBSCRIPTION_UPDATED` | `SUBSCRIPTION_UPDATED` |
  | `SUBSCRIPTION_INACTIVATED`, `SUBSCRIPTION_DELETED` | `SUBSCRIPTION_CANCELED` |
  | `CHECKOUT_PAID` | `CHECKOUT_COMPLETED` |
  | `CHECKOUT_EXPIRED`, `CHECKOUT_CANCELED` | `CHECKOUT_EXPIRED` |
  | `INVOICE_AUTHORIZED` / `INVOICE_ERROR` / `INVOICE_CANCELED` | `INVOICE_ISSUED` / `INVOICE_FAILED` / `INVOICE_CANCELED` (só com P-AS-07 = Asaas) |
  | Demais (`PAYMENT_AWAITING_RISK_ANALYSIS`, `PAYMENT_AUTHORIZED`, `PAYMENT_APPROVED_BY_RISK_ANALYSIS`, `PAYMENT_ANTICIPATED`, `PAYMENT_REFUND_IN_PROGRESS`, `PAYMENT_REFUND_DENIED`, `PAYMENT_BANK_SLIP_*`, `PAYMENT_CHECKOUT_VIEWED`, `PAYMENT_DUNNING_*`, `PAYMENT_SPLIT_*`, Pix Automático, `CHECKOUT_CREATED`, desconhecidos) | `IGNORED` (grava a linha para idempotência e contagem; não aplica nada) |

  - O mapa dos **estados** de cobrança do Asaas (`PENDING`, `CONFIRMED`, `RECEIVED`, `RECEIVED_IN_CASH`, `OVERDUE`,
    `REFUNDED`, `REFUND_REQUESTED`, `REFUND_IN_PROGRESS`, `CHARGEBACK_*`, `AWAITING_CHARGEBACK_REVERSAL`,
    `DUNNING_*`, `AWAITING_RISK_ANALYSIS`) para os internos fica numa tabela única no adaptador, com teste por valor.
    Estado desconhecido: `UNKNOWN`, nada muda no acesso, alerta no console.
- **AS-RN-22 Cadastro e saúde do webhook.** O devops cadastra **um** webhook por ambiente (painel ou `POST
  /v3/webhooks`), com: URL da T-06, `authToken` da T-05, e-mail da T-07, envio **não sequencial** (o estado vem da
  API, então ordem não importa e uma falha não trava a fila), e os eventos de cobrança, assinatura e checkout (e de
  nota fiscal, se P-AS-07 = Asaas).
  - O Asaas pausa a fila depois de 15 falhas seguidas. O console mostra "último webhook recebido em" por provedor e a
    conciliação diária (CC-RN-20) cobre o buraco. Com assinatura não final e nenhum webhook há mais de
    `TAXIFY_BILLING_WEBHOOK_SILENCE_HOURS` (padrão 48), alerta ao admin da plataforma.
  - Restrição por IP no Caddy é **opcional** e fica fora do go-live: a lista oficial do Asaas mudou em 2024 e o sandbox
    usa IPs extras; errar a lista derruba a liberação. Se o Tony quiser, o devops confere a lista na página oficial no
    dia (seção 16) e aplica só em `/taxify-service/api/v1/webhooks/payments/asaas`.

### 6.5 Custo, console, NFS-e e segurança

- **AS-RN-23 Dinheiro.** `BigDecimal`, escala 2, `HALF_UP` (CC-RN-01c). O valor enviado ao Asaas é exatamente o
  calculado pelo Taxify e gravado com a memória (CC-RN-01d). Parcelado: o Asaas divide o total; o Taxify grava o total e
  o número de parcelas e mostra o valor da parcela **lido do Asaas** (não recalcula a divisão).
- **AS-RN-24 Tarifa estimada no console** (só admin da plataforma, nunca para o escritório). Por fatura, a partir de
  `TAXIFY_PAYMENT_ASAAS_FEES` (texto configurável, padrão vazio = não mostra), com a memória:
  - Pix/boleto: tarifa fixa. Ex. (tarifa informada R$ 1,99): fatura R$ 123,45 → líquido estimado R$ 121,46.
  - Cartão à vista: fixa + %. Ex. (R$ 0,49 + 2,99%): 123,45 × 0,0299 = 3,691155 → 3,69; + 0,49 = R$ 4,18; líquido
    R$ 119,27.
  - Parcelado: só %. Ex. (3,99% na faixa de 7 a 12x): 1.333,26 × 0,0399 = 53,197074 → R$ 53,20.
  - Quando o Asaas informar o líquido (`netValue`) na cobrança, o console mostra o **real** ao lado da estimativa.
- **AS-RN-25 NFS-e da CS Hub.** Depende da P-AS-07. Se for pelo Asaas:
  - a configuração fiscal (dados da T-09) é feita **no painel do Asaas** pelo Tony/contador; o Taxify não grava nem
    exibe inscrição, senha da prefeitura ou certificado da CS Hub;
  - a emissão automática por assinatura é ligada pelo adaptador (`POST /v3/subscriptions/{id}/invoiceSettings`) com os
    parâmetros de `TAXIFY_PAYMENT_ASAAS_NFSE_*` definidos pelo contador; o momento da emissão (na confirmação do
    pagamento é o que recomendo) é do contador;
  - o Taxify só reflete `INVOICE_*` em `platform_invoices.nfse_status`/`nfse_number` e mostra no console e no
    "Faturas" do escritório (número e link do PDF do Asaas);
  - **nenhuma regra fiscal** (código de serviço, alíquota de ISS, retenção, IBS/CBS) é definida nesta spec. Se a
    prefeitura de Caruaru não for atendida pelo Asaas (nem pelo Portal Nacional), a emissão segue o processo atual
    da CS Hub com a lista de faturas pagas do console.
- **AS-RN-26 Segredos e LGPD.** Chave, token do webhook e URL base só por variável de ambiente (CC-RN-24). Nada de
  cartão no Taxify (CC-RN-07, teste-guarda). Ao Asaas vão só os dados do pagador (AS-RN-10) e a descrição "Taxify –
  {plano} – {ciclo}" (sem nome de cliente do escritório). O Asaas é suboperador e entra na política (P-CC-11).
- **AS-RN-27 Isolamento.** `/billing-taxify/**` opera só no escritório do usuário logado; id de checkout, fatura ou
  pagador de outro escritório responde **404** (nunca 403). Webhook roda em contexto de sistema e só altera o escritório
  dono da assinatura achada pelo id externo.
- **AS-RN-28 Desligado por padrão.** Nada fala com o Asaas sem `TAXIFY_PAYMENT_GATEWAY=ASAAS` **e**
  `TAXIFY_BILLING_CHECKOUT_ENABLED=true`. Régua (`TAXIFY_BILLING_DUNNING_ENABLED`) e conciliação
  (`TAXIFY_BILLING_RECONCILE_ENABLED`) nascem `false`. Ligar na EC2: só com aprovação do Tony. Ordem de ligar: sandbox
  inteiro → produção com conciliação → checkout → régua (a régua só com a conciliação ligada, CC seção 14).

---

## 7. Fluxos ponta a ponta

**Fim do teste → contratação → liberação**
1. D-3/D-1/D0: e-mails do teste com link `/assinatura`. D+1: BLOCKED/`TRIAL_EXPIRED`, rotinas paradas, e-mail.
2. ADMIN abre `/assinatura` → escolhe plano, ciclo e forma → confere o pagador → aceita os termos de assinatura →
   "Ir para o pagamento".
3. `POST /billing-taxify/checkout` → `paymentUrl` → navegador vai para a página do Asaas (checkout de cartão ou fatura
   Pix/boleto).
4. Pagamento → webhook `PAYMENT_CONFIRMED`/`RECEIVED` (ou `CHECKOUT_PAID`) → worker consulta a API → assinatura ACTIVE,
   escritório ACTIVE, recuperação dos meses parados agendada, e-mail `REACTIVATED` se estava bloqueado.
5. Tela `/assinatura/retorno` consulta o **Taxify** a cada 3 s por até 2 min. Boleto: "o acesso volta quando o banco
   confirmar".

**Atraso → aviso → carência → bloqueio → reativação** (CC-RN-16 a 18)
1. Vencimento sem pagamento → `PAYMENT_OVERDUE` → PAST_DUE (acesso total, faixa com "Pagar agora" = `invoiceUrl`).
2. E-mails `OVERDUE_D1`, `BLOCK_SOON`; no dia `paid_through + C + 1` → BLOCKED/`NON_PAYMENT` (só com a régua ligada).
3. Pagou (qualquer dia) → ACTIVE em < 10 min, recuperação agendada, e-mail `REACTIVATED`.

**Cancelamento** (CC-RN-19 + AS-RN-17): acesso até `paid_through`, Asaas `INACTIVE`, pendentes futuras removidas,
vencidas mantidas; depois CANCELED (somente leitura).

**Troca de plano** (AS-RN-19): mesmo ciclo/forma → `PUT` de valor no próximo período; mudança de ciclo/forma → nova
contratação com 1º vencimento `paid_through + 1`.

**Troca de gateway** (AS-RN-05): provedor novo ativo para novas vendas; antigos seguem; migração por link de adesão.

---

## 8. Contrato da API

Base `/taxify-service/api/v1`. Erro no formato `{timestamp, status, code, message, details}`, campos extras no topo.
Valem as rotas da seção 6 da spec agnóstica, com estes acréscimos e mudanças:

| Método e rota | Quem | Corpo / parâmetros | Resposta |
|---|---|---|---|
| `GET /billing-taxify` | Usuário do escritório | — | Igual à CC + `payer: {type, name, documentMasked, emailMasked, missing[]} \| null`, `subscription.method` (`CARD`\|`PIX_BOLETO`), `subscription.installments`, `subscription.openInvoice: {id, dueDate, amount, status} \| null`, `methods[]`, `maxInstallments`, `payerPersonEnabled` |
| `PUT /billing-taxify/payer` | ADMIN | `{type: FIRM\|OTHER_COMPANY\|PERSON, name?, document?, email?, phone?}` (com `FIRM` só `type`) | `payer`; 400 `error.billing.payer.*`; vale da próxima cobrança |
| `POST /billing-taxify/checkout` | ADMIN, `Idempotency-Key` | `{planId, cycle: MONTHLY\|ANNUAL, method: CARD\|PIX_BOLETO, installments?}` | `{checkoutId, paymentUrl, expiresAt, method}`; codes da CC-RN-09 + 400 `error.billing.method.unavailable`, 400 `error.billing.installments.invalid` |
| `GET /billing-taxify/checkouts/{id}` | Usuário do escritório | — | `{id, status, subscriptionStatus, firmStatus, readOnly, method}`; 404 |
| `GET /billing-taxify/invoices` | ADMIN | `page` (0), `size` (20, máx. 100); ordem `dueDate desc, id desc` | Página `{id, periodStart, periodEnd, dueDate, amount, status, method, installmentNumber?, installmentCount?, paidAt, paymentUrl (só se PENDING/OVERDUE), nfseStatus, nfseNumber}` |
| `POST /billing-taxify/invoices/{id}/pay` | ADMIN | — | `{paymentUrl}` (relido do gateway); 409 `error.billing.invoice.not.payable` |
| `POST /billing-taxify/change-plan` | ADMIN | `{planId, cycle, method}` | `{effectiveOn, requiresNewPayment, paymentUrl?, pixAutomaticReset}`; codes da CC + 409 `error.billing.change.at.renewal` |
| `POST /billing-taxify/change-card` | ADMIN | — | `{paymentUrl, effectiveOn}` (AS-RN-20); 409 `error.billing.subscription.not.card` |
| `POST /billing-taxify/cancel` | ADMIN | `{confirm: true}` | `{cancelEffectiveOn, overdueInvoices}` |
| `POST /webhooks/payments/{provider}` | Público | Corpo do provedor | 200; 401 `error.webhook.unauthorized`; 404 (provedor fora de `TAXIFY_PAYMENT_GATEWAYS_ACTIVE`); 413 |
| `GET /platform/billing/subscriptions` | `@PlatformAdminOnly` | `status?`, `provider?`, `search?` (nome do escritório), `page`, `size` (20, máx. 100); ordem `paidThrough asc, firmName asc` | Página `{firmId, firmName, planName, cycle, method, amount, status, paidThrough, provider, pixAutomatic?, migrationPending}` |
| `GET /platform/firms/{id}/billing` | `@PlatformAdminOnly` | — | Assinatura(s), pagador mascarado, 20 últimas faturas com `estimatedFee`, `netAmount`, `feeMemory[]`, eventos |
| `GET /platform/billing/health` | `@PlatformAdminOnly` | — | `[{provider, active, newSales, lastWebhookAt, failedEvents, lastReconcile: {at, checked, corrected, failed}}]` |
| `POST /platform/billing/migrations` | `@PlatformAdminOnly` | `{fromProvider, firmIds?: [uuid], reason}` (sem lista = todos os ACTIVE do provedor) | `{created, skipped: [{firmId, reason}]}`; 409 `error.platform.billing.provider.inactive` |

Codes novos (texto pt):

| Status | Code | Texto |
|---|---|---|
| 400 | `error.billing.method.unavailable` | "Esta forma de pagamento não está disponível." |
| 400 | `error.billing.installments.invalid` | "Parcelamento disponível só no plano anual, no cartão, em até {max}x." |
| 400 | `error.billing.payer.document.invalid` | "CPF ou CNPJ inválido." |
| 400 | `error.billing.payer.email.invalid` | "Informe um e-mail válido para o pagador." |
| 400 | `error.billing.payer.phone.invalid` | "Informe o telefone com DDD." |
| 400 | `error.billing.payer.type.invalid` | "Tipo de pagador não disponível." |
| 409 | `error.billing.invoice.not.payable` | "Esta fatura não está em aberto." |
| 409 | `error.billing.change.at.renewal` | "No plano anual parcelado, a troca vale na renovação." |
| 409 | `error.billing.subscription.not.card` | "A assinatura não é no cartão." |
| 409 | `error.platform.billing.provider.inactive` | "O provedor de destino não está ativo." |

## 9. Modelo de dados

Migrations **provisórias** `V91_30` a `V91_36` (a última no código hoje é `V91_26`; conferir na hora, outras specs
reservaram números). Todas as tabelas são pequenas (uma linha por escritório, faturas na casa de milhares por ano);
nenhuma mexe em tabela grande. As tabelas da seção 9 da spec agnóstica valem, com **`gateway` renomeado para
`provider`** e estas mudanças:

| Tabela | Mudança | Índices |
|---|---|---|
| `billing_payers` (nova) | `id`, `accounting_firm_id`, `provider`, `external_id` (nulo até criar), `type` (FIRM/OTHER_COMPANY/PERSON), `name` (150), `document` (14, dígitos), `email` (300), `phone` (11), `synced_at`, auditoria. Substitui `billing_gateway_customers` | único (`provider`, `accounting_firm_id`); único (`provider`, `external_id`) |
| `billing_subscriptions` | + `provider`, `external_id`, `method` (CARD/PIX_BOLETO), `installments` (nulo), `payer_id`, `migrated_from_id`, `external_state` (texto curto normalizado, para o console) | único (`provider`, `external_id`); demais da CC |
| `billing_checkouts` | + `provider`, `external_id`, `kind` (HOSTED_CHECKOUT/SUBSCRIPTION_INVOICE), `method`, `installments`, `status` ganha `UNCERTAIN` | único (`accounting_firm_id`, `idempotency_key`); (`status`, `created_date`) |
| `platform_invoices` | + `provider`, `external_id`, `installment_number`, `installment_count`, `net_amount decimal(15,2) null` (lido do gateway), `estimated_fee decimal(15,2) null`, `nfse_status`, `nfse_number`, `nfse_external_id` | único (`provider`, `external_id`); (`accounting_firm_id`, `due_date`) |
| `payment_webhook_events` | `gateway` → `provider`; + `internal_kind` | único (`provider`, `event_id`); (`status`, `next_attempt_at`) |
| `firm_subscriptions` | remove `gateway_customer_id`, `gateway_subscription_id` (V58, sem uso; a migration confere que estão nulas e falha se não); `source` MANUAL/GATEWAY | — |
| `firm_notifications` (+tipos) | `ANNUAL_RENEWAL_D30`, `ANNUAL_RENEWAL_D7`, `ANNUAL_RENEWAL_D1` | já tem o único |
| `firm_subscription_events` (+tipos) | `PAYER_CHANGED`, `PROVIDER_MIGRATED`, `PAYMENT_FAILED`, `DUPLICATE_EXTERNAL` | — |
| `terms_acceptances` | `kind` SIGNUP/SUBSCRIPTION (CC) | — |

Nenhum valor de enum do Asaas é gravado fora de `payment_webhook_events.event_type` (texto do provedor, necessário
para diagnóstico; o corpo continua **não** gravado).

## 10. Variáveis de ambiente

| Variável | Padrão | Quem liga | Efeito |
|---|---|---|---|
| `TAXIFY_PAYMENT_GATEWAY` | `NONE` | Tony | Provedor das novas contratações |
| `TAXIFY_PAYMENT_GATEWAYS_ACTIVE` | igual ao de cima | Tony | Provedores em operação (AS-RN-03) |
| `TAXIFY_BILLING_CHECKOUT_ENABLED` | `false` | Tony | Liga o pagamento (desligado = pedido de contratação) |
| `TAXIFY_PAYMENT_ASAAS_BASE_URL` | vazio | Devops | URL do sandbox ou de produção (AS-RN-06) |
| `TAXIFY_PAYMENT_ASAAS_API_KEY` | vazio | Devops com ok do Tony | Chave (`$aact_hmlg_` ou `$aact_prod_`) |
| `TAXIFY_PAYMENT_ASAAS_WEBHOOK_TOKEN` / `_PREVIOUS` | vazio | Devops | Token do webhook e o da rotação |
| `TAXIFY_PAYMENT_ASAAS_CHECKOUT_MINUTES` | `1440` | — | Validade do checkout de cartão (10 a 1440) |
| `TAXIFY_PAYMENT_ASAAS_MAX_CONCURRENCY` | `4` | — | Chamadas simultâneas por instância |
| `TAXIFY_PAYMENT_ASAAS_PIX_AUTOMATIC` | `OPTIONAL` | Tony | `OPTIONAL` ou `DISABLED` |
| `TAXIFY_PAYMENT_ASAAS_FEES` | vazio | Tony | Tarifas para a estimativa (AS-RN-24) |
| `TAXIFY_PAYMENT_ASAAS_NFSE_ENABLED` | `false` | Tony | Liga a emissão automática por assinatura (P-AS-07) |
| `TAXIFY_PAYMENT_ASAAS_NFSE_*` | vazio | Contador da CS Hub | Parâmetros da nota (só se ligada) |
| `TAXIFY_BILLING_METHODS` | vazio | Tony | `PIX`, `BOLETO`, `CARD` |
| `TAXIFY_BILLING_MAX_INSTALLMENTS` | `12` | Tony | Teto do parcelado anual |
| `TAXIFY_BILLING_PAYER_PERSON_ENABLED` | `false` | Tony, depois da P-AS-05 | Pagador PF |
| `TAXIFY_BILLING_ANNUAL_RENEWAL_NOTICE_DAYS` | `30` | — | AS-RN-18 |
| `TAXIFY_BILLING_WEBHOOK_SILENCE_HOURS` | `48` | — | AS-RN-22 |
| `TAXIFY_PAYMENT_FAKE_ALLOWED` / `_FAKE_SECRET` | `false` / vazio | Dev/QA (nunca EC2) | FAKE (CC-RN-06) |
| Régua, carência, conciliação | ver seção 8 da CC | Tony | `TAXIFY_BILLING_GRACE_DAYS` **sem padrão** (P-AS-02) |

## 11. Logs (só ids e contagens)

Os da CC seção 10, com `provider=` no lugar de `gateway=`, mais: `billing.asaas.call op= status= ms=` (sem corpo, sem
URL com query), `billing.asaas.rate_limited resetIn=`, `billing.asaas.uncertain checkout=`,
`billing.webhook.translated provider= kind= ignored=`, `billing.provider.migration firm= from= to= result=`,
`billing.payer.changed firm= type=`. **Nunca**: chave, token, corpo do webhook, `paymentUrl`/`invoiceUrl`, CPF, CNPJ,
nome do pagador, e-mail, telefone, valor, mensagem do Asaas.

---

## 12. Critérios de aceite

| # | RN | Dado / Quando / Então |
|---|---|---|
| CA-AS-01 | AS-RN-01, 02, 04 | Dado o FAKE e o Asaas (com o servidor HTTP simulado do Asaas), quando a **mesma suíte de fluxo** roda nos dois (contratar, confirmar, atrasar, bloquear, pagar, reativar, trocar plano, cancelar, estornar), então todas as asserções do domínio passam sem nenhum `if` por provedor fora dos adaptadores |
| CA-AS-02 | AS-RN-02 | Quando o teste-guarda varre o código fora de `…payment.asaas`, então não há import do adaptador nem o texto `asaas` (exceto configuração e registry), e nenhum DTO do front tem campo do Asaas |
| CA-AS-03 | AS-RN-03 | Dado assinaturas `ASAAS` ativas e `TAXIFY_PAYMENT_GATEWAY=FAKE` com `GATEWAYS_ACTIVE=FAKE,ASAAS`, quando chega webhook do Asaas, então é processado; quando `GATEWAYS_ACTIVE=FAKE`, então a aplicação não sobe |
| CA-AS-04 | AS-RN-05 | Dado um escritório ACTIVE no provedor A com `paid_through = 2027-03-14`, quando o admin migra para B e o pagador completa o link, então a nova assinatura vence em 2027-03-15, a antiga fica inativa sem apagar cobrança vencida, e nenhum período é cobrado duas vezes |
| CA-AS-05 | AS-RN-06 | Dado chave `$aact_prod_` com URL de sandbox, quando a aplicação sobe, então falha com mensagem sem a chave |
| CA-AS-06 | AS-RN-07 | Dado timeout na criação da assinatura, quando o ADMIN clica de novo com a mesma chave, então o Taxify consulta por `externalReference`, adota a que existe e não cria outra |
| CA-AS-07 | AS-RN-09, 11 | Dado mensal + cartão, então o Asaas recebe um checkout `RECURRENT`/`CREDIT_CARD`; dado mensal + Pix/boleto, então recebe uma assinatura `UNDEFINED` e o front recebe a fatura da 1ª cobrança; dado anual + 12x, então recebe checkout `INSTALLMENT` com máximo 12. Em nenhum caso o Taxify recebe dado de cartão |
| CA-AS-08 | AS-RN-10 | Dado pagador `PERSON` com a chave desligada, então 400 `error.billing.payer.type.invalid`; ligada e CPF válido, então o cliente no gateway leva só nome, CPF, e-mail e telefone, e a resposta mostra o CPF mascarado |
| CA-AS-09 | AS-RN-12 | Dado `PAYMENT_CONFIRMED` e depois `PAYMENT_RECEIVED` da mesma cobrança, então 1 liberação e 1 evento `PAYMENT_CONFIRMED` na trilha |
| CA-AS-10 | AS-RN-14 | Dado teste até 2026-12-09 e contratação em 2026-12-05 por Pix, então o 1º vencimento é 2026-12-10; pago em 2026-12-05, o escritório fica ACTIVE no mesmo dia e `paid_through = 2027-01-09` |
| CA-AS-11 | AS-RN-17 | Dado uma cobrança OVERDUE e outra PENDING futura, quando o ADMIN cancela, então a assinatura fica inativa no gateway, a futura é removida e a vencida continua |
| CA-AS-12 | AS-RN-21 | Dado `asaas-access-token` errado, então 401 e nada gravado; dado o mesmo `evt_` 3 vezes, então 3 × 200 e 1 aplicação; dado `PAYMENT_BANK_SLIP_VIEWED`, então linha `IGNORED` e nada muda |
| CA-AS-13 | AS-RN-21 | Dado um webhook "pago" cujo `fetchPayment` diz `PENDING`, então a fatura fica PENDING |
| CA-AS-14 | AS-RN-15, 19 | Dado mensal Pix com Pix Automático, quando o ADMIN troca de plano, então a tela avisou da nova autorização e o acesso não depende dela |
| CA-AS-15 | AS-RN-26 | Dado o fluxo completo no sandbox, quando o QA varre os logs, então nenhuma linha tem chave, token, CPF, CNPJ, e-mail, valor, URL de pagamento ou texto do Asaas |
| CA-AS-16 | AS-RN-27 | Dado usuário do escritório A, quando pede fatura, checkout ou `/pay` de B, então 404 |
| CA-AS-17 | AS-RN-28 | Dado as variáveis padrão, quando qualquer fluxo roda, então nenhuma chamada HTTP sai para o Asaas (mock verifica) e o botão final continua "Solicitar contratação" |
| CA-AS-18 | AS-RN-18 | Dado anual parcelado com `paid_through = 2027-12-09`, então e-mails em 2027-11-09, 2027-12-02 e 2027-12-08 às 09:00 de Recife, um de cada, também com duas instâncias |
| CA-AS-19 | AS-RN-24 | Dado `TAXIFY_PAYMENT_ASAAS_FEES` vazio, então o console não mostra tarifa; preenchido, mostra a estimativa com a memória e o líquido real quando houver |

## 13. Casos de teste (dados fictícios)

Escritório "Contábil Exemplo Ltda", CNPJ 11.222.333/0001-81, ADMIN `admin@exemplo.test`; pagador PF fictício
CPF 123.456.789-09, `pagador@exemplo.test`. Plano "Faixa Teste" R$ 123,45 mensal, anual com 10% = R$ 1.333,26.

| # | Cenário | Esperado | RN |
|---|---|---|---|
| CT-AS-01 | Suíte de fluxo parametrizada por provedor (FAKE, Asaas simulado) | Mesmo resultado nos dois | AS-RN-01 |
| CT-AS-02 | Mensal cartão, contratado bloqueado em 2027-01-31 | `nextDueDate = 2027-01-31`; `CHECKOUT_PAID` + `PAYMENT_CONFIRMED` → ACTIVE; períodos 01-31→02-27, 02-28→03-30 | AS-RN-09, 14, CC-RN-15 |
| CT-AS-03 | Mensal Pix/boleto no teste (teste até 2026-12-09, contratado 2026-12-05) | `nextDueDate = 2026-12-10`; pagou em 12-05 → ACTIVE em 12-05; não pagou → BLOCKED/`TRIAL_EXPIRED` em 12-10 até pagar | AS-RN-14 |
| CT-AS-04 | Mensal cartão no teste, cartão recusado em 2026-12-10 | 3 tentativas (Asaas); `PAYMENT_FAILED`/`OVERDUE`; escritório BLOCKED/`TRIAL_EXPIRED`; faixa "pagamento recusado" | AS-RN-14, 20 |
| CT-AS-05 | Anual 12x, 1ª parcela confirmada em 2027-02-01 | ACTIVE; `paid_through = 2028-01-31`; 12 faturas com `installmentNumber` 1..12; valor da parcela lido do Asaas | AS-RN-12, 23 |
| CT-AS-06 | Anual Pix com desconto | Assinatura `YEARLY` R$ 1.333,26; campo de desconto do Asaas **não** enviado | AS-RN-09 |
| CT-AS-07 | Timeout na criação, chave de idempotência repetida | `UNCERTAIN` → `findByExternalRef` acha → adota; 0 duplicadas | AS-RN-07 |
| CT-AS-08 | Duas assinaturas achadas com o mesmo `externalReference` | Mantém a mais antiga, cancela a outra, alerta `DUPLICATE_EXTERNAL` | AS-RN-07 |
| CT-AS-09 | 429 com `RateLimit-Reset: 30` | Sem retry imediato; nova tentativa ≥ 30 s; log sem corpo | AS-RN-08 |
| CT-AS-10 | Webhook: token ausente / errado / anterior (rotação) | 401 / 401 / 200 | AS-RN-21 |
| CT-AS-11 | Mesmo `evt_` nas duas instâncias no mesmo ms | 1 linha, 2 × 200, 1 aplicação | AS-RN-21 |
| CT-AS-12 | `PAYMENT_OVERDUE` chega depois de `PAYMENT_RECEIVED` | Estado final PAID (API) | AS-RN-04 |
| CT-AS-13 | Evento de tipo desconhecido `PAYMENT_FOO` | `IGNORED`, 200 | AS-RN-21 |
| CT-AS-14 | Estado desconhecido na API | `UNKNOWN`, acesso não muda, alerta | AS-RN-21 |
| CT-AS-15 | Cancelamento com 1 OVERDUE (2027-02-28) e 1 PENDING (2027-03-30), `paid_through = 2027-02-27` | `INACTIVE`; PENDING 03-30 removida; OVERDUE mantida; acesso pela régua | AS-RN-17 |
| CT-AS-16 | Troca de valor mensal com Pix Automático ativo | `PUT` de valor sem `updatePendingPayments` em período já iniciado; aviso de nova autorização | AS-RN-15, 19 |
| CT-AS-17 | Troca mensal cartão → anual Pix, `paid_through = 2027-04-09` | Nova assinatura com vencimento 2027-04-10; antiga cancelada só depois da confirmação | AS-RN-19 |
| CT-AS-18 | Migração A→B, pagador não completa até `paid_through` | Antiga segue cobrando; console "migração pendente"; régua normal | AS-RN-05 |
| CT-AS-19 | Pagador PF: CPF 123.456.789-00 (dígito errado) | 400 `error.billing.payer.document.invalid` | AS-RN-10 |
| CT-AS-20 | Troca de pagador com fatura já gerada | Fatura atual não muda; próxima no novo pagador | AS-RN-10 |
| CT-AS-21 | Startup: `$aact_hmlg_` + URL de produção; `ASAAS` sem chave; FAKE sem `FAKE_ALLOWED` | Não sobe nos três | AS-RN-06, CC-RN-06 |
| CT-AS-22 | Virada de fuso: `paid_through = 2027-02-27`, relógio 2027-02-28 02:59 UTC | ACTIVE (23:59 de Recife); 03:00 UTC → PAST_DUE | CC-RN-16 |
| CT-AS-23 | Escritório A pede `/billing-taxify/invoices/{id de B}/pay` | 404 | AS-RN-27 |
| CT-AS-24 | Escritório bloqueado: `POST /billing-taxify/checkout` e `POST /companies` | Checkout passa; `/companies` 403 `error.firm.access.blocked` | F1-RN-08 |
| CT-AS-25 | Tarifas: R$ 123,45 cartão (0,49 + 2,99%) e R$ 1.333,26 em 12x (3,99%) | R$ 4,18 e R$ 53,20 | AS-RN-24 |
| CT-AS-26 | Sem webhook há 49 h com assinatura ativa | Alerta ao admin da plataforma, 1 por dia | AS-RN-22 |
| CT-AS-27 | Varredura de log após o sandbox ponta a ponta | Nada sensível | AS-RN-26 |

**Sandbox ponta a ponta (Q-AS-03):** no sandbox do Asaas, confirmar pagamentos pela ação de simulação do próprio
sandbox (painel ou API de sandbox; D-AS-05), passando pelo webhook real publicado no ambiente de teste.

## 14. Tarefas por agente

Ordem: backend primeiro (contrato da seção 8 já fecha o front, que pode correr em paralelo a partir da B-AS-03).

| # | Tarefa | Tamanho | Depende |
|---|---|---|---|
| B-AS-01 | Porta `PaymentGateway` (AS-RN-01), eventos internos (AS-RN-04), registry multi-provedor e validação no startup (AS-RN-03, 06), teste-guarda de neutralidade (AS-RN-02) | M | — |
| B-AS-02 | Migrations da seção 9 (com `provider`/`external_id`), remoção das colunas V58 com conferência | M | B-AS-01 |
| B-AS-03 | Adaptador FAKE completo (cartão, Pix/boleto, parcelado, simulações) e **suíte de fluxo parametrizada por provedor** (CA-AS-01) | M | B-AS-01 |
| B-AS-04 | Pagador (`billing_payers`, `PUT /payer`, validação CPF/CNPJ, chave PF), checkout com `method`/`installments`, idempotência local + `UNCERTAIN` (AS-RN-07, 10, 11, 14) | G | B-AS-02 |
| B-AS-05 | Webhook genérico por provedor, `payment_webhook_events`, worker com reserva, aplicação de estado, liberação, recuperação, ramo `GATEWAY` em `FirmAccessRules` (CC-RN-11 a 13, AS-RN-12, 13) | G | B-AS-02 |
| B-AS-06 | Régua, adiamento, renovação do anual, conciliação diária, troca de plano, troca de cartão, cancelamento, estorno/chargeback (CC-RN-16 a 21, AS-RN-17 a 20) | G | B-AS-05 |
| B-AS-07 | **Adaptador Asaas**: cliente HTTP (headers, timeouts, concorrência, 429), customers, subscriptions, checkouts, payments, cancelamento seguro, `externalReference`, tradução de eventos e estados, testes contra servidor HTTP simulado (WireMock) com payloads **escritos por nós** a partir da documentação | G | B-AS-01, 03 |
| B-AS-08 | Console: assinaturas, detalhe com tarifa estimada, saúde do webhook, migração entre provedores (AS-RN-05, 22, 24) | M | B-AS-06 |
| B-AS-09 | NFS-e pelo Asaas: `invoiceSettings`, eventos `INVOICE_*`, colunas da fatura (AS-RN-25). **Só depois da P-AS-07** | P | B-AS-07 |
| F-AS-01 | `/assinatura`: ciclo, forma (cartão / Pix ou boleto), parcelas no anual cartão, pagador (escritório / outro CNPJ / CPF), aceite dos termos, "Ir para o pagamento" (redireciona para `paymentUrl`) | M | contrato |
| F-AS-02 | `/assinatura/retorno`, "Faturas" (paginado, "Pagar agora", NFS-e), troca de plano com aviso do Pix Automático, trocar cartão, cancelar | M | F-AS-01 |
| F-AS-03 | Faixa PAST_DUE com "Pagar agora"; faixa de cartão recusado; checkout FAKE só com FAKE | P | F-AS-02 |
| F-AS-04 | Console: assinaturas, detalhe com tarifas, saúde dos provedores, migração | M | B-AS-08 |
| Q-AS-01 | CT-AS-01 a 14 e 19 a 25 com FAKE e Asaas simulado; CA-AS-01 a 17 | M | B-AS-01..07 |
| Q-AS-02 | Concorrência (duas instâncias), fuso, isolamento, bloqueado, varredura de logs | M | Q-AS-01 |
| Q-AS-03 | Ponta a ponta no **sandbox** do Asaas (cartão de teste, Pix, boleto, parcelado, atraso, cancelamento) + verificações D-AS-01 a 06 | M | B-AS-07, devops D-01 |
| D-01 (devops) | Ambiente de teste: `.env` com chave e token do sandbox, webhook cadastrado no sandbox apontando para o ambiente de teste | P | T-02, T-03 |
| D-02 (devops) | Produção (só com aprovação do Tony): chave e token no `.env` da EC2, webhook cadastrado (eventos, não sequencial, e-mail T-07), conferir que `/taxify-service/api/v1/webhooks/payments/asaas` responde 401 sem token pelo domínio público, backup antes, ligar na ordem da AS-RN-28 | P | Go-live |

**Tamanho total:** cerca de **4 a 5 semanas** de dev (Entregas 2 e 3 da spec agnóstica, que ainda não existem, são a
maior parte: ~3 semanas; adaptador Asaas + migração de provedor ~1 a 1,5 semana; front ~1 semana em paralelo), mais
homologação no sandbox e o tempo de aprovação da conta Asaas.

## 15. Riscos, pré-requisitos e fora do escopo

**Riscos**
- **Webhook sem assinatura do corpo** (só token estático): mitigado pela consulta à API antes de aplicar e pela
  conciliação.
- **Fila do webhook pausada** depois de 15 falhas: escritório pago sem liberação. Mitigado pela conciliação diária, pelo
  alerta de silêncio e pelo e-mail do Asaas (T-07). A régua só liga com a conciliação ligada.
- **`DELETE` de assinatura apagando dívida**: evitado pela AS-RN-17.
- **Trocar valor/ciclo cancela o Pix Automático**: aviso na tela (AS-RN-15).
- **Cartão do Asaas não é portável** numa troca de gateway: o pagador recadastra (AS-RN-05).
- **Boleto compensando depois do vencimento** (até 3 dias úteis): carência precisa cobrir (P-AS-02).
- **CPF do pagador PF** é dado pessoal novo: só com a política atualizada (P-AS-05).
- **Itens não confirmados na documentação** (verificar no sandbox antes do merge da B-AS-07):
  - D-AS-01: a assinatura criada pelo Checkout herda o `externalReference`? (vínculo, AS-RN-13);
  - D-AS-02: `UNDEFINED` oferece Pix **e** boleto na fatura, e pagar com cartão nela não vira recorrência;
  - D-AS-03: como o Asaas trata vencimento nos dias 29 a 31;
  - D-AS-04: pagar a fatura vencida com outro cartão atualiza o cartão da recorrência?
  - D-AS-05: como simular confirmação, atraso e estorno no sandbox;
  - D-AS-06: o Checkout `RECURRENT` aceita Pix (se sim, o mensal Pix pode também usar checkout; não muda o contrato).

**Pré-requisitos de go-live:** T-01 a T-11; P-AS-01, 02, 07 e P-CC-11 decididas; Q-AS-03 aprovado; SES fora do sandbox
para os e-mails da régua (ou destinatários na allowlist).

**Fora do escopo:** checkout transparente/tokenização no Taxify; cupom; split; negativação; antecipação de recebíveis
(é decisão financeira no painel do Asaas); cobrança por uso; vários pagadores por escritório; migração automática de
cartão entre gateways; restrição de IP no go-live; NFS-e emitida pelo próprio Taxify (o módulo de NFS-e do Taxify é de
**captura** de notas dos clientes, não de emissão).

## 16. Perguntas em aberto

**Bloqueiam ligar (não bloqueiam o código):**

| # | Pergunta | Opções | Recomendação | Impacto se diferente | Bloqueia |
|---|---|---|---|---|---|
| P-AS-01 | Preços `FINAL` (era P-CC-01) | Os provisórios do catálogo / outros | Publicar `FINAL` só depois de 2 a 3 vendas manuais com o preço provisório | Sem `FINAL` o checkout recusa | Ligar o checkout |
| P-AS-02 | Carência `C` antes do bloqueio por inadimplência (P-CC-04) | 3, 5, 7, 10 dias | **7 dias corridos** (cobre boleto, que compensa em até 3 dias úteis, mais um fim de semana) e sem cancelamento automático | Menos que 5 bloqueia quem pagou boleto | Ligar a régua |
| P-AS-07 | NFS-e da CS Hub (P-CC-09) | (a) Asaas emite automaticamente por assinatura; (b) processo atual da CS Hub | **(a), se o Asaas atender Caruaru** (direto ou pelo Portal Nacional; o contador confere em "opções municipais" do painel) e se o custo por nota for aceitável; senão (b). Código, alíquota, retenções e IBS/CBS são do contador | (b) = trabalho manual por venda | Go-live da venda |
| P-AS-05 | CPF de pagador PF na política de privacidade | Aceitar PF já / só PJ no início | **Só PJ no início** (escritório ou outro CNPJ), PF quando a política estiver publicada (chave `TAXIFY_BILLING_PAYER_PERSON_ENABLED`) | PF sem política = risco LGPD | Ligar o PF |

**Com recomendação aceitável (não bloqueiam):**

| # | Pergunta | Recomendação | Impacto se diferente |
|---|---|---|---|
| P-AS-03 | Desconto do anual à vista | 10% (Essencial/Escritório) e 15% (Profissional/Corporativo), como no catálogo provisório; o desconto vai no valor, nunca no campo de desconto do Asaas | Outro valor = só editar a versão do plano |
| P-AS-04 | Anual em 12x: quem paga a tarifa do parcelado (3,49%/3,99%) | **A CS Hub absorve** e o 12x é **sem** o desconto anual (preço = 12 × mensal); o desconto fica só no à vista | Repassar ao cliente exige juros no checkout e texto nos termos |
| P-AS-06 | Contratar no teste: cobrar já ou no fim do teste | Vencimento no dia seguinte ao fim do teste, com pagamento antecipado possível (AS-RN-14) | "Cobrar já" desalinha os vencimentos do período |
| P-AS-08 | Antecedência da geração das cobranças no Asaas | 7 dias | 40 dias = faturas muito antes, confunde o cliente |
| P-AS-09 | Notificações do Asaas ao pagador | Só e-mail (SMS/WhatsApp desligados) | SMS/WhatsApp podem gerar custo por envio |
| P-AS-10 | Multa e juros por atraso (P-CC-05) | Não cobrar no início | Cobrar = configurar na assinatura e citar nos termos |
| P-AS-11 | Pix Automático | Oferecer (`OPTIONAL`) | `DISABLED` = cliente paga fatura todo mês |
| P-AS-12 | Restrição de IP do webhook no Caddy | Não no go-live; reavaliar depois de 1 mês estável | Lista errada derruba liberações |

## 17. Fontes consultadas (documentação oficial do Asaas, 2026-11-30)

- Autenticação, URLs e `User-Agent`: https://docs.asaas.com/docs/authentication-2
- Assinaturas e FAQ: https://docs.asaas.com/docs/assinaturas, https://docs.asaas.com/docs/faq-assinaturas,
  https://docs.asaas.com/docs/criando-assinatura-com-cartao-de-credito
- Asaas Checkout: https://docs.asaas.com/docs/checkout-com-assinatura-recorrente,
  https://docs.asaas.com/docs/asaas-checkout-faq, https://docs.asaas.com/docs/checkout-events
- Pix Automático em assinaturas: https://docs.asaas.com/docs/oferta-automática-de-pix-automático-em-assinaturas-via-api
- Webhooks (token, eventos, fila): https://docs.asaas.com/docs/criar-novo-webhook-pela-api,
  https://docs.asaas.com/docs/webhook-para-cobrancas,
  https://docs.asaas.com/docs/receba-eventos-do-asaas-no-seu-endpoint-de-webhook,
  https://docs.asaas.com/docs/ips-oficiais-do-asaas
- Idempotência e limites: https://docs.asaas.com/docs/retries-e-idempot%C3%AAncia,
  https://docs.asaas.com/docs/duvidas-frequentes-limites-da-api
- Notas fiscais: https://docs.asaas.com/docs/faq-de-notas-fiscais.md, https://docs.asaas.com/docs/configure-tax-information
