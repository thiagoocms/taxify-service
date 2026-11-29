# Discovery: rollout de funcionalidades pela plataforma (feature flags)

> **Tipo:** discovery (não é spec de implementação). Serve para o Tony decidir o caminho; a spec do MVP sai depois das respostas da seção 7.
> **Data:** 2026-11-29. **Prefixo das regras propostas:** `RO-`.
> **Pedido do Tony:** "no console da Plataforma eu veja todas as funcionalidades em desenvolvimento e crie filtro para quem pode ir vendo, até abrir para todos, visando que vamos ter diversas outras aplicações a partir do Taxify (por exemplo um sistema para o cliente do meu cliente, um site para o cliente do escritório acompanhar as coisas)".

## 0. Status e decisões

> **Decisões do Tony (2026-11-29):** P-RO-01 = (a) construir no Taxify (OpenFeature + OFREP); P-RO-02 = (a) a variável de ambiente continua como teto; P-RO-03 = (a) até `BETA` qualquer admin da plataforma muda pelo console; `GENERAL` (todos) e o kill switch das features marcadas "exige Tony" só com o login dele; P-RO-04 a P-RO-10 pela recomendação. Construção logo após o deploy em curso. **A spec do MVP é [2026-11-29-rollout-funcionalidades-mvp.md](2026-11-29-rollout-funcionalidades-mvp.md).**

| Item | Situação |
|---|---|
| Inventário do que existe | Feito (seção 1), conferido no código em 2026-11-29 |
| Recomendação | **Construir um módulo pequeno no Taxify** (tabelas no MySQL, avaliação em memória), com a interface no formato OpenFeature, e **não** subir Unleash/Flagsmith/GrowthBook na EC2 agora (seção 4) |
| Bloqueavam a spec do MVP | P-RO-01, P-RO-02, P-RO-03: **decididas** (quadro acima) |
| Com recomendação aceita | P-RO-04 a P-RO-10: **decididas pela recomendação** |
| Regra fiscal | Nenhuma. Não há alíquota, prazo nem cálculo nesta feature |

## 1. Estado atual: todas as chaves que ligam e desligam funcionalidade

### 1.1 Como se muda uma chave hoje
- **Backend:** as chaves são `@ConfigurationProperties` lidas na subida (`src/main/resources/application.yaml`). Não há `@RefreshScope` nem leitura dinâmica (o `pom.xml` só usa o `spring-cloud-starter-openfeign`). Na EC2 as variáveis ficam inline no compose em `/home/ec2-user`; mudar uma chave = editar o compose e recriar o container do backend (`docker compose up -d backend`), com indisponibilidade e o risco conhecido do `docker stop` travar (awslogs).
- **Frontend:** `environment.features.*` é constante de build (`taxify-front/src/environments/environment*.ts`); mudar = build, imagem nova, push e deploy.
- **Por escritório sem deploy:** só o NSU (`firm_capture_providers`, gravado pela plataforma) e a lista de escritórios de plano privado (`platform_plan_firms`).

### 1.2 Inventário

Legenda de escopo: **G** global (todos os escritórios), **E** por escritório, **C** por empresa-cliente, **U** por usuário. "Mudar exige": **R** = editar a variável e recriar o container; **B** = build e deploy do front; **D** = dado no banco, sem deploy.

**A. Lançamento de produto (candidatas naturais ao rollout)**

| Chave | O que liga | Lida no back | Lida no front | Escopo | Mudar exige |
|---|---|---|---|---|---|
| `TAXIFY_STOCK_SURVEY_ENABLED` (false) | Crédito de estoque CBS (F5a): rotina e `/reform/stock-credit/**` (404 se off) | `StockSurveyProperties`, `ReformFeaturesService` → `GET /reform/features` (`stockCredit.enabled`) | `ReformFeaturesService` (front), `reform-feature.guard.ts`, item do menu (`sidebar-menu.ts`) | G | R |
| `TAXIFY_IBSCBS_SIMULATION_ENABLED` (false) | Calculadora IBS/CBS: `POST /reform/ibs-cbs-simulations` (404 se off) | `IbsCbsSimulationProperties`, `GET /reform/features` | guard + menu | G | R |
| `TAXIFY_CAPTURE_PANEL_PLATFORM_ENABLED` (false) | Visão da plataforma do painel de captura (exceção à F1-RN-15) | `GET /firm-access` (`capturePanelPlatformEnabled`, `FirmAccessMapper`) | `firm-access.service.ts`, menu | G (só admins da plataforma) | R |
| `TAXIFY_SIEG_NSU_ENABLED` (false) **+** `firm_capture_providers` | Captura SIEG por NSU | `SiegNsuProperties`, `NsuModeService`, `NsuCaptureScheduler`; linha (SIEG, NSU) por escritório (V90_3), `parallel_until` | console `platform-firms/capture-mode` | G **e** E | R (global) + D (escritório) |
| `TAXIFY_SEFAZ_CTE_ENABLED` (true) | CT-e pela SEFAZ | `sefaz-cte` | `cte-sefaz-view.ts` ("desligada neste ambiente", pelo `enabled` do status da empresa) | G | R |
| `environment.features.nfceMenu` (true) | Item NFC-e do menu | — | `menu-context.service.ts` | G | B |
| `environment.features.cteMenu` (true) | Item CT-e do menu | — | `menu-context.service.ts` | G | B |
| `TAXIFY_SIGNUP_ENABLED` (false) + `TAXIFY_TERMS_VERSION` | Cadastro público e teste grátis | `SaasProperties` | tela pública de cadastro | G | R |
| `TAXIFY_BILLING_CHECKOUT_ENABLED` (false) + `TAXIFY_PAYMENT_GATEWAY` (NONE) | Checkout da contratação | `TaxifyBillingProperties` → `TaxifyBillingDTO.checkoutEnabled` | `/assinatura` (`plan-catalog.model.ts`) | G | R |
| `TAXIFY_PLAN_LIMITS_ENFORCED` (false) | Limites do plano recusam cadastro (409) | `SaasProperties` → `FirmAccessDTO.planLimitsEnforced` | `firm-access.model.ts` | G | R |
| `TAXIFY_PASSWORD_RESET_ENABLED` (false) | "Esqueci a senha" | `password` | tela de login | G | R |
| `TAXIFY_PENDENCY_ALERTS_ENABLED` (false) + preferência do usuário | Resumo diário de pendências ALTA | `pendency-alerts`; opt-in em `user_notification_settings` (V73), `TAXIFY_PENDENCY_ALERT_DEFAULT_ON` | `my-account` | G + U | R + D |
| `TAXIFY_TERMS_REACCEPT_ENABLED` (false) | Bloqueio até reaceite dos termos | `SaasProperties` | tratamento do 403 | G | R |
| `TAXIFY_CAPTURE_PERIOD_QUEUE_ENABLED` (false) | "Sincronizar" vira fila (resposta 202) | `capture-period` | **muda o contrato que o front espera** | G | R (e front compatível) |
| `TAXIFY_CAPTURE_PRIORITY_ENABLED` (true) | "Sincronizar agora" | `capture-priority` | painel | G | R |

**B. Operação e segurança (ficam como variável; o console no máximo mostra o estado)**

| Chave | O que liga | Escopo | Mudar exige |
|---|---|---|---|
| `FISCAL_XML_SYNC_ENABLED` (sem padrão no yaml), `FISCAL_XML_RECTIFICATION_ENABLED`, `FISCAL_XML_PURGE_ENABLED` | Rotinas SIEG, retificação, expurgo | G | R |
| `SEFAZ_DIST_ENABLED`, `SEFAZ_AUTO_CIENCIA`, `SEFAZ_DIST_UFS` (lista de UFs) | Captura SEFAZ NF-e e ciência | G (UF) | R |
| `NFSE_ADN_ENABLED`, `AUDIT_ENABLED`, `PENDENCIES_ENABLED`, `BILLING_SYNC_ENABLED`, `ACESSORIAS_SYNC_ENABLED` | Rotinas | G | R |
| `TAXIFY_ACCESS_ENABLED`, `TAXIFY_UNVERIFIED_PURGE_ENABLED`, `TAXIFY_TRIAL_NOTICE_ENABLED`, `TAXIFY_PASSWORD_RESET_PURGE_ENABLED`, `TAXIFY_CAPTURE_PRIORITY_PURGE_ENABLED`, `TAXIFY_PASSWORD_CHANGED_NOTICE_ENABLED` | Agendadores e avisos | G | R |
| `TAXIFY_SIEG_NSU_SENTINEL_COUNT_ENABLED`, `_ALERTS_EMAIL_ENABLED`, `_PARALLEL_CHECK_ENABLED`, `_READ_FAILURE_AUTO_REPROCESS` | Sub-rotinas do NSU | G | R |
| `TAXIFY_SIEG_PERIOD_CREDENTIAL_LIMITER_ENABLED`, `TAXIFY_SIEG_NFSE_COUNT_GATE` (off/shadow/on), `TAXIFY_SIEG_EVENTS_ONLY_RECENT_NOTES`, `TAXIFY_SIEG_REQUEST_LOG_ENABLED` | Economia de chamadas ao SIEG | G | R |
| `TAXIFY_CTE_LINK_ENABLED`, `TAXIFY_CTE_REPARSE_ENABLED` | Rotinas do CT-e | G | R |
| `TAXIFY_INTEGRATION_KEY_ENCRYPTION_ENABLED`, `_VALIDATION_ENABLED`, `_DECRYPT_ON_STARTUP` | Cifra da chave de integração | G | R |
| `TAXIFY_MAIL_PROVIDER`, `TAXIFY_MAIL_RECIPIENT_ALLOWLIST` | Envio de e-mail e allowlist do sandbox | G | R |

**C. Direito comercial (plano) e listas de piloto que já existem**

| Mecanismo | Onde | Escopo | Mudar exige | Observação |
|---|---|---|---|---|
| Serviços do plano da empresa (`PlanServiceEnum`: FISCAL_XML_IMPORT, SIEG/SEFAZ/NFSE_NATIONAL_INTEGRATION, SEFAZ_MANIFESTATION, INVOICE_AUDIT, REPORTS, MULTI_USER_ACCESS) | `enumerated/PlanServiceEnum.java` | C | D | Direito permanente, não rollout |
| Módulos do plano do catálogo (`PlanFeature`, kind MODULE) | `enumerated/PlanFeature.java`, V91_5 | E (pelo vínculo) | D | Hoje "só vitrine e contrato" (spec do vínculo): não muda acesso |
| Plano privado para escritórios listados | `PlanVisibility.PRIVATE` + `platform_plan_firms` | E | D | Já é uma "lista de quem vê" |
| `PLATFORM_FIRM_ID`, `PLATFORM_ADMIN_LOGINS` | `taxify.platform` | E / U | R | Quem é a plataforma e quem é admin dela |
| Regras ligadas por escritório (`audit_rules.enabled` V43, `fronteira_rules.enabled` V47) | banco | E | D | Configuração de regra, **fora** deste assunto |

### 1.3 O problema
1. **Quase tudo é global.** Das 15 chaves de produto, só o NSU tem recorte por escritório, e com uma tabela própria só para ele. Não dá para abrir a Calculadora só para o CS Hub e um escritório piloto.
2. **Mudar exige servidor.** Ligar, desligar ou corrigir = editar o compose na EC2 e recriar o container (ou gerar imagem do front). O "kill switch" de hoje leva minutos e derruba a aplicação durante a troca.
3. **Cinco jeitos diferentes de o front saber** o que está ligado: `GET /reform/features`, campos soltos no `GET /firm-access`, `checkoutEnabled` no billing, `enabled` no status do CT-e da empresa e constantes de build. Cada feature nova inventa o seu.
4. **Sem catálogo nem histórico:** ninguém vê num lugar só o que está em desenvolvimento, em piloto ou aberto, nem quem ligou e quando (só o histórico do Git/compose).
5. **Rollout se confunde com plano.** Não há separação entre "a feature já está pronta para este escritório" (temporário) e "este escritório pagou por ela" (permanente).

## 2. Necessidades

### 2.1 Catálogo
Cada funcionalidade tem: `key` estável (ex.: `taxify.reform.ibs-cbs-calculator`), aplicação, nome, descrição curta, spec de origem, responsável, estágio, data de criação e data prevista de remoção da flag.

**Estágios propostos (RO-RN-01):**

| Estágio | Quem vê por padrão | Pode receber regras extras? |
|---|---|---|
| `DEVELOPMENT` (em desenvolvimento) | Só os admins da plataforma (`PLATFORM_ADMIN_LOGINS`) | Não |
| `INTERNAL` (interno CS Hub) | Todos os usuários do escritório `PLATFORM_FIRM_ID` | Não |
| `PILOT` (piloto) | CS Hub + escritórios listados um a um | Lista de escritórios |
| `BETA` | CS Hub + lista + regras por plano, perfil, situação e porcentagem | Sim |
| `GENERAL` (disponível para todos) | Todos os escritórios da aplicação | Só exclusões explícitas |
| `DEPRECATED` (descontinuada) | Ninguém (equivale a desligada) | Não |

O estágio é cumulativo: subir de estágio nunca tira quem já via (exceto `DEPRECATED`). Quando a feature fica `GENERAL` por 30 dias sem incidente, a flag entra na lista de "remover do código" (dívida visível no console).

### 2.2 Regras de quem vê (RO-RN-02)
Avaliação, em ordem, sempre no backend:
1. **Teto do ambiente:** se a variável `TAXIFY_*_ENABLED` da feature existir e estiver `false`, desligada (ver P-RO-02).
2. **Kill switch** ligado: desligada para todos, inclusive a plataforma. Efeito em até 30 s nas duas instâncias (RO-RN-05).
3. `DEPRECATED`: desligada.
4. **Exclusão explícita** do escritório: desligada.
5. **Audiência do estágio** (união): admins da plataforma; escritório CS Hub; escritórios listados; plano vigente do escritório (`firm_plan_assignments`) em lista; situação do escritório (TRIAL, ACTIVE); porcentagem gradual.
6. **Filtro de perfil** (interseção, opcional): ADMIN, EMPLOYEE, USER (os perfis de `UserProfileEnum`; o "FISCAL" do pedido corresponde hoje a EMPLOYEE/USER, ver P-RO-08).

**Porcentagem (RO-RN-03):** por escritório, não por usuário, para todos do mesmo escritório verem a mesma tela (suporte e treinamento). `bucket = (murmur3_32(key + ":" + firmId) & 0x7fffffff) mod 100`; liga se `bucket < percent`. Estável: subir de 10% para 30% mantém os 10% iniciais.

**Escritório bloqueado (RO-RN-04):** a flag não fura o bloqueio. Com a feature ligada, o bloqueado continua em somente leitura e com as rotinas paradas (regra já existente da spec SaaS). A flag só decide se a tela aparece.

### 2.3 Operação
- **Sem deploy:** toda mudança pelo console, gravada no banco.
- **Kill switch imediato** em um clique, com confirmação e motivo.
- **Histórico (RO-RN-06):** toda mudança grava quem, quando, antes, depois e motivo (obrigatório). Só ids e códigos; nunca CNPJ ou nome de empresa-cliente.
- **Quem acessa o console:** `@PlatformAdminOnly`. Escritório comum nunca vê o catálogo; a rota de avaliação só devolve as chaves do próprio usuário.
- **Privacidade (F1-RN-15):** o recorte do MVP é por **escritório** (cliente da CS Hub), não por empresa-cliente. Recortar por empresa-cliente no console mostraria dado de cliente do escritório: exige exceção do Tony (P-RO-06).

### 2.4 Avaliação no backend e no front
- **Backend é a fonte da verdade (RO-RN-07):** `FeatureService.isEnabled(key, contexto)`; anotação `@FeatureGate("key")` nas rotas, com **404** quando desligada (mesmo padrão de hoje: `/reform/stock-credit/**`, painel da plataforma). Rotinas agendadas avaliam por escritório no laço (como o NSU já faz com `firm_capture_providers`), nunca uma vez só para a carteira.
- **Front só esconde:** `GET /features/me` devolve o mapa `{key: boolean}` das features da aplicação para o usuário logado; o menu e os guards leem dele. Substitui, com compatibilidade de uma release, o `GET /reform/features`, os campos soltos do `/firm-access` e as constantes `environment.features.*`.
- **Recarga no front:** no login, ao trocar de escritório e a cada 5 min; um 404 de rota com feature recarrega o mapa.

### 2.5 Cache, duas instâncias e falha (RO-RN-05)
- O catálogo inteiro é pequeno (dezenas de linhas): cada instância carrega tudo em memória.
- Uma linha `feature_flag_revision` (contador) sobe a cada gravação; cada instância consulta o contador a cada 15 s (uma query por instância, não por requisição) e recarrega se mudou. Kill switch efetivo em até ~30 s nas duas.
- **Padrão seguro:** cada feature declara no código o valor de falha (`false` para tudo que é novo). Se a recarga falhar, a instância mantém o último estado bom e registra log; se não houver estado (subida sem banco), usa o valor de falha. Como as flags ficam no **mesmo MySQL**, "o serviço de flags caiu" significa "o Taxify caiu": não existe o cenário de aplicação no ar com flags fora, que é o risco principal de um serviço externo.
- Duas instâncias gravando ao mesmo tempo no console: `version` otimista na linha da flag; a segunda recebe 409 `error.feature.flag.concurrent.update`.

## 3. Multi-aplicação

### 3.1 Chave por aplicação
- Tabela de aplicações: `taxify`, e no futuro `client-portal` (site para o cliente do escritório acompanhar) e `end-customer` (sistema para o cliente do cliente). A chave sempre começa pela aplicação: `client-portal.documents.download`.
- O console filtra por aplicação; `GET /features/me?application=taxify`.

### 3.2 Contexto de avaliação (formato OpenFeature)
| Atributo | Taxify | Portal do cliente | Cliente do cliente |
|---|---|---|---|
| `application` | taxify | client-portal | end-customer |
| `targetingKey` (estabilidade do %) | firmId | firmId | firmId |
| `actorType` | FIRM_USER | CLIENT_USER | END_CUSTOMER |
| `firmId`, `firmStatus`, `planCode` | sim | sim (o escritório que oferece o portal) | sim |
| `profile`, `platformAdmin` | sim | não | não |
| `companyId` | opcional | sim (a empresa-cliente do usuário) | sim |
| `userId` | sim | sim | sim |

### 3.3 O que isso implica para identidade e tenancy
- **O cliente do escritório é um novo tipo de usuário.** Hoje `users` são do escritório (perfis ADMIN/EMPLOYEE/USER, carteira em `users_companies`). Um usuário do portal pertence a uma **empresa-cliente** de um escritório, não à equipe dele: precisa de cadastro, login e token próprios (audiência por aplicação), sem nenhuma permissão do Taxify. Isso é uma spec de identidade separada e anterior ao portal.
- **Duas camadas de liberação:** a CS Hub libera o portal para o escritório (flag, este documento) e o escritório decide quais clientes dele usam (configuração do escritório, não flag). Misturar as duas no console colocaria dado de empresa-cliente na plataforma (F1-RN-15).
- **Se o portal for outro backend:** ele precisa consultar as flags fora do processo do Taxify. Por isso a recomendação é expor, além do `GET /features/me`, uma avaliação compatível com o **OFREP** (protocolo de avaliação remota do OpenFeature), que tem provedor pronto no SDK Java e web. Assim a aplicação nova usa o SDK padrão e, se um dia a CS Hub trocar o motor por Unleash ou Flagsmith, troca só o provedor.

## 4. Construir × usar pronto

Limites da casa: EC2 t3.small com 2 GB já no limite de memória; MySQL único; dado de cliente não sai do servidor sem decisão do Tony.

| Opção | Custo (fonte, consultada em 2026-11-29) | Hospedagem | LGPD: o contexto sai do servidor? | Esforço | Risco |
|---|---|---|---|---|---|
| **Construir no Taxify** (tabelas no MySQL + interface OpenFeature) | Zero de licença; só desenvolvimento | Dentro do backend atual, sem container novo | Não | M (backend ~6 tarefas, console ~4) | Manutenção nossa; sem experimentos A/B (não precisamos) |
| **Unleash** open source, self-hosted | Grátis, sem limite de seats, mas **1 projeto, 2 ambientes**, sem RBAC fino nem aprovação de mudança; self-hosted pago: US$ 75/seat/mês com mínimo de 5 seats ([getunleash.io/pricing](https://www.getunleash.io/pricing)) | Servidor Node + **PostgreSQL 15+** ([docs](https://docs.getunleash.io/using-unleash/deploy/getting-started)); front precisa de proxy/Edge. Não cabe nos 2 GB: exige t3.medium (~US$ 0,0416/h contra ~US$ 0,0208/h da t3.small em us-east-2, ou seja, o dobro; [DoiT](https://www.doit.com/compute/spot/us-east-2/t3.medium), não é a página oficial da AWS) | Não, se self-hosted | M (infra + integração) e um banco a mais para backup | 1 projeto só atrapalha o multi-aplicação; mais um serviço para manter na EC2 |
| **Flagsmith** | Free 50 mil req/mês e 1 membro; Start-Up US$ 45/mês (US$ 40 anual), 1 mi req; Scale-Up US$ 300/mês (US$ 250 anual); self-hosted só no Enterprise, sem preço público ([flagsmith.com/pricing](https://www.flagsmith.com/pricing)). Há versão open source self-hosted (Django + PostgreSQL, [docs](https://docs.flagsmith.com/deployment/overview)) | Nuvem deles, ou self-hosted com PostgreSQL | Na nuvem: sim (identidades e traits ficam no Flagsmith) | M | Custo por requisição cresce com usuários; nuvem fora do Brasil |
| **GrowthBook** | Open source self-hosted grátis (1 projeto, flags ilimitadas); nuvem Pro US$ 40/seat/mês ([growthbook.io/pricing](https://www.growthbook.io/pricing)) | Self-hosted exige **MongoDB** ([docs](https://docs.growthbook.io/self-host/production)) | Não, se self-hosted | M/G | Foco em experimentos A/B; mais um banco de outro tipo |
| **LaunchDarkly** | Developer grátis (5 conexões de serviço, 1 mil MAU no cliente, 1 projeto); Foundation US$ 10 por conexão de serviço e US$ 8,33 por mil MAU (anual) ([launchdarkly.com/pricing](https://launchdarkly.com/pricing/)); self-hosting não aparece na página | Só nuvem deles | Sim (contextos vão para o LaunchDarkly, a confirmar a configuração de atributos privados) | P | Custo por instância e por usuário; dado de contexto fora; dependência de fornecedor |
| **ConfigCat** | Free US$ 0 (10 flags, 2 ambientes, auditoria de 7 dias); Pro US$ 110/mês (100 flags); Smart US$ 325/mês ([configcat.com/pricing](https://configcat.com/pricing/)) | Nuvem deles; "on-premise" citado sem preço | O SDK avalia local (baixa o JSON); a lista de escritórios-alvo fica gravada lá | P | 10 flags no grátis não cobrem o inventário (já são 15 de produto) |

OpenFeature: o SDK Java tem provedores mantidos no `java-sdk-contrib` para Unleash, Flagsmith, ConfigCat, flagd e OFREP, entre outros ([lista](https://github.com/open-feature/java-sdk-contrib/tree/main/providers)); LaunchDarkly publica o próprio ([docs](https://launchdarkly.com/docs/sdk/openfeature/java)). Os preços acima foram lidos nas páginas oficiais em 2026-11-29 e mudam com frequência; agregadores divergem (ex.: Flagsmith Scale-Up aparece como US$ 200 a 300).

**Recomendação: construir no Taxify, com a interface no formato OpenFeature.**
- Cabe na EC2 atual sem container nem banco novo; a t3.small não aguenta Unleash + PostgreSQL.
- Nenhum contexto (ids de escritório, plano, usuário) sai do servidor: não há decisão de LGPD nem aditivo na política de privacidade.
- As necessidades são de **rollout por escritório**, não de experimento A/B nem de milhões de avaliações: uma tabela com dezenas de linhas resolve.
- O Unleash grátis tem 1 projeto só, o que bate de frente com o multi-aplicação; a versão paga custa no mínimo US$ 375/mês self-hosted.
- A interface OpenFeature (`FeatureService` com `key` + `EvaluationContext`) e a rota OFREP deixam a porta aberta: se a CS Hub crescer para várias aplicações e times, troca o provedor sem reescrever as chamadas.

## 5. Proposta de MVP e fases

### Fase 1 (MVP): catálogo, estágios, lista de escritórios e kill switch
- **Backend:** tabelas `feature_applications`, `feature_flags` (key, application, nome, descrição, spec, estágio, kill_switch, percent, fail_value, version), `feature_flag_firms` (flag, escritório, INCLUDE/EXCLUDE), `feature_flag_events` (trilha), `feature_flag_revision`. Tabelas pequenas, sem impacto em tabela grande. `FeatureService` com cache e recarga pelo contador; `@FeatureGate`; `GET /features/me`; console `GET/PUT /platform/features/**` com `@PlatformAdminOnly`. Catálogo nasce por **migration** (a feature entra pelo código, como os módulos do plano: CC-RN-01a), o console só muda estágio, lista e kill switch.
- **Front:** tela "Funcionalidades" no console da plataforma (lista por aplicação e estágio, detalhe com escritórios, kill switch, histórico); `FeatureFlagsService` único no front; menu e guards lendo dele.
- **Migra primeiro** (baixo risco, só esconde tela ou rota já pronta):
  1. Calculadora IBS/CBS (`TAXIFY_IBSCBS_SIMULATION_ENABLED`): hoje desligada; é a que mais ganha com piloto (paralelo V-CA-1 com o CS Hub antes de abrir).
  2. Crédito de estoque (`TAXIFY_STOCK_SURVEY_ENABLED`): mesma lógica; a rotina passa a rodar só nos escritórios liberados.
  3. Menus NFC-e e CT-e (`environment.features.*`): tira a constante de build.
  4. Painel de captura da plataforma: entra no catálogo, mas ligar continua dependendo da política de privacidade.
- **Sai a variável?** Não na fase 1: a variável vira **teto** (P-RO-02). Ela continua `false` por padrão no código e passa a `true` na EC2 uma única vez, com aprovação do Tony; daí em diante o rollout é pelo console.

### Fase 2: plano, perfil, situação e porcentagem
- Regras por plano vigente, perfil, TRIAL/ACTIVE e porcentagem por escritório.
- **Migra:** NSU por escritório (`firm_capture_providers` continua sendo a configuração técnica do provedor; a decisão "este escritório entra no NSU" passa a ser a flag `taxify.capture.sieg-nsu`, com o paralelo e a aprovação de saída da fase 2 do NSU intactos); CT-e pela SEFAZ (hoje ligado global, ganha kill switch sem deploy); "Sincronizar agora".
- Alertas de flag esquecida (`GENERAL` há mais de 30 dias).

### Fase 3: o que mexe com dinheiro e acesso público (só com aprovação do Tony por item)
- Vitrine/checkout (`TAXIFY_BILLING_CHECKOUT_ENABLED`), cadastro público, "Esqueci a senha", limites do plano, reaceite dos termos. Ficam no catálogo como **somente leitura** (o console mostra o estado da variável) até o Tony decidir mover cada uma; o checkout por escritório (piloto de cobrança com um escritório) é o caso de maior valor.

### Fase 4: multi-aplicação
- Aplicações `client-portal` e `end-customer` no catálogo, contexto com `actorType` e `companyId`, rota OFREP para backends separados. Depende da spec de identidade do cliente do escritório.

### Fica de fora (sempre variável de ambiente)
Toda a tabela 1.2-B: crons, rotinas, limites de chamada ao SIEG, cifra de chave, provedor de e-mail. São chaves de operação, não de produto, e mudá-las no console sem deploy aumentaria o risco (ex.: ligar a cifra sem a chave).

## 6. Riscos e pré-requisitos

| Risco | Mitigação |
|---|---|
| Flag virar dívida permanente (if espalhado) | Data prevista de remoção no catálogo; alerta de `GENERAL` há 30 dias; spec de cada feature nova declara a key |
| Confundir rollout com plano | Flag é temporária e decide "pronto para você"; o plano decide "você pagou". Feature paga em `GENERAL` vira módulo do plano e a flag sai |
| Feature que muda contrato da API (ex.: fila do "Sincronizar", 202) | Proibido usar flag por escritório para mudar formato de resposta sem o front tratar os dois formatos |
| Rotina avaliada uma vez para todos | RO-RN-07: avaliação por escritório dentro do laço; teste de isolamento |
| Console da plataforma vira caminho para ver dado de cliente | Recorte só por escritório no MVP (P-RO-06) |
| Ligar no console sem a aprovação que hoje existe na EC2 | P-RO-03: motivo obrigatório, trilha, e, se o Tony quiser, aprovação em dois passos para features marcadas como "exige Tony" |

Pré-requisitos de go-live: nenhum jurídico ou SES no MVP (nada sai do servidor e nada envia e-mail). Infra: nenhum container novo.

## 7. Perguntas para o Tony

**Bloqueiam a spec do MVP:**

**P-RO-01. Construir ou usar pronto?**
- a) Construir no Taxify, no MySQL, com interface OpenFeature e rota OFREP. **(recomendado)**
- b) Unleash open source na EC2 (exige subir para t3.medium e um PostgreSQL novo).
- c) Serviço em nuvem (Flagsmith, ConfigCat ou LaunchDarkly), aceitando que ids de escritório e usuário saiam do servidor.
- Impacto: b) dobra o custo da instância e adiciona um banco para backup; c) exige aditivo na política de privacidade e custo mensal em dólar.

**P-RO-02. A variável de ambiente continua existindo como teto?**
- a) Sim: variável `false` desliga tudo, independente do console; o console só libera dentro do teto. **(recomendado)**
- b) Não: o console manda sozinho e as variáveis de produto são apagadas.
- Impacto: a) mantém um "freio de mão" no servidor e o padrão seguro de hoje; b) simplifica, mas um erro no console não tem rede.

**P-RO-03. Ligar pelo console substitui a "aprovação do Tony para ligar na EC2"?**
- a) Sim para estágios até `BETA`; `GENERAL` e o kill switch de features marcadas "exige Tony" só com o seu login. **(recomendado)**
- b) Qualquer admin da plataforma (`PLATFORM_ADMIN_LOGINS`) muda tudo, com motivo e trilha.
- c) Toda mudança exige aprovação em dois passos (um pede, o Tony aprova).

**Têm recomendação aceitável (a spec segue com ela se não houver resposta):**

**P-RO-04. Porcentagem gradual por escritório ou por usuário?** a) por escritório **(recomendado: todos do escritório veem igual)**; b) por usuário.

**P-RO-05. Quais estágios?** a) os seis da RO-RN-01 **(recomendado)**; b) só três (interno, piloto, todos).

**P-RO-06. Recorte por empresa-cliente no console?** a) não no MVP; só escritório **(recomendado, respeita a F1-RN-15)**; b) sim, com exceção registrada na política de privacidade.

**P-RO-07. O que migra primeiro?** a) Calculadora, crédito de estoque e menus NFC-e/CT-e **(recomendado)**; b) começar pelo NSU por escritório; c) começar pelo checkout.

**P-RO-08. Filtro por perfil usa os perfis de hoje (ADMIN, EMPLOYEE, USER)?** a) sim **(recomendado)**; b) criar antes um perfil FISCAL explícito.

**P-RO-09. Escritório pode ver que uma feature é "beta" e pedir para entrar (opt-in)?** a) não no MVP **(recomendado)**; b) sim, com selo "Beta" e botão "Quero testar" que gera pedido no console.

**P-RO-10. A identidade do cliente do escritório (portal) entra no roadmap agora?** a) spec separada, depois do MVP de flags **(recomendado)**; b) junto, já desenhando o novo tipo de usuário.

## 8. O que este discovery não fez
- Não mediu o consumo real de memória da EC2 nem testou Unleash/Flagsmith localmente; a conclusão "não cabe" vem dos requisitos publicados (servidor + PostgreSQL) e do limite já conhecido da t3.small.
- O preço da EC2 veio de agregador (DoiT), não da página oficial da AWS.
- Não confirmou como cada fornecedor em nuvem trata atributos de contexto (privados/anônimos); está marcado "a confirmar".
- Não detalhou rotas, codes de erro e casos de teste: isso vai para a spec do MVP depois das respostas.
