# Rollout de funcionalidades pela plataforma: MVP (catálogo, estágios, escritórios e kill switch)

> **Prefixo:** `ROM-`. **Origem:** [discovery de 2026-11-29](2026-11-29-discovery-rollout-funcionalidades.md), com as decisões do Tony de 2026-11-29.
> **Construção:** logo após o deploy em curso. Migrations **provisórias** V91_18 e V91_19 (o master está em V91_17): renumerar no merge se outra branch entrar antes.

## 1. Status e decisões

| Item | Situação |
|---|---|
| Construir no Taxify, interface OpenFeature, rota OFREP depois | **Decidido** (P-RO-01 a) |
| Variável de ambiente continua como teto | **Decidido** (P-RO-02 a) |
| Quem muda o quê no console | **Decidido** (P-RO-03 a): até `BETA` qualquer admin da plataforma; `GENERAL` e o kill switch das features "exige Tony" só o dono da plataforma |
| Porcentagem por escritório, 6 estágios, sem recorte por empresa-cliente, perfis atuais, sem opt-in, identidade do portal em spec separada | **Decidido pela recomendação** (P-RO-04 a 10). Porcentagem, plano e perfil ficam para a fase 2 |
| Como o sistema reconhece o "login do Tony" | **Proposto** nesta spec: papel derivado `PLATFORM_OWNER` (ROM-RN-03). Confirmar na P-ROM-01 (não bloqueia o dev) |
| Pronto para implementar | **Sim.** Nenhuma pergunta bloqueia o dev. Ligar na EC2 (`TAXIFY_FEATURE_FLAGS_ENABLED=true`) é go-live: com o Tony |
| Regra fiscal | Nenhuma |

## 2. Problema e objetivo
Hoje liberar uma funcionalidade é global e exige mexer no servidor: editar o compose da EC2 e recriar o container, ou gerar imagem nova do front (inventário na seção 1 do discovery). Não dá para abrir a Calculadora de IBS/CBS só para o CS Hub e um escritório piloto, nem desligar uma tela com problema em segundos.

**Objetivo do MVP:** no console da plataforma, ver o catálogo das funcionalidades, mudar o estágio, escolher os escritórios do piloto e acionar o kill switch, com histórico e sem deploy. Quatro funcionalidades migram: Calculadora, crédito de estoque, menu NFC-e e menu CT-e.

**Como medir:**
- Liberar ou desligar uma feature passa de "deploy na EC2 (minutos, com o backend fora do ar)" para "um clique no console, valendo em até 30 s nas duas instâncias".
- Nenhum `docker compose up` para as quatro features migradas depois do go-live.
- O piloto da Calculadora (paralelo V-CA-1) roda só no CS Hub e nos escritórios escolhidos.

## 3. Usuários e cenário

| Perfil | O que faz | Frequência |
|---|---|---|
| Admin da plataforma (`PLATFORM_ADMIN_LOGINS`, F1-RN-04) | Consulta o catálogo; muda o estágio entre `DEVELOPMENT`, `INTERNAL`, `PILOT`, `BETA` e `DEPRECATED`; edita a lista de escritórios; aciona o kill switch das features sem "exige Tony" | A cada lançamento ou incidente |
| Dono da plataforma (`PLATFORM_OWNER`, ROM-RN-03) | Tudo o que o admin faz, mais: colocar ou tirar de `GENERAL` e acionar ou soltar o kill switch das features "exige Tony" | Raro |
| ADMIN, EMPLOYEE e USER dos escritórios | Não veem o console. Recebem só o mapa `chave → ligada?` da própria sessão e veem ou não o menu e a tela | Toda sessão |
| Escritório bloqueado | Recebe o mapa como qualquer outro; a feature ligada **não** fura o somente leitura nem religa rotinas (ROM-RN-09) | — |
| Escritório em teste grátis | Igual a um escritório ativo: entra no piloto se estiver na lista | — |

## 4. Histórias
- Como admin da plataforma, quero ver todas as funcionalidades com o estágio e a variável teto de cada uma, para saber o que está em desenvolvimento, em piloto ou aberto.
- Como admin da plataforma, quero pôr a Calculadora em piloto para o CS Hub e mais dois escritórios, para validar o paralelo antes de abrir.
- Como admin da plataforma, quero desligar uma feature para todos com um clique, para conter um incidente sem deploy.
- Como Tony, quero que só eu possa abrir uma feature para todos e soltar o kill switch das features sensíveis, para manter a aprovação que hoje passa pela EC2.
- Como Tony, quero o histórico de quem mudou o quê, quando e por quê, para auditar.
- Como usuário de um escritório fora do piloto, não quero ver menu nem tela da feature, nem descobrir que ela existe.

## 5. Regras de negócio

| RN | Regra |
|---|---|
| **ROM-RN-01** Catálogo pelo código | Cada funcionalidade é declarada no código (`FeatureDefinition`: `key`, aplicação, valor de falha, variável teto, "exige Tony") e semeada por migration. O console **não cria nem apaga** feature, não muda nome, descrição, valor de falha nem "exige Tony"; muda só estágio, kill switch e lista de escritórios. Chave no formato `<aplicação>.<área>.<nome>`, minúsculas, `[a-z0-9.-]`, até 100 caracteres. MVP: só a aplicação `taxify`. Chave do código sem linha no banco: avaliada pelo valor de falha e log `feature.catalog.missing`. Linha sem definição no código: aparece no console com o aviso "sem uso no código" e é sempre avaliada como desligada |
| **ROM-RN-02** Estágios | `DEVELOPMENT`: só os admins da plataforma (por usuário). `INTERNAL`: todos os usuários do escritório `PLATFORM_FIRM_ID`. `PILOT`: o CS Hub e os escritórios da lista. `BETA`: no MVP, igual a `PILOT` (as regras por plano, perfil e porcentagem chegam na fase 2). `GENERAL`: todos os escritórios. `DEPRECATED`: ninguém. Qualquer estágio pode ir para qualquer outro, respeitando a ROM-RN-04. A lista de escritórios é guardada em todos os estágios, mas só vale em `PILOT` e `BETA` |
| **ROM-RN-03** Dono da plataforma | Papel derivado, sem coluna nova em `users`: o usuário é `PLATFORM_OWNER` quando é admin da plataforma (F1-RN-04: perfil ADMIN, escritório `PLATFORM_FIRM_ID`, login em `PLATFORM_ADMIN_LOGINS`) **e** o login dele está em `TAXIFY_PLATFORM_OWNER_LOGINS` (vírgula, sem diferenciar maiúsculas). Lista vazia = ninguém é dono: as ações da ROM-RN-04 ficam impossíveis pelo console e o log de subida avisa (`platform.owner.disabled`). Login na lista que não é admin da plataforma não vira dono. A lista fica na variável de propósito: ninguém se promove a dono pelo console. `PlatformAdminService.isPlatformOwner(user)` |
| **ROM-RN-04** Quem muda o quê | Admin da plataforma: estágio entre `DEVELOPMENT`, `INTERNAL`, `PILOT`, `BETA` e `DEPRECATED`; lista de escritórios em qualquer estágio; kill switch das features com `requires_owner = false`. **Só o dono:** levar uma feature para `GENERAL` ou tirá-la de `GENERAL` (é mudar o acesso de todos), e acionar ou soltar o kill switch das features com `requires_owner = true`. Sem o papel: 403 `error.feature.flag.owner.required`, com `action` no corpo, e log `feature.owner.denied` |
| **ROM-RN-05** Avaliação | `ligada = módulo ligado ? (teto E não kill_switch E audiência do estágio) : teto`. **Teto** = o valor da variável de ambiente da feature (`TAXIFY_IBSCBS_SIMULATION_ENABLED`, `TAXIFY_STOCK_SURVEY_ENABLED`); feature sem variável tem teto `true`. **Módulo desligado** (`TAXIFY_FEATURE_FLAGS_ENABLED=false`, o padrão): vale só o teto, ou seja, o comportamento de hoje. **Audiência** pela ROM-RN-02, com o contexto da ROM-RN-06 |
| **ROM-RN-06** Contexto | Requisição logada: `userId`, `firmId`, `platformAdmin`. Rotina sem usuário (contexto de sistema): só `firmId`. Nesse caso `DEVELOPMENT` e `INTERNAL` valem só para o escritório `PLATFORM_FIRM_ID`, para os admins verem dados na tela. Escritório de outro usuário nunca entra no contexto: o `firmId` é sempre o do token |
| **ROM-RN-07** Backend é a fonte da verdade | Rota de feature desligada responde **404** com o code que ela já usa (Calculadora: `error.reform.simulation.disabled`; crédito de estoque: `error.reform.stock.disabled`). A feature nova usa `error.feature.disabled`. Nunca 403 (não revela a existência). Rotina agendada avalia **por escritório dentro do laço** (o `RoutineGate` do crédito de estoque ganha o filtro da flag), nunca uma vez só para a carteira |
| **ROM-RN-08** Cache e duas instâncias | Cada instância guarda em memória uma foto do catálogo (flags e listas) com a `revision`. Toda gravação no console, na mesma transação: grava a mudança, grava o evento e faz `revision = revision + 1` em `feature_flag_revision`. Cada instância lê só o contador a cada `TAXIFY_FEATURE_FLAGS_REFRESH_SECONDS` (padrão 15, mínimo 5) e recarrega a foto quando ele mudou; a instância que gravou recarrega na hora. Efeito garantido nas duas instâncias em ≤ 2 × o intervalo (padrão: 30 s). Uma query por instância e por intervalo, nunca por requisição. Duas gravações na mesma flag: `version` otimista; a segunda recebe 409 `error.feature.flag.concurrent.update` |
| **ROM-RN-09** Não fura o bloqueio | A flag decide se a tela aparece e se a rota existe. Escritório bloqueado continua em somente leitura e fora das rotinas (o `RoutineGate` vem antes da flag). Escritório excluído (soft delete) some da lista no console e não é avaliado |
| **ROM-RN-10** Padrão seguro | Cada `FeatureDefinition` tem `failValue`. Falha ao recarregar: a instância mantém a última foto boa, loga `feature.flags.reload.failed` e tenta no próximo intervalo. Sem foto (a subida não leu o banco): vale `teto E failValue`. Exceção na avaliação: `teto E failValue`, log `feature.evaluation.failed`. Valores do MVP: Calculadora `false`, crédito de estoque `false`, menu NFC-e `true`, menu CT-e `true` (telas em produção, sem risco ao mostrar). No front, a mesma tabela de fallback (ROM-RN-12) |
| **ROM-RN-11** Histórico | Toda mudança grava um evento: tipo, antes, depois, motivo (obrigatório, 10 a 500 caracteres, sem dado de empresa-cliente), `userId` e login do autor, se ele era dono e data e hora com fuso. Os eventos não se apagam nem se editam. Mudança que não muda nada (mesmo estágio, mesma lista) responde 200 sem evento e sem incrementar a `revision` |
| **ROM-RN-12** Entrega ao front num só endpoint | `GET /features/me` devolve o mapa `chave → boolean` da aplicação, avaliado para o usuário da sessão. O front lê dele o menu e os guards da Calculadora, do crédito de estoque e dos itens NFC-e e CT-e. As constantes `environment.features.nfceMenu` e `cteMenu` saem do código. `GET /reform/features` continua por uma release, com `stockCredit.enabled` e `ibsCbsSimulation.enabled` agora avaliados pela ROM-RN-05; os dados de calendário (`closed`, `closesOn`) continuam lá, porque não são flag. O front recarrega o mapa no login, ao trocar de escritório, a cada 5 min e ao receber 404 de rota de feature. Em erro, mantém o último mapa; sem mapa, usa o fallback da ROM-RN-10. Os demais jeitos (`/firm-access`, `checkoutEnabled`, status do CT-e) migram nas fases seguintes |
| **ROM-RN-13** Lista de escritórios | No máximo 500 escritórios por flag (400 `error.feature.flag.firms.limit`, `max` no corpo). Todos precisam existir e não estar excluídos (400 `error.feature.flag.firms.invalid`, `invalidFirmIds` no corpo). O PUT troca a lista inteira (como `platform_plan_firms`) e o evento guarda os ids que entraram e saíram, nunca nomes. Recorte por empresa-cliente: fora (F1-RN-15) |
| **ROM-RN-14** Nada sai do servidor | Avaliação local; nenhum contexto vai para serviço externo. O console mostra o nome e a situação do escritório (cliente da CS Hub), nunca dado de empresa-cliente |

### 5.1 Semente da migration (V91_19)

| key | Nome | Estágio inicial | Exige Tony | failValue | Teto | Por quê |
|---|---|---|---|---|---|---|
| `taxify.reform.ibs-cbs-calculator` | Calculadora de IBS/CBS | `DEVELOPMENT` | sim | false | `TAXIFY_IBSCBS_SIMULATION_ENABLED` | Hoje desligada (teto `false`): continua igual. Quando o teto ligar, só os admins veem |
| `taxify.reform.stock-credit` | Crédito presumido de CBS sobre o estoque | `DEVELOPMENT` | sim | false | `TAXIFY_STOCK_SURVEY_ENABLED` | Idem |
| `taxify.menu.nfce` | Menu NFC-e | `GENERAL` | não | true | — | Hoje ligado para todos (`nfceMenu: true`): continua igual |
| `taxify.menu.cte` | Menu CT-e | `GENERAL` | não | true | — | Idem |

O evento inicial de cada uma é `SEEDED`, com autor `system`. **Checagem antes do deploy (D-ROM-01):** confirmar na EC2 que `TAXIFY_IBSCBS_SIMULATION_ENABLED` e `TAXIFY_STOCK_SURVEY_ENABLED` estão `false`. Se alguma estiver `true`, os clientes deixam de ver a feature até o dono colocá-la em `GENERAL` pelo console (logo depois do deploy).

## 6. Contrato da API

Formato de erro de sempre: `{timestamp, status, code, message, details}` mais os campos extras no topo. Datas em ISO-8601 com o fuso de Recife (`-03:00`).

### 6.1 `GET /features/me?application=taxify`
- **Quem:** qualquer usuário logado, inclusive de escritório bloqueado e em teste. `application` é opcional (padrão `taxify`); se for desconhecida, 400 `error.feature.application.invalid`.
- **Cabeçalho:** `Cache-Control: no-store`.
- **200:**
```json
{
  "application": "taxify",
  "revision": 42,
  "evaluatedAt": "2026-12-01T09:00:00-03:00",
  "features": {
    "taxify.reform.ibs-cbs-calculator": false,
    "taxify.reform.stock-credit": false,
    "taxify.menu.nfce": true,
    "taxify.menu.cte": true
  }
}
```
- Só as chaves da aplicação que estão no código. Nunca devolve estágio, lista, teto nem motivo.

### 6.2 Console (`@PlatformAdminOnly`; quem não é admin da plataforma recebe a mesma resposta das outras rotas `/platform`)

| Rota | Corpo | Resposta |
|---|---|---|
| `GET /platform/features?application=&stage=&q=&page=0&size=50` | — | Página (envelope de paginação igual ao de `/platform/plans`). `size` máximo 100. Ordenação fixa: aplicação, estágio na ordem da ROM-RN-02, `key`. `q` procura em `key` e `name`. Itens: `key`, `application`, `name`, `description`, `specRef`, `stage`, `killSwitch`, `requiresOwner`, `ceiling` (`{variable, enabled}` ou `null`), `failValue`, `inCode` (bool), `firmCount`, `effectiveSummary` (`OFF_BY_MODULE`, `OFF_BY_CEILING`, `OFF_BY_KILL_SWITCH`, `OFF_DEPRECATED`, `PLATFORM_ONLY`, `PILOT`, `ALL`), `version`, `updatedAt`, `updatedBy`. No topo: `viewer: {platformOwner: bool}` e `moduleEnabled: bool` |
| `GET /platform/features/{key}` | — | O item acima mais `firms: [{firmId, name, status, addedAt, addedBy}]`, ordenado por `name` |
| `GET /platform/features/{key}/events?page=0&size=50` | — | Página de `{id, type, before, after, reason, actorLogin, actorOwner, createdAt}`, ordenada por `createdAt` desc. `type`: `SEEDED`, `STAGE_CHANGED`, `KILL_SWITCH_ON`, `KILL_SWITCH_OFF`, `FIRMS_CHANGED`. `before` e `after` são objetos (`{stage}`, `{killSwitch}`, `{added:[ids], removed:[ids]}`) |
| `PUT /platform/features/{key}/stage` | `{stage, reason, version}` | 200 com o detalhe |
| `PUT /platform/features/{key}/kill-switch` | `{active, reason, version}` | 200 com o detalhe |
| `PUT /platform/features/{key}/firms` | `{firmIds: [uuid], reason, version}` | 200 com o detalhe |

Com o módulo desligado, as leituras funcionam e as gravações respondem 409 `error.feature.module.disabled`, para ninguém achar que mudou algo que não vale.

### 6.3 Codes novos

| Status | code | Extras | Texto pt |
|---|---|---|---|
| 400 | `error.feature.application.invalid` | — | Aplicação desconhecida. |
| 404 | `error.feature.flag.not.found` | — | Funcionalidade não encontrada. |
| 400 | `error.feature.flag.stage.invalid` | — | Estágio inválido. |
| 400 | `error.feature.flag.reason.required` | `min`, `max` | Informe o motivo da mudança (de 10 a 500 caracteres). |
| 403 | `error.feature.flag.owner.required` | `action` (`STAGE_GENERAL`, `KILL_SWITCH`) | Só o dono da plataforma pode fazer esta mudança. |
| 409 | `error.feature.flag.concurrent.update` | `currentVersion` | Outra pessoa alterou esta funcionalidade. Recarregue e tente de novo. |
| 400 | `error.feature.flag.firms.invalid` | `invalidFirmIds` | Há escritórios inexistentes ou excluídos na lista. |
| 400 | `error.feature.flag.firms.limit` | `max` | A lista aceita no máximo 500 escritórios. |
| 409 | `error.feature.module.disabled` | — | O controle de funcionalidades está desligado neste ambiente. |
| 404 | `error.feature.disabled` | — | Recurso não disponível. |

As mensagens também entram em `errors_en.properties`.

## 7. Modelo de dados (migrations provisórias)

**V91_18__FeatureFlags** (tabelas novas e pequenas, sem impacto em tabela grande):

| Tabela | Colunas | Índices |
|---|---|---|
| `feature_flags` | `id` varchar(36) pk, `application` varchar(30), `flag_key` varchar(100), `name` varchar(120), `description` varchar(500), `spec_ref` varchar(200) null, `stage` varchar(15), `kill_switch` bit default 0, `requires_owner` bit default 0, `version` bigint default 0, `created_by`, `created_date`, `last_modified_by`, `last_modified_date` | unique `uk_feature_flags_key` (`flag_key`) |
| `feature_flag_firms` | `id` pk, `feature_flag_id` fk, `accounting_firm_id` fk `accounting_firms`, `created_by`, `created_date` | unique (`feature_flag_id`, `accounting_firm_id`); índice `accounting_firm_id` |
| `feature_flag_events` | `id` pk, `feature_flag_id` fk, `event_type` varchar(20), `before_value` varchar(4000) null (JSON), `after_value` varchar(4000) null, `reason` varchar(500), `actor_user_id` varchar(36) null, `actor_login` varchar(50), `actor_owner` bit, `created_date` datetime(6) | índice (`feature_flag_id`, `created_date`) |
| `feature_flag_revision` | `id` tinyint pk (sempre 1), `revision` bigint, `updated_at` datetime(6) | — |

`failValue` e o teto ficam **no código** (`FeatureDefinition`), não no banco: são decisões de engenharia e mudam com deploy. Sem `deleted`: feature descontinuada vai para `DEPRECATED` e sai do código depois.

**V91_19__FeatureFlagSeed:** as quatro linhas da 5.1, os eventos `SEEDED` e a linha `revision = 1`. Idempotente (`insert ... where not exists`).

**Carga:** a foto é lida com duas consultas (flags, e listas agrupadas por flag). Sem N+1. Com centenas de flags e até 500 escritórios por flag, cabe com folga em memória.

## 8. Variáveis de ambiente

| Variável | Padrão | Quem liga | Efeito |
|---|---|---|---|
| `TAXIFY_FEATURE_FLAGS_ENABLED` | `false` | Tony (go-live) | `false` = só o teto vale (o comportamento de hoje) e o console fica somente leitura |
| `TAXIFY_FEATURE_FLAGS_REFRESH_SECONDS` | `15` | — | Intervalo de leitura da `revision` (mínimo 5; abaixo disso vale 5) |
| `TAXIFY_PLATFORM_OWNER_LOGINS` | vazio | Tony | Logins com o papel `PLATFORM_OWNER` (ROM-RN-03) |
| `TAXIFY_IBSCBS_SIMULATION_ENABLED`, `TAXIFY_STOCK_SURVEY_ENABLED` | `false` (existentes) | Tony | Passam a ser o teto (ROM-RN-05) |

## 9. Logs (só ids, códigos e contagens)
- `feature.flags.mode enabled={} owners={count} refreshSeconds={}` na subida; `platform.owner.disabled` se a lista de donos estiver vazia.
- `feature.flags.reloaded revision={} flags={} firms={} durationMs={}`
- `feature.flags.reload.failed revision={} errorClass={}`
- `feature.flag.changed key={} type={} actorUserId={} owner={} revision={}` (sem o motivo)
- `feature.owner.denied key={} action={} actorUserId={}`
- `feature.catalog.missing key={}` e `feature.evaluation.failed key={} errorClass={}`
- Sem log por avaliação (seria uma linha por requisição).

## 10. Critérios de aceite

| CA | RN | Dado / Quando / Então |
|---|---|---|
| CA-01 | RN-05, 5.1 | Dado o módulo desligado, quando qualquer usuário chama `/features/me`, então a Calculadora e o crédito seguem o teto e os menus vêm `true` (igual a hoje) |
| CA-02 | RN-02, 05 | Dado o módulo ligado, o teto da Calculadora `true` e o estágio `PILOT` com o escritório A na lista, quando o usuário de A abre o menu, então vê a Calculadora; o usuário de B não vê e o `POST /reform/ibs-cbs-simulations` dele responde 404 `error.reform.simulation.disabled` |
| CA-03 | RN-05 | Dado o estágio `GENERAL` e o teto `false`, quando qualquer usuário avalia, então a feature vem desligada e o console mostra `OFF_BY_CEILING` |
| CA-04 | RN-04, 03 | Dado um admin da plataforma sem o papel de dono, quando tenta pôr a Calculadora em `GENERAL` ou acionar o kill switch dela, então recebe 403 `error.feature.flag.owner.required` com o `action`, e nada muda |
| CA-05 | RN-04 | Dado o mesmo admin, quando aciona o kill switch do menu CT-e (sem "exige Tony"), então a mudança é gravada com evento |
| CA-06 | RN-08 | Dadas duas instâncias, quando o dono aciona o kill switch na instância 1, então a instância 2 passa a responder 404 na rota em até 30 s, sem reiniciar |
| CA-07 | RN-08 | Dados dois admins com a mesma `version`, quando os dois gravam, então um recebe 200 e o outro 409 `error.feature.flag.concurrent.update` com `currentVersion` |
| CA-08 | RN-07, 09 | Dado o crédito de estoque em `PILOT` com A, e B fora, quando a rotina das 06:15 roda, então calcula só as empresas de A; se A estiver bloqueado, nem as dele |
| CA-09 | RN-10 | Dado o banco indisponível na recarga, quando a avaliação roda, então usa a última foto boa e loga `feature.flags.reload.failed`; sem foto, usa `teto E failValue` |
| CA-10 | RN-11 | Dada qualquer gravação, então existe um evento com antes, depois, motivo, autor e data; motivo com menos de 10 caracteres responde 400 |
| CA-11 | RN-12 | Dado o front novo, quando `/features/me` falha, então o menu usa o último mapa ou o fallback (menus NFC-e/CT-e visíveis, Calculadora e crédito ocultos) e não aparece toast |
| CA-12 | RN-13 | Dada uma lista com um id inexistente, quando o admin grava, então recebe 400 `error.feature.flag.firms.invalid` com o id em `invalidFirmIds` |
| CA-13 | RN-06, 14 | Dado um usuário do escritório B, quando chama `/features/me`, então recebe só o mapa de booleanos, sem saber se A está no piloto; quando chama `/platform/features`, recebe o mesmo que nas outras rotas `/platform` |

## 11. Casos de teste (escritórios fictícios A `11111111-...-a`, B `22222222-...-b`, CS Hub `00000000-...-c`)

| CT | Cenário | Esperado |
|---|---|---|
| CT-01 | Módulo off, teto calc `true`, estágio `DEVELOPMENT` | Calculadora ligada para todos (só o teto vale) |
| CT-02 | Módulo on, `DEVELOPMENT`, teto `true`: admin da plataforma × ADMIN do CS Hub que não está em `PLATFORM_ADMIN_LOGINS` | O admin da plataforma vê; o outro não vê |
| CT-03 | `INTERNAL`: EMPLOYEE do CS Hub × ADMIN de A | O CS Hub vê; A não vê |
| CT-04 | `PILOT` [A]: usuário de A, de B e do CS Hub | A e o CS Hub veem; B não vê |
| CT-05 | `BETA` [A] | Igual ao CT-04 |
| CT-06 | `DEPRECATED`, teto `true`, admin da plataforma | Não vê |
| CT-07 | Kill switch on em `GENERAL` | Ninguém vê, nem a plataforma |
| CT-08 | Rotina do crédito, `INTERNAL`, contexto de sistema | Só as empresas do CS Hub |
| CT-09 | Rotina do crédito, `PILOT` [A, B], B bloqueado | Só A (o `RoutineGate` corta B) |
| CT-10 | Usuário de A troca para o escritório B (se tiver acesso aos dois) | O mapa é reavaliado com o B |
| CT-11 | Admin não dono: `PILOT` → `GENERAL`; `GENERAL` → `PILOT`; kill switch da calc; kill switch do menu CT-e | 403, 403, 403, 200 |
| CT-12 | Login do dono em `TAXIFY_PLATFORM_OWNER_LOGINS`, mas perfil EMPLOYEE | Não é dono (403) |
| CT-13 | Lista de donos vazia | Ninguém leva a `GENERAL`; log `platform.owner.disabled` na subida |
| CT-14 | Duas instâncias com intervalo de 15 s: gravação às 10:00:00 na 1; a 2 lê o contador às 10:00:14 | A 2 aplica até 10:00:14 (pior caso 10:00:30) |
| CT-15 | Duas gravações simultâneas com `version` 3 | Uma 200 (`version` 4) e uma 409 com `currentVersion` 4; `revision` sobe uma vez só |
| CT-16 | PUT com o mesmo estágio | 200, sem evento e sem incrementar a `revision` |
| CT-17 | Lista com 501 ids | 400 `firms.limit`, `max` 500 |
| CT-18 | Lista [A, id inexistente, escritório excluído] | 400 com os dois ids inválidos |
| CT-19 | Banco fora na recarga, foto da revision 7 em memória | Continua com a 7; volta ao normal na próxima leitura |
| CT-20 | Subida sem banco (teste com o repositório falhando) | Calc e crédito `false`, menus `true` |
| CT-21 | Chave no código sem linha no banco | `failValue` e log `feature.catalog.missing` |
| CT-22 | Fuso: evento gravado às 23:59:59 de 31/12/2026 em Recife | `createdAt` `2026-12-31T23:59:59-03:00` (não vira 2027 em UTC na tela) |
| CT-23 | Rotina das 06:15 e kill switch às 06:14:55 | Rodada do dia respeita a foto recarregada antes do laço de cada lote, ou no máximo a do intervalo seguinte; teste documenta o comportamento |
| CT-24 | Front: `/features/me` 500 sem mapa anterior | Fallback; sem toast (`SILENT_URLS`) |
| CT-25 | Front: 404 `error.reform.simulation.disabled` com a tela aberta | Recarrega o mapa; o menu esconde o item |
| CT-26 | Migration V91_19 rodada duas vezes | Nada duplica |

## 12. Tarefas

**Backend (primeiro; o contrato já está fechado, então o front pode correr em paralelo)**

| Id | Tarefa | Tamanho |
|---|---|---|
| B-ROM-01 | Migrations V91_18/V91_19 (provisórias), entidades e repositórios; teste de idempotência da semente | P |
| B-ROM-02 | `FeatureDefinition`/registro no código; `FeatureService` (`isEnabled(key, FeatureContext)`) com foto em memória, recarga pela `revision` (agendada), teto, kill switch, estágios, `failValue`; `PlatformAdminService.isPlatformOwner` e `TAXIFY_PLATFORM_OWNER_LOGINS`. Interface no formato OpenFeature (chave + contexto) para o OFREP entrar depois sem reescrever | M |
| B-ROM-03 | `GET /features/me` | P |
| B-ROM-04 | Console `/platform/features/**`: lista, detalhe, eventos, estágio, kill switch, lista de escritórios; regras do dono; `version`; evento e `revision` na mesma transação; codes e mensagens pt/en | M |
| B-ROM-05 | Migrar a Calculadora (`IbsCbsSimulationService`) e o crédito de estoque (`StockSurveyService`, `StockSurveyScheduler` com o filtro por escritório junto do `RoutineGate`); `GET /reform/features` passa a avaliar o `enabled` pelo usuário | P |
| B-ROM-06 | Logs da seção 9 e teste de integração com duas instâncias (dois contextos ou dois `FeatureService` sobre o mesmo banco) | P |

**Frontend**

| Id | Tarefa | Tamanho |
|---|---|---|
| F-ROM-01 | `FeatureFlagsService` (signal com o mapa; carga no login, na troca de escritório, a cada 5 min e no 404 de feature; fallback da ROM-RN-10); `/features/me` em `SILENT_URLS` | P |
| F-ROM-02 | `MenuContextService` e os guards da Reforma leem do `FeatureFlagsService`; remover `environment.features` (ambos os environments) e ajustar os specs do menu e da Início | P |
| F-ROM-03 | Console → "Funcionalidades": lista com filtros (aplicação, estágio, busca), selos do estágio e do `effectiveSummary` (ícone + texto, nunca só cor), aviso "controle desligado neste ambiente" quando `moduleEnabled=false` | M |
| F-ROM-04 | Detalhe: trocar estágio, kill switch com confirmação, lista de escritórios (busca no `/platform/firms`), motivo obrigatório em todo diálogo, histórico paginado; botões de `GENERAL` e do kill switch "exige Tony" desabilitados com dica quando `viewer.platformOwner=false`; tratamento do 409 (recarregar) | M |

**QA**

| Id | Tarefa |
|---|---|
| Q-ROM-01 | CT-01 a CT-13 (estágios, teto, dono) na API |
| Q-ROM-02 | CT-14 a CT-16 e CT-19 a CT-23 (duas instâncias, concorrência, falha, fuso) |
| Q-ROM-03 | CT-24 a CT-26 e o front: menu e guards com o mapa, console no navegador, a regressão "nada muda com o módulo desligado" |
| Q-ROM-04 | Isolamento: usuário de B não descobre o piloto de A; não admin no `/platform/features` |

## 13. Go-live
1. D-ROM-01: conferir na EC2 os dois tetos (5.1).
2. Deploy do backend antes ou junto com o front (o front novo depende de `/features/me`).
3. Com o Tony: `TAXIFY_PLATFORM_OWNER_LOGINS=<login dele>` e `TAXIFY_FEATURE_FLAGS_ENABLED=true` (última mudança de flag que passa pela EC2 para estas quatro features).
4. Testar no navegador: o menu continua igual e o console grava uma mudança de teste no menu CT-e (kill switch liga e solta, com motivo).
5. Para pilotar a Calculadora: teto `true` (com o Tony), depois `PILOT` com os escritórios pelo console.

Jurídico, SES e infra: nada novo (nenhum dado sai do servidor, nenhum e-mail, nenhum container).

## 14. Riscos
- **Kill switch "exige Tony" sem o Tony disponível:** num incidente da Calculadora fora de hora, um admin não consegue acionar o kill switch dela. Contorno do MVP: qualquer admin pode levar a feature para `DEVELOPMENT` (estágio abaixo de `BETA`), o que tira dos clientes também em até 30 s. Ver P-ROM-02.
- **Flags esquecidas:** nada no MVP força remover; o console mostra `inCode` e a data de atualização. O alerta fica para a fase 2.
- **Rodada de rotina no meio de uma mudança:** pode usar a foto anterior por até um intervalo (CT-23). Aceitável para o crédito de estoque, que não grava nada fiscal definitivo.
- **Interpretação da decisão:** esta spec lê "GENERAL só o Tony" como valendo para **toda** feature, entrando ou saindo de `GENERAL`. Ver P-ROM-03.

## 15. Fora do escopo (fases seguintes)
Regras por plano, perfil, situação e porcentagem (`BETA` completo); exclusões em `GENERAL`; rota OFREP e outras aplicações; migrar painel de captura da plataforma, NSU por escritório, CT-e pela SEFAZ, "Sincronizar agora", checkout, cadastro, senha; criar ou editar feature pelo console; alerta de flag esquecida; opt-in do escritório; recorte por empresa-cliente.

## 16. Perguntas em aberto (nenhuma bloqueia o dev)

**P-ROM-01. Como reconhecer o "login do Tony"?**
- a) Papel derivado `PLATFORM_OWNER` pela variável `TAXIFY_PLATFORM_OWNER_LOGINS` (subconjunto dos admins da plataforma). **(recomendado e aplicado:** ninguém se promove pelo console; troca de dono passa pela EC2, de propósito)
- b) Coluna `platform_owner` em `users`, marcada pelo console (exige um dono para marcar outro).
- c) E-mail fixo no código (não recomendado: troca exige deploy e expõe o e-mail no repositório).

**P-ROM-02. Acionar o kill switch das features "exige Tony" num incidente?**
- a) Como decidido: acionar e soltar, só o dono (contorno: rebaixar para `DEVELOPMENT`).
- b) Qualquer admin **aciona**; só o dono **solta**. **(recomendado: desligar é a direção segura, e o incidente não espera)**
- Impacto: b) muda uma linha da ROM-RN-04 e o CT-11 (o kill switch da calc passa a dar 200 para acionar).

**P-ROM-03. "Só o Tony" para `GENERAL` vale para toda feature ou só para as "exige Tony"?**
- a) Toda feature, entrando ou saindo de `GENERAL`. **(aplicado: abrir para todos é a decisão de produto mais forte)**
- b) Só as features "exige Tony"; as outras, qualquer admin.

## Decisões do Tony (2026-11-29)
- **P-ROM-01:** papel `PLATFORM_OWNER` = admin da plataforma com login em `TAXIFY_PLATFORM_OWNER_LOGINS` (recomendação aceita).
- **P-ROM-02:** kill switch das features "exige Tony": qualquer admin da plataforma DESLIGA; só o `PLATFORM_OWNER` religa (recomendação aceita).
- **P-ROM-03:** GENERAL só com o `PLATFORM_OWNER`, tanto para ENTRAR quanto para SAIR de GENERAL (recomendação aceita).
