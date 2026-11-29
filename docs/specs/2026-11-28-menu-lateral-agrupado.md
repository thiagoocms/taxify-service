# Menu lateral agrupado (grupos recolhíveis)

## 1. Status e decisões

| Item | Situação |
|---|---|
| Estrutura do menu | **Aprovada pelo Tony em 2026-11-28** (seção 4). Pronta para implementação |
| Escopo | **Só front** (`taxify-front`). Nenhuma rota existente muda; entra **uma rota nova de leitura** (`/reforma/aliquotas-ibs-cbs`, sobre o `GET /reform/ibs-cbs-rates` que já existe). Sem backend, sem migration, sem variável `TAXIFY_*` |
| NFC-e e CT-e no menu | Ocultos por **constante de build** (`environment.features.nfceCteMenu`, padrão `false`) até as telas do NSU (B-NSU-10, F-NSU-04 e F-NSU-05) estarem em produção (MENU-RN-07) |
| Calculadora | **Fora desta entrega.** O Tony não definiu o que ela calcula; pergunta P-MENU-01, com recomendação |
| Quem implementa | O mesmo agente do front do NSU, na ordem da seção 13 |
| Perguntas | P-MENU-01 (Calculadora) não bloqueia esta entrega, só a futura. P-MENU-02 a P-MENU-04 têm recomendação aceitável |

## 2. Problema e objetivo

O menu lateral (`src/app/shared/layout/sidebar/`) é uma lista plana de 13 links, com só "Cadastro" recolhível e
"Reforma Tributária" e "Plataforma" como rótulos soltos. Com NFC-e, CT-e, Alíquotas e a Calculadora chegando, a lista
passa de 20 itens e o Fiscal perde tempo procurando a tela. Objetivo: agrupar por trabalho (documentos, conferência,
Reforma, cadastro), com grupos recolhíveis, sem mudar nenhum endereço (favoritos e links dos e-mails continuam valendo).

Como medir: nenhum link quebrado (todas as rotas de hoje continuam abrindo); no paralelo de uma semana, nenhum
chamado "não acho a tela X" do time Fiscal.

## 3. Usuários e cenário

| Perfil | O que vê |
|---|---|
| ADMIN do escritório | Tudo do escritório (o `can()` do `AuthService` devolve `true` para ADMIN) |
| FISCAL | Os itens das permissões que tem (`INVOICES_VIEW`, `INVOICES_SYNC`, `TAX_ASSESSMENT_VIEW`, `COMPANIES_VIEW`, `PLANS_VIEW`) |
| Admin da plataforma | O mesmo que o perfil dele no escritório, mais o grupo "Plataforma" (`platformAdmin` do `GET /firm-access`) |
| Escritório bloqueado ou em teste | O mesmo menu: as telas continuam abrindo em somente leitura (F1-RN-08). O menu não muda por situação do escritório nem por serviço do plano (como hoje) |

Frequência: o menu é usado em toda navegação. No celular (390 px) ele é gaveta.

## 4. Estrutura aprovada

Ordem fixa, de cima para baixo. "Visível se" é a regra de cada item; o grupo some quando nenhum item dele está visível
(MENU-RN-03).

| Grupo | Item (rótulo) | Rota | Visível se | Observação |
|---|---|---|---|---|
| (solto) | Início | `/home` | sempre | ativo só com a rota exata, como hoje |
| (solto) | Pendências | `/pendencias` | `INVOICES_VIEW` | |
| **Documentos fiscais** | NF-e | `/notas-fiscais` | `INVOICES_VIEW` | tela de Notas fiscais atual; rótulo muda de "Notas fiscais" para "NF-e" (MENU-RN-08) |
| | NFC-e | `/notas-fiscais?tipo=NFCE` | `INVOICES_VIEW` **e** `nfceCteMenu` | atalho para a mesma lista filtrada (MENU-RN-08) |
| | CT-e | `/ct-e` | `INVOICES_VIEW` **e** `nfceCteMenu` | tela própria do F-NSU-05 (MENU-RN-09) |
| | NFS-e | `/notas-servico` | `INVOICES_VIEW` | rótulo muda de "Notas de serviço" para "NFS-e" |
| | Manifestação | `/manifestacao` | `INVOICES_VIEW` | |
| | Captura de XML | `/captura` | `INVOICES_SYNC` | |
| **Conferência e apuração** | Auditoria | `/auditoria` | `INVOICES_VIEW` | |
| | Fronteira PE | `/fronteira` | `INVOICES_VIEW` | |
| | Retenções | `/retencoes` | `INVOICES_VIEW` | |
| | Apuração | `/apuracao` | `TAX_ASSESSMENT_VIEW` | também ativo em `/apuracao/:companyId` |
| | Relatórios | `/relatorios` | `TAX_ASSESSMENT_VIEW` | |
| **Reforma Tributária** | Alíquotas IBS/CBS | `/reforma/aliquotas-ibs-cbs` (**nova**) | `INVOICES_VIEW` **ou** `TAX_ASSESSMENT_VIEW` | só leitura (MENU-RN-10) |
| | Crédito de estoque | `/reforma/credito-estoque` | `stockCreditEnabled()` **e** `TAX_ASSESSMENT_VIEW` | regra de hoje (`showStockCredit`) |
| | ~~Calculadora~~ | — | — | **fora desta entrega** (P-MENU-01) |
| **Cadastro** | Empresas | `/cadastro/empresas` | `COMPANIES_VIEW` | |
| | Planos | `/cadastro/planos` | `PLANS_VIEW` | |
| | Usuários | `/cadastro/usuarios` | ADMIN do escritório (`isAdmin`) | |
| **Plataforma** | Escritórios | `/plataforma/escritorios` | `platformAdmin` | hoje é o link "Plataforma" |
| | Captura (plataforma) | `/plataforma/captura` | `platformAdmin` **e** `capturePanelPlatformEnabled === true` | regra de hoje |
| | Alíquotas IBS/CBS (edição) | `/plataforma/aliquotas-ibs-cbs` | `platformAdmin` | tela de edição atual, sem mudança |
| (solto) | Ajuda | `/ajuda` | sempre | também ativo em `/ajuda/:id` |

**Reaproveitado (já existe):**
- Permissões e `can()`: `core/services/auth.service.ts`; guards por rota: `app.routes.ts` (`permissionGuard`,
  `platformAdminGuard`, `stockCreditGuard`).
- `platformAdmin` e `capturePanelPlatformEnabled`: `core/models/firm-access.model.ts` (`GET /firm-access`).
- `stockCreditEnabled`: `core/services/reform-features.service.ts` (`GET /reform/features`).
- Leitura das alíquotas para qualquer usuário logado do escritório: `GET /api/v1/reform/ibs-cbs-rates`
  (`rest/ReformResource.java`, AL-RN-06), já consumida por `IbsCbsRateService.reference()` e pelo componente
  `features/reform/ibs-cbs-reference` (usado na conferência da empresa e no detalhe da nota). **Não existe tela de
  consulta para o escritório**: a única tela é a de edição, `/plataforma/aliquotas-ibs-cbs`, com `platformAdminGuard`,
  sobre `PUT /platform/ibs-cbs-rates/{year}` (`rest/PlatformIbsCbsRateResource.java`, `@PlatformAdminOnly`). A edição
  continua só da plataforma (P-AL-02).
- Gaveta no celular: `shell.component` já tem `sidebarOpen`, backdrop e fecha ao clicar em link (abaixo de 768 px).

## 5. Histórias

- Como FISCAL, quero o menu agrupado por tipo de trabalho, para achar a tela sem ler 20 itens.
- Como FISCAL, quero recolher os grupos que não uso e que o navegador lembre disso, para o menu ficar do meu jeito.
- Como FISCAL, quero que, ao abrir um link direto (e-mail, favorito), o grupo da tela abra sozinho, para eu ver onde estou.
- Como FISCAL, quero consultar as alíquotas de IBS/CBS por ano, com o status e o fundamento, para conferir a referência
  que o Taxify usa sem pedir à CS Hub.
- Como usuário de teclado ou leitor de tela, quero abrir e fechar grupos e a gaveta pelo teclado, sabendo o estado de
  cada grupo.

## 6. Regras de negócio

| RN | Regra |
|---|---|
| **MENU-RN-01 Estrutura** | Grupos, itens, ordem, rótulos, rotas e visibilidade exatamente como a seção 4. O menu é montado a partir de uma **configuração em dados** (lista de grupos com `id`, rótulo, ícone e itens; cada item com rótulo, ícone, rota, `queryParams`, função de visibilidade e função de "ativo"), não de HTML repetido. Ids de grupo estáveis: `documents`, `conference`, `reform`, `registry`, `platform` |
| **MENU-RN-02 Rotas** | Nenhuma rota existente muda, nem seus guards. Entram só `/reforma/aliquotas-ibs-cbs` (MENU-RN-10) e, pelo F-NSU-05, `/ct-e` e `/ct-e/:id` (MENU-RN-09). Os redirects de hoje (`/companies`, `/planos`, `/usuarios`, `/reforma`, `/plataforma`) continuam |
| **MENU-RN-03 Permissão** | Item sem permissão **não é renderizado** (nem desabilitado, nem escondido por CSS). Grupo sem nenhum item visível **não é renderizado** (nem o cabeçalho). O menu é conveniência: quem garante o acesso continua sendo o guard da rota e o backend |
| **MENU-RN-04 Recolher** | Cada grupo tem um botão de cabeçalho que alterna aberto/fechado. Grupo fechado **não deixa os itens no DOM** (`@if`) ou usa `hidden`, para os links não receberem foco pelo Tab. Sai o truque atual de `max-height: 200px` (corta grupo com mais de 4 itens e deixa link escondido focável). Itens soltos (Início, Pendências, Ajuda) não recolhem |
| **MENU-RN-05 Estado lembrado** | Só a escolha **explícita** do usuário (clique no cabeçalho) é gravada, em `localStorage`, chave `taxify.sidebar.groups.v1.<userId>` (`userId` do `AuthService`), valor JSON `{"documents":true,"conference":false,...}` só com booleanos e ids conhecidos. Leitura e escrita em `try/catch`: erro de storage (modo privado, cota, JSON inválido, valor não booleano) = ignora e usa o padrão, sem log e sem mensagem. Sem `userId` (não deveria acontecer na área logada) = não grava. Logout não apaga (é por usuário). Nada além do estado dos grupos é gravado. Grupo sem estado gravado começa **aberto** (P-MENU-03) |
| **MENU-RN-06 Grupo da rota atual** | A cada `NavigationEnd` (e na carga inicial), o grupo que contém o item ativo (MENU-RN-11) **abre**, mesmo que o estado gravado seja fechado. Essa abertura automática **não é gravada**. Se o usuário fechar o grupo da tela atual, ele fica fechado até a próxima navegação para uma URL que pertença a esse grupo. Rota sem item no menu (`/minha-conta`, `/integracoes/...`) não abre nada |
| **MENU-RN-07 NFC-e e CT-e ocultos** | Os itens NFC-e e CT-e só aparecem com `environment.features.nfceCteMenu === true`. **Padrão `false` em `environment.ts` e `environment.prod.ts`.** Liga-se trocando a constante em `environment.prod.ts` e gerando a imagem, **depois** que B-NSU-10, F-NSU-04 e F-NSU-05 estiverem em produção; ligar em produção segue a aprovação de deploy do Tony. Escolhida a constante de build, e não uma flag do `/firm-access`, porque esta entrega é só de front e as telas não dependem de `TAXIFY_SIEG_NSU_ENABLED` (a lista filtrada e a tela de CT-e leem o que já está na base). Alternativa na P-MENU-02 |
| **MENU-RN-08 NF-e e NFC-e na mesma lista** | Os dois itens abrem a mesma tela (`/notas-fiscais`). Contrato do parâmetro de URL `tipo`, que o F-NSU-04 passa a ler: `NFE` → `documentTypes: ["NFE"]`; `NFCE` → `["NFCE"]`; `NFE_NFCE` → `["NFE","NFCE"]`; **ausente ou inválido = `NFE`** (padrão do F-NSU-04). A lista **reage à mudança** de `queryParamMap` (não só ao `snapshot`), porque clicar em NFC-e estando em NF-e reaproveita o componente. Trocar o filtro na própria tela atualiza o `tipo` na URL (`replaceUrl: true`), preservando os outros parâmetros (`empresa`, `mes`, `cfops`). **Antes do F-NSU-04** (sem filtro de tipo), o item NF-e aponta para `/notas-fiscais` como hoje e o NFC-e está oculto pela MENU-RN-07 |
| **MENU-RN-09 Rota do CT-e** | A tela do F-NSU-05 fica em **`/ct-e`** (lista) e **`/ct-e/:id`** (detalhe), com `permissionGuard('INVOICES_VIEW')`. Isto fecha o "a critério do front" do F-NSU-05: `/notas-fiscais/ct-e` colidiria com `notas-fiscais/:id` e deixaria NF-e e CT-e ativos ao mesmo tempo |
| **MENU-RN-10 Consulta de alíquotas** | Rota nova `/reforma/aliquotas-ibs-cbs`, guard `permissionGuard` com `INVOICES_VIEW` **ou** `TAX_ASSESSMENT_VIEW` (se o guard atual só aceita uma permissão, criar a variante "qualquer uma de"). Tela **só leitura** sobre `IbsCbsRateService.reference()` (`GET /reform/ibs-cbs-rates`): uma linha por ano, ordem crescente (ordem do backend), colunas Ano, CBS (%), IBS estadual (%), IBS municipal (%), Status (selo com `IBS_CBS_RATE_STATUS_LABELS`/`TONES` e dica `IBS_CBS_RATE_STATUS_HINTS`), Gera achado (Sim/Não, de `generatesFindings`), Fundamento (`legalBasis`) e Ato oficial (link `sourceUrl`, `target=_blank`, `rel="noopener noreferrer"`). Alíquota nula = "—"; número no formato pt-BR com 4 casas, **só exibido como veio** (o front não calcula nada). Os `warnings` aparecem acima da tabela com o `text` do backend. Sem paginação (até 15 anos, 2026-2040). Erro na leitura = "Não foi possível carregar as alíquotas. Tente de novo." com botão "Tentar de novo". Para o admin da plataforma, link "Editar no console" para `/plataforma/aliquotas-ibs-cbs`. Funciona igual em teste e em escritório bloqueado (é GET) |
| **MENU-RN-11 Item ativo** | Um único item ativo por vez, com `aria-current="page"`. Regra por item: Início = `/home` exato; NF-e = caminho `/notas-fiscais` ou `/notas-fiscais/:id` com `tipo` diferente de `NFCE`; NFC-e = caminho `/notas-fiscais` com `tipo=NFCE`; CT-e = `/ct-e` e filhos; Apuração = `/apuracao` e filhos; Ajuda = `/ajuda` e filhos; Cadastro e Plataforma = cada item pelo seu prefixo; demais = prefixo da rota. O detalhe de uma NFC-e (`/notas-fiscais/:id`) marca NF-e (a URL não diz o tipo) |
| **MENU-RN-12 Gaveta (abaixo de 768 px; validado em 390 px)** | O botão do cabeçalho abre a gaveta (comportamento de hoje), com `aria-controls="app-sidebar"` e `aria-expanded`. Ao abrir, o foco vai para o primeiro item do menu; `Esc` fecha e devolve o foco ao botão; clicar no backdrop ou num link fecha (hoje). **Gaveta fechada fica `inert`** (ou `visibility: hidden`), para os links fora da tela não receberem foco. Largura `min(280px, 85vw)`; rolagem vertical própria; rótulo longo quebra linha, sem cortar texto. Recolher grupo dentro da gaveta **não** fecha a gaveta. No desktop, o menu continua fixo e sem gaveta |
| **MENU-RN-13 Acessibilidade** | `<nav aria-label="Menu principal">`. Cabeçalho do grupo é `<button type="button">` com `aria-expanded` e `aria-controls="nav-group-<id>"`; o contêiner do grupo tem esse `id` e `role="group"` com `aria-labelledby` apontando o cabeçalho. Enter e Espaço alternam (nativo do botão). Ordem de Tab = ordem visual. Ícones com `aria-hidden="true"`; o chevron não é anunciado. Foco visível com o anel que já existe (`:focus-visible`). Contraste dos textos igual ao de hoje |

## 7. Contrato da API

Nenhuma rota nova nem alterada. Usadas como estão:

| Rota | Quem acessa | Uso |
|---|---|---|
| `GET /api/v1/firm-access` | qualquer usuário logado | `platformAdmin`, `capturePanelPlatformEnabled` |
| `GET /api/v1/reform/features` | qualquer usuário logado | `stockCredit.enabled` |
| `GET /api/v1/reform/ibs-cbs-rates` | qualquer usuário logado do escritório (também em teste e bloqueado) | tela da MENU-RN-10: `{ years: [{year, cbsRate, ibsStateRate, ibsMunicipalRate, status, generatesFindings, legalBasis, sourceUrl}], warnings: [{year, type, text}] }` |
| `POST /api/v1/integrations/xmls` (+ `/totais`) com `documentTypes` | `INVOICES_VIEW` | contrato da spec do NSU (6.1), via F-NSU-04 |

Sem codes de erro novos.

## 8. Modelo de dados e variáveis

- Banco: nenhuma mudança.
- Variáveis `TAXIFY_*`: nenhuma.
- Front: `environment.features.nfceCteMenu: boolean` em `environment.ts` e `environment.prod.ts`, **padrão `false`**.
  Quem liga: o dev, num commit próprio, depois da aprovação do Tony (MENU-RN-07).
- `localStorage`: chave da MENU-RN-05 (só booleanos de grupo, sem dado de cliente).

## 9. Logs

Nenhum log novo. Erro de `localStorage` é engolido sem `console.*`.

## 10. Critérios de aceite

| CA | Dado / Quando / Então | RN |
|---|---|---|
| CA-MENU-01 | Dado um ADMIN do escritório que não é admin da plataforma, com Crédito de estoque desligado e `nfceCteMenu = false`, quando abre o sistema, então vê, nesta ordem: Início, Pendências, Documentos fiscais (NF-e, NFS-e, Manifestação, Captura de XML), Conferência e apuração (Auditoria, Fronteira PE, Retenções, Apuração, Relatórios), Reforma Tributária (Alíquotas IBS/CBS), Cadastro (Empresas, Planos, Usuários), Ajuda; sem "Plataforma", sem NFC-e, CT-e e Calculadora | 01, 03, 07 |
| CA-MENU-02 | Dado um FISCAL só com `INVOICES_VIEW`, então não vê Captura de XML, Apuração, Relatórios, Crédito de estoque nem o grupo Cadastro inteiro (cabeçalho incluído); vê Alíquotas IBS/CBS | 03 |
| CA-MENU-03 | Dado um usuário sem `INVOICES_VIEW`, `INVOICES_SYNC` e `TAX_ASSESSMENT_VIEW`, então os grupos Documentos fiscais, Conferência e apuração e Reforma Tributária não aparecem | 03 |
| CA-MENU-04 | Dado o admin da plataforma com `capturePanelPlatformEnabled = false`, então o grupo Plataforma tem Escritórios e Alíquotas IBS/CBS (edição); com `true`, também Captura (plataforma) | 01, 03 |
| CA-MENU-05 | Dado um usuário que fechou "Conferência e apuração", quando recarrega a página em `/home`, então o grupo continua fechado; outro usuário no mesmo navegador vê o grupo aberto | 05 |
| CA-MENU-06 | Dado o `localStorage` com valor inválido na chave, ou indisponível (lança exceção), então o menu abre com todos os grupos abertos, sem erro no console e sem quebrar a tela | 05 |
| CA-MENU-07 | Dado "Conferência e apuração" gravado como fechado, quando o usuário abre o link direto `/fronteira`, então o grupo abre e Fronteira PE fica ativo; ao ir para `/home` e recarregar, o grupo volta fechado (a abertura automática não foi gravada) | 06 |
| CA-MENU-08 | Dado o grupo fechado, quando o usuário navega com Tab, então nenhum link do grupo recebe foco; o cabeçalho anuncia `aria-expanded="false"` | 04, 13 |
| CA-MENU-09 | Dada a tela em 390 px, quando o usuário abre a gaveta pelo botão, então o foco vai ao primeiro item; `Esc` fecha e o foco volta ao botão; com a gaveta fechada, Tab não alcança nenhum link do menu; nenhum rótulo é cortado | 12 |
| CA-MENU-10 | Dadas as rotas de hoje (`/home`, `/pendencias`, `/notas-fiscais`, `/notas-fiscais/:id`, `/notas-servico`, `/manifestacao`, `/captura`, `/auditoria`, `/fronteira`, `/retencoes`, `/apuracao`, `/apuracao/:companyId`, `/relatorios`, `/reforma/credito-estoque`, `/cadastro/*`, `/plataforma/*`, `/ajuda`, `/ajuda/:id`, `/minha-conta`) e os redirects, então todas abrem como antes, com os mesmos guards | 02 |
| CA-MENU-11 | Dado um FISCAL com `INVOICES_VIEW`, quando abre Alíquotas IBS/CBS, então vê os anos em ordem crescente com status, "Gera achado", fundamento e link, e os avisos `warnings`; não há botão de editar; o admin da plataforma vê "Editar no console" | 10 |
| CA-MENU-12 | Dado um usuário sem `INVOICES_VIEW` e sem `TAX_ASSESSMENT_VIEW`, quando digita `/reforma/aliquotas-ibs-cbs`, então o guard barra como as outras rotas protegidas | 10 |
| CA-MENU-13 | Dado `nfceCteMenu = true` e F-NSU-04/05 entregues, quando o usuário clica em NFC-e, então a lista abre com `tipo=NFCE`, filtro "NFC-e" marcado e só NFC-e; clicando em NF-e em seguida, a lista volta para NF-e sem recarregar a página; só um dos dois itens fica ativo | 08, 11 |
| CA-MENU-14 | Dado `nfceCteMenu = true`, quando o usuário clica em CT-e, então abre `/ct-e` e só CT-e fica ativo; em `/notas-fiscais/123`, NF-e fica ativo | 09, 11 |
| CA-MENU-15 | Dado escritório bloqueado, então o menu é o mesmo do escritório liberado e Alíquotas IBS/CBS abre normalmente | 03, 10 |

## 11. Casos de teste

Dados fictícios: escritório "Escritório Exemplo", usuários `fiscal@exemplo.test` (id `u-101`) e
`admin@exemplo.test` (id `u-102`).

| CT | Cenário | Esperado |
|---|---|---|
| CT-MENU-01 | `u-102` ADMIN, não plataforma, estoque desligado, flag `false` | 3 itens soltos e 4 grupos, na ordem do CA-MENU-01; links: 2 (Início, Pendências) + 4 + 5 + 1 + 3 + 1 (Ajuda) = 16 |
| CT-MENU-02 | `u-101` só `INVOICES_VIEW` | Links: Início, Pendências, NF-e, NFS-e, Manifestação, Auditoria, Fronteira PE, Retenções, Alíquotas IBS/CBS, Ajuda = 10; sem cabeçalho "Cadastro" no DOM |
| CT-MENU-03 | `u-101` só `TAX_ASSESSMENT_VIEW`, estoque ligado | Conferência e apuração só com Apuração e Relatórios; Reforma com Alíquotas e Crédito de estoque; sem grupo Documentos fiscais |
| CT-MENU-04 | `u-101` só `COMPANIES_VIEW` | Início, Cadastro (Empresas), Ajuda; nenhum outro grupo |
| CT-MENU-05 | `u-101` fecha Documentos e Reforma; recarrega | `localStorage["taxify.sidebar.groups.v1.u-101"] = {"documents":false,"reform":false}` (ou com os demais `true`); os dois fechados |
| CT-MENU-06 | Em seguida, login de `u-102` no mesmo navegador | Todos abertos (chave de `u-102` ausente) |
| CT-MENU-07 | Chave com `"{lixo"`; depois com `{"documents":"sim","xpto":false}` | Primeiro: todos abertos, sem erro. Segundo: `documents` aberto (valor não booleano ignorado), `xpto` ignorado |
| CT-MENU-08 | `localStorage.getItem`/`setItem` lançando `SecurityError` (mock) | Menu funciona; clique alterna o grupo em memória; nada no console |
| CT-MENU-09 | `conference` gravado `false`; abrir `/apuracao/42` direto | Grupo aberto, Apuração ativo; storage continua `false` |
| CT-MENU-10 | Em `/fronteira`, usuário fecha o grupo; navega para `/auditoria` | Grupo reabre (nova URL do grupo) |
| CT-MENU-11 | Em `/minha-conta` | Nenhum grupo muda de estado; nenhum item ativo |
| CT-MENU-12 | Grupo fechado + Tab a partir de Início | Foco vai ao próximo cabeçalho/item visível, nunca a link interno do grupo |
| CT-MENU-13 | 390 x 844 (Chrome headless): abrir gaveta, Tab, Esc | Foco no primeiro item; Esc fecha; foco no botão do cabeçalho; print sem rótulo cortado ("Conferência e apuração" pode quebrar em 2 linhas) |
| CT-MENU-14 | 390 px, gaveta fechada, Tab desde o botão do menu | Foco vai ao conteúdo da página, não a link da gaveta |
| CT-MENU-15 | Alíquotas com resposta fictícia: 2026 `LAW` CBS 0.9000, IBS est. 0.1000, IBS mun. `null`; 2027 `PENDING` tudo `null`; warning 2027 | Linha 2026: "0,9000", "0,1000", "—", selo "Lei", Gera achado "Não" (veio `false` do backend: o front não recalcula); 2027 "—" nas três, "Pendente"; aviso de 2027 acima da tabela |
| CT-MENU-16 | `GET /reform/ibs-cbs-rates` responde 500 | Mensagem de erro e "Tentar de novo"; segunda tentativa com 200 mostra a tabela |
| CT-MENU-17 | Flag `true`: `/notas-fiscais?empresa=7&tipo=NFCE` | Filtro NFC-e, `documentTypes: ["NFCE"]` na lista e nos totais; NFC-e ativo; trocar para "NF-e e NFC-e" na tela muda a URL para `tipo=NFE_NFCE` mantendo `empresa=7`, e NF-e fica ativo |
| CT-MENU-18 | Flag `true`: `/notas-fiscais?tipo=XPTO` | Tratado como `NFE`; NF-e ativo |
| CT-MENU-19 | Build com flag `false` e acesso direto a `/ct-e` | O menu não mostra CT-e; a rota segue a regra do F-NSU-05 (a flag só esconde o item, não a rota) |
| CT-MENU-20 | Escritório bloqueado (`readOnly = true`) | Menu idêntico ao CT-MENU-01; Alíquotas abre |
| CT-MENU-21 | Todas as rotas do CA-MENU-10 por URL direta, com e sem permissão | Mesmo resultado de antes da mudança (comparar com o `master`) |

Isolamento entre escritórios: o menu não lê dado de empresa; o único dado do backend novo na tela é a tabela global de
alíquotas (texto de lei). Concorrência, fuso e virada de mês: não se aplicam (sem rotina, sem data calculada no front).

## 12. Tarefas

| Tarefa | Agente | O quê | Depende de |
|---|---|---|---|
| F-MENU-01 | frontend | Configuração em dados do menu (MENU-RN-01) e novo template do `sidebar.component`: grupos, ordem, rótulos, visibilidade (MENU-RN-03), item ativo (MENU-RN-11, sem NFC-e/CT-e ainda), recolher sem `max-height` (MENU-RN-04), acessibilidade (MENU-RN-13). Flag `environment.features.nfceCteMenu = false` nos dois `environment` (MENU-RN-07). Itens NFC-e e CT-e já na configuração, ocultos pela flag | — |
| F-MENU-02 | frontend | Estado lembrado por usuário (MENU-RN-05) num serviço pequeno com `try/catch`, e abertura do grupo da rota atual em `NavigationEnd` (MENU-RN-06) | F-MENU-01 |
| F-MENU-03 | frontend | Gaveta em 390 px: `inert` quando fechada, foco ao abrir, `Esc`, `aria-controls`/`aria-expanded` no botão do `header`, largura e quebra de rótulo (MENU-RN-12) | F-MENU-01 |
| F-MENU-04 | frontend | Tela `/reforma/aliquotas-ibs-cbs` só leitura e guard "qualquer uma de" (MENU-RN-10) | — |
| F-MENU-05 | frontend | Ligação com o NSU: no F-NSU-04, parâmetro `tipo` lido de `queryParamMap` (reativo) e escrito ao trocar o filtro (MENU-RN-08); no F-NSU-05, rotas `/ct-e` e `/ct-e/:id` (MENU-RN-09); regras de ativo de NF-e/NFC-e/CT-e (MENU-RN-11). A flag continua `false` | F-MENU-01, F-NSU-04, F-NSU-05 |
| F-MENU-06 | frontend | Ligar `nfceCteMenu = true` em `environment.prod.ts`, commit separado | B-NSU-10, F-NSU-04, F-NSU-05 e F-MENU-05 em produção; aprovação do Tony |
| Q-MENU-1 | QA | Testes unitários do menu (visibilidade por perfil, storage com erro, grupo da rota atual) e CT-MENU-01 a 16, 20 e 21 com Chrome headless em 1280 px e 390 px | F-MENU-01 a 04 |
| Q-MENU-2 | QA | CT-MENU-17 a 19 com build de flag `true` local | F-MENU-05 |

## 13. Ordem junto com o front do NSU

1. **F-MENU-01, F-MENU-02, F-MENU-03 e F-MENU-04** (não dependem do NSU; podem ir para produção sozinhas, com a flag
   `false`). Q-MENU-1.
2. **F-NSU-04** (filtro de tipo na lista) e **F-NSU-05** (tela de CT-e em `/ct-e`), já seguindo MENU-RN-08 e MENU-RN-09,
   junto com **F-MENU-05**. Q-MENU-2 junto com o Q-NSU-3.
3. Demais tarefas do front do NSU (F-NSU-01 a 03) na ordem da spec do NSU; não tocam no menu.
4. **F-MENU-06** só depois do go-live das telas do NSU.

## 14. Riscos, pré-requisitos e fora do escopo

**Riscos**
- Mudança de rótulo ("Notas fiscais" → "NF-e", "Notas de serviço" → "NFS-e", "Plataforma" → grupo com "Escritórios"):
  textos da Ajuda que citem o caminho antigo ficam desatualizados. O QA procura esses rótulos na Ajuda e lista o que
  achar; a atualização do texto é tarefa à parte.
- Grupos todos abertos por padrão deixam o menu longo no primeiro uso (P-MENU-03).
- A flag de build exige nova imagem para ligar (P-MENU-02).

**Pré-requisitos de go-live:** nenhum jurídico, SES ou infra. Deploy na EC2 com aprovação do Tony, como sempre.

**Fora do escopo**
- Calculadora (P-MENU-01).
- Mudar títulos das telas, rotas ou guards existentes.
- Menu por serviço do plano ou por situação do escritório.
- Guardar o estado do menu no backend (entre navegadores).
- Edição de alíquotas por usuário de escritório (continua só a plataforma, P-AL-02).

## 15. Perguntas em aberto

| P | Pergunta | Opções | Recomendação | Impacto | Bloqueia? |
|---|---|---|---|---|---|
| P-MENU-01 | O que a Calculadora da Reforma calcula? | (a) simulação de IBS/CBS de uma operação: valor, NCM, cClassTrib e ano; (b) comparação carga atual × carga na Reforma; (c) outra | **(a)**, com o cálculo e a **memória de cálculo vindos do backend** (endpoint novo, por exemplo `POST /reform/simulations`), usando só as alíquotas por ano já cadastradas (`ibs_cbs_rates`, só `LAW` como resultado e `PENDING`/`ESTIMATE` como referência marcada) e a tabela oficial de cClassTrib da F1a para redução; nenhuma alíquota, redução ou regra no front. Sem fonte oficial para algum elemento, ele aparece como "a validar pelo Fiscal" | Precisa de spec própria (backend + front) e das regras fiscais com fonte (LC 214/2025, artigos a indicar pelo Fiscal). (b) exige alíquotas de ICMS/PIS/COFINS/ISS por empresa e é bem maior | Não bloqueia esta entrega; bloqueia o item Calculadora |
| P-MENU-02 | Constante de build ou flag do `/firm-access` para NFC-e/CT-e? | (a) constante de build; (b) campo novo no `GET /firm-access` ligado por `TAXIFY_*` | **(a)**: esta entrega é só front, e as telas não dependem de configuração do ambiente | (b) permite ligar sem nova imagem, mas exige tarefa de backend | Não |
| P-MENU-03 | Estado inicial dos grupos sem preferência gravada | (a) todos abertos; (b) só o grupo da rota atual aberto | **(a)**: ninguém "perde" um item na primeira vez; quem quiser recolhe | (b) deixa o menu curto, mas esconde telas de quem nunca recolheu nada | Não |
| P-MENU-04 | Quem vê a consulta de alíquotas | (a) `INVOICES_VIEW` ou `TAX_ASSESSMENT_VIEW`; (b) qualquer usuário logado, como o backend | **(a)**: as alíquotas servem à conferência e à apuração; quem só cadastra empresa não precisa | (b) é só trocar a regra de visibilidade e do guard | Não |
