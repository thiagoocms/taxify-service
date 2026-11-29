# Contexto de trabalho: a empresa e o período acompanham o usuário entre as telas

Spec do po-taxify, escrita em 2026-11-28 a pedido do Tony (arquivo datado de 2026-11-29). Prefixo das regras: `CTX`.

## 1. Status e decisões

| Item | Situação |
|---|---|
| Escopo | **Só front** (`taxify-front`). Nenhuma rota, migration ou variável nova. Confirmado no código: a NFS-e já recebe intervalo (`ServiceInvoiceFilter` com `dataEmissaoInicio`/`dataEmissaoFim`, `core/services/service-invoice.service.ts`), então a padronização dos filtros da NFS-e não pede backend por causa desta spec. |
| Pronto para implementar | CTX-RN-01 a 25, com as recomendações de P-CTX-01 a 05 aplicadas como padrão. |
| Depende do Tony (produto, não fiscal) | **P-CTX-01**: o que fazer quando o intervalo cruza meses e o usuário abre uma tela mensal. A recomendação está aplicada e é aceitável. Se a resposta for outra, muda uma função pura e três casos de teste. **Não bloqueia o início do F-CTX-01.** |
| Regra fiscal | Nenhuma. A spec só trata de navegação e filtro; nenhum valor é calculado. |
| Coordenação | A tela de NFS-e está sendo padronizada com os filtros da NF-e por outro dev. A seção 7.3 vale nos dois desenhos (mês ou intervalo). A tarefa F-CTX-06 entra **depois** do merge dessa padronização. |

## 2. Problema e objetivo

Hoje cada tela guarda o próprio filtro, e isso gera duas memórias que não conversam:
- **Empresa.** Já existe uma memória parcial, `CurrentCompanyService` (`core/services/current-company.service.ts`, `sessionStorage` `taxify_current_company`, limpa ao sair). Ela é usada por NF-e/NFC-e, CT-e, Manifestação, NFS-e, Relatórios e Fronteira (só PE), mas não pela Auditoria.
- **Período.** Não existe memória comum. O período fica em cada tela:
  - NF-e/NFC-e: chips `current-month | last-month | last-90 | all | custom` em `invoice-xml-list.component.ts`, mais a busca guardada no `InvoiceStateService`;
  - CT-e: chips sem "Todo o período" e com limite de 366 dias (`cte-filter.ts`, URL `periodo`/`de`/`ate`);
  - NFS-e: `month-nav`, padrão no mês atual;
  - Apuração, Retenções, Auditoria e Relatórios: `month-nav`, padrão no **mês anterior** (`previousMonth()`);
  - Fronteira: o mês do extrato, padrão no último importado;
  - Pendências: competência opcional, padrão "Todas".

O efeito é que o Fiscal confere as notas de outubro da empresa X e, quando abre Apuração, Retenções ou Relatórios, precisa escolher outubro de novo (e, na Auditoria, também a empresa). Isso se repete dezenas de vezes por dia no fechamento.

**Objetivo:** escolher a empresa e o período uma vez e tê-los valendo nas telas seguintes, sem esconder do usuário o que está aplicado.

**Como medir:** não há telemetria no front e não vamos criar uma (LGPD). A medida é o roteiro do Q-CTX-03, que percorre NF-e, Apuração do mês, Retenções, Relatórios e Auditoria da mesma empresa e mês:
- hoje são 4 escolhas de mês e 2 de empresa;
- depois da entrega, deve ser 0 de cada.

Além disso, o Fiscal da CS Hub dá um retorno depois de uma semana de uso. Como nada é calculado, não há período de paralelo.

## 3. Usuários e cenário

| Perfil | Uso |
|---|---|
| FISCAL | Passa o dia em uma empresa por vez: notas, apuração, retenções, relatórios, auditoria. É o principal beneficiado. Vê só a carteira dele (`users_companies`). |
| ADMIN | O mesmo, sobre o escritório inteiro. |
| Admin da plataforma (CS Hub) | O console `/plataforma/*` não lê nem escreve o contexto. |
| Escritório bloqueado (somente leitura) ou em teste grátis | Funciona igual: o contexto é só navegação e não escreve nada no servidor. Não entra em nenhum serviço do plano. |

## 4. Histórias

- **H1.** Como FISCAL, quero escolher a empresa e o mês na lista de notas e abrir a Apuração, as Retenções e os Relatórios já nesse mês e nessa empresa, para não repetir o filtro.
- **H2.** Como FISCAL, quero ver no cabeçalho qual empresa e qual período estão valendo, e poder limpar, para não conferir a empresa errada.
- **H3.** Como FISCAL, quero que um link recebido de um colega abra exatamente a empresa e o mês do link, mesmo que eu estivesse em outra.
- **H4.** Como ADMIN, quero que as telas da carteira (Pendências, Captura, Apuração geral) continuem mostrando o escritório inteiro, sem perder a empresa que eu estava conferindo.

## 5. Regras de negócio

### 5.1 O contexto

| RN | Regra |
|---|---|
| CTX-RN-01 | **O contexto de trabalho** é `{ company, period }`, um por aba do navegador. Ele pertence a um par `userId` + `tenantId`, os dois lidos do token: `userId` já existe em `AuthService`, e `tenantId` é a claim emitida em `TokenService.java:51`. Os dois campos são opcionais e independentes, então pode haver só empresa, só período, os dois ou nenhum. |
| CTX-RN-02 | **Onde fica:** `sessionStorage`, chave `taxify_work_context`, JSON `{ v: 1, userId, tenantId, company, period }`. Nada vai para o servidor, para o `localStorage` nem para log. Sem storage (aba privada, bloqueio), o contexto vale só na memória enquanto a página estiver aberta, como já faz o `CurrentCompanyService`. |
| CTX-RN-03 | **O que se guarda da empresa:** só `{ id, name, documentNumber, uf }`, o mínimo para o rótulo "NOME - CNPJ" do autocomplete e para o aceite da Fronteira. Hoje se guarda o `CompanyDTO` inteiro, e isso deixa de acontecer. |
| CTX-RN-04 | **Formas do período:**<br>• `{ kind: 'preset', preset: 'current-month' \| 'last-month' \| 'last-90' \| 'all' }`<br>• `{ kind: 'range', from: 'AAAA-MM-DD', to: 'AAAA-MM-DD' }`<br>• `{ kind: 'month', month: 'AAAA-MM' }`<br>Os presets são guardados **relativos** e resolvidos na hora da leitura, com a data de hoje do navegador. Assim, "Este mês" escolhido em 30/11 vira dezembro em 01/12. |
| CTX-RN-05 | **Migração:** na primeira leitura, se existir `taxify_current_company` e não existir `taxify_work_context`, a empresa antiga vira o `company` do contexto, reduzida conforme a CTX-RN-03, e a chave antiga é apagada. A migração acontece uma vez e não muda o período. |
| CTX-RN-06 | **Datas no fuso do navegador**, com as funções que o front já usa (`toMonth`, `shiftMonth`, `previousMonth` de `assessment-format`, `isoDate` de `cte-filter`). As funções de conversão recebem `today` por parâmetro, para o teste. Hoje o front todo usa a data local, e esta spec não muda isso (ver Riscos). |

### 5.2 Quem escreve o contexto

| RN | Regra |
|---|---|
| CTX-RN-07 | **Só uma ação explícita escreve.** Contam como ação explícita:<br>• escolher a empresa no autocomplete;<br>• clicar num chip de período;<br>• aplicar datas personalizadas válidas;<br>• usar as setas ou o quadro do `month-nav`;<br>• abrir uma URL com `empresa`/período (CTX-RN-10).<br>Não escrevem: o padrão da tela ao abrir, a restauração da busca guardada, o mês de reserva da Fronteira (CTX-RN-17) e o padrão usado quando a conversão não vale (CTX-RN-14). |
| CTX-RN-08 | Uma tela só escreve o campo que tem. A Manifestação só escreve `company`, e a Apuração geral só escreve `period`. O outro campo fica como estava. |
| CTX-RN-09 | **Limpar o campo Empresa** de uma tela não apaga o contexto: a tela fica sem empresa, mas a próxima tela que abrir ainda recebe a empresa. Esse é o comportamento atual do `bind()`. Para apagar o contexto, o usuário usa o "Limpar" do cabeçalho (CTX-RN-20). |

### 5.3 Precedência ao abrir uma tela

| RN | Regra |
|---|---|
| CTX-RN-10 | **A URL vence.** A ordem de prioridade é:<br>1. parâmetro presente e válido na URL (`empresa`; `mes=AAAA-MM`; `periodo` com o preset, e `de`/`ate` no personalizado);<br>2. a busca guardada da própria tela (só NF-e, CTX-RN-12);<br>3. o contexto;<br>4. o padrão da tela.<br>Quando o parâmetro da URL é aplicado, ele **passa a ser o contexto** (CTX-RN-07). Parâmetro ausente significa "não especificado": nesse caso vale o contexto. Parâmetro inválido (por exemplo, `mes=2026-13` ou uma data impossível) é ignorado sem aviso, como já fazem `cteFilterFromParams` e `isMonth`. |
| CTX-RN-11 | **URL com empresa inacessível.** Se a URL aponta para uma empresa de outro escritório ou fora da carteira, o `GET /companies/{id}` responde 404 (regra da plataforma, `TenantAccessService`). Nesse caso a tela mostra o estado vazio que já tem e **o contexto não muda**. Não há toast novo, e a mensagem não diz se a empresa existe. |
| CTX-RN-12 | **NF-e e a busca guardada (`InvoiceStateService`).** A busca guardada só é restaurada se tiver a mesma empresa **e** o mesmo período do contexto. Os presets são comparados pela chave, e o personalizado pelas datas. Se o contexto mudou em outra tela, a NF-e busca de novo com o contexto. Hoje só a empresa é comparada (`invoice-xml-list.component.ts:281`). |
| CTX-RN-13 | **URL desatualizada.** A tela aberta por um link (por exemplo, NF-e com `?empresa=&mes=`, vinda do "Ver notas" da Apuração) pode trocar de empresa ou de período. Quando isso acontece, a tela remove da URL os parâmetros que deixaram de valer (`replaceUrl`, preservando `cfops`, `tipo` etc.), para que recarregar não volte ao filtro do link. As telas que já escrevem o filtro na URL (CT-e, Apuração) apenas continuam escrevendo. |

### 5.4 Conversão do período entre as telas

Tipos de tela: **intervalo** (NF-e/NFC-e, CT-e e NFS-e, se ficar com chips) e **mensal** (Apuração geral e detalhe, Retenções, Auditoria, Relatórios, Fronteira e NFS-e, se continuar com `month-nav`).

| RN | Regra |
|---|---|
| CTX-RN-14 | **Do contexto para uma tela mensal** (`monthOf(period, today)`):<br>• `month M` → M;<br>• `current-month` → mês de hoje;<br>• `last-month` → mês anterior ao de hoje;<br>• `range` dentro de um mês → esse mês;<br>• `range` que cruza meses, `last-90` (sempre cruza) e `all` → **sem conversão**: a tela usa o próprio padrão (mês anterior na Apuração, Retenções, Auditoria e Relatórios; mês atual na NFS-e; último extrato na Fronteira) e mostra o aviso da CTX-RN-15. Recomendação de P-CTX-01. |
| CTX-RN-15 | **Aviso de não conversão:** texto ao lado do `month-nav`, com `role="status"`, por exemplo: "O período escolhido (15/10/2026 a 10/11/2026) tem mais de um mês. Mostrando outubro de 2026." Para `all`, o texto é: "Todo o período não se aplica aqui. Mostrando outubro de 2026." O aviso some quando o usuário escolhe um mês, e a escolha passa a ser o contexto. |
| CTX-RN-16 | **Do contexto para uma tela de intervalo:**<br>• `month M`, com M igual ao mês de hoje → preset `current-month`;<br>• `month M`, com M igual ao mês anterior → `last-month`;<br>• qualquer outro M → `custom`, do dia 01 ao último dia de M (ano bissexto incluído);<br>• presets e `range` → aplicados como estão.<br>Exceções do CT-e:<br>• `all` não existe no CT-e → padrão `current-month`, sem aviso extra;<br>• `range` com mais de `CTE_MAX_DAYS` (366) dias → padrão `current-month` com o aviso "O período escolhido passa de 366 dias. Mostrando este mês."<br>Nas duas exceções o contexto não muda. |
| CTX-RN-17 | **Fronteira.** A tela carrega como hoje (`periodo` nulo, o último extrato) e recebe a lista `periodos`. Se o mês convertido estiver nessa lista e for diferente do mostrado, ela carrega esse mês. Se não estiver, continua no último extrato e mostra: "Sem extrato de setembro de 2026 para esta empresa. Mostrando outubro de 2026." O contexto não muda. A Fronteira só aceita empresa de PE (ou sem UF), pelo `accept` atual do `bind`. Com empresa de outra UF no contexto, o campo não é preenchido e o contexto fica intacto. |

### 5.5 Telas e o que fazem com o contexto

| Tela (rota) | Empresa: lê / escreve | Período: lê / escreve | Observação |
|---|---|---|---|
| Notas fiscais NF-e/NFC-e (`/notas-fiscais`) | sim / sim | sim (intervalo) / sim | CTX-RN-12 e 13 |
| CT-e (`/ct-e`) | sim / sim | sim (intervalo) / sim | já escreve o filtro na URL |
| Notas de serviço (`/notas-servico`) | sim / sim | sim / sim | mensal ou intervalo, seção 7.3 |
| Manifestação (`/manifestacao`) | sim / sim | não tem período | |
| Relatórios (`/relatorios`) | sim / sim | sim (mensal) / sim | |
| Auditoria (`/auditoria`) | **sim / sim (novo)** | sim (mensal) / sim | hoje não usa a empresa lembrada |
| Fronteira (`/fronteira`) | sim, só PE / sim | sim (mensal) / sim | CTX-RN-17 |
| Apuração geral (`/apuracao`) | não (visão do escritório) | sim (mensal) / sim | `?mes=` da URL vence |
| Apuração da empresa (`/apuracao/:companyId?mes=`) | rota / sim | URL ou contexto / sim | abrir pela lista conta como ação explícita |
| Retenções (`/retencoes`) | **não preenche** / sim, se escolher | sim (mensal) / sim | visão da carteira (P-CTX-02) |
| Pendências (`/pendencias`) | **não preenche** / sim, se escolher | **não** (fica "Todas") / não | visão da carteira (P-CTX-02) |
| Captura, comparação, pedidos (`/captura*`) | não / não | não / não | fase 2, se pedirem |
| Crédito de estoque (`/reforma/credito-estoque`), Calculadora, Alíquotas | não / não | não / não | visão da carteira ou sem empresa |
| Detalhe da nota e do CT-e, Cadastro (`?empresa=`), Plataforma | não / não | não / não | |

| RN | Regra |
|---|---|
| CTX-RN-18 | **Telas sem empresa não perdem o contexto.** Abrir Pendências, Captura, Apuração geral ou a Plataforma não altera `company`. Ao voltar para a NF-e, a empresa continua lá. |
| CTX-RN-19 | **Empresa inválida no contexto** (FISCAL perdeu a empresa da carteira, empresa excluída, storage adulterado): o contexto é ignorado **sem erro**.<br>• Ao carregar a aplicação (shell), se houver `company`, o front faz **um** `GET /companies/{id}` por carga de página. Com 404 ou 403, apaga só o `company`, sem toast e sem log.<br>• Se uma tela usar a empresa do contexto e a API responder 404, a tela também apaga `company` e mostra o estado vazio, sem toast.<br>• Erro de rede ou 5xx não apaga nada. |

### 5.6 Indicador, limpeza e troca de usuário

| RN | Regra |
|---|---|
| CTX-RN-20 | **Indicador no cabeçalho** (`shared/layout/header`), entre a marca e a área do usuário, visível quando o contexto tem empresa ou período explícito.<br>• Texto: "**NOME DA EMPRESA** · Outubro de 2026", "· Este mês", "· 01/09/2026 a 15/11/2026" ou "· Todo o período".<br>• Nome cortado em 32 caracteres, com o nome inteiro no `title`.<br>• Botão "Limpar" (ícone x mais texto oculto "Limpar contexto"): apaga empresa e período. A tela aberta **mantém** os filtros dela; só as próximas deixam de ser preenchidas.<br>• Clicar no nome não navega. "Trocar" pelo cabeçalho fica para a fase 2 (P-CTX-03). |
| CTX-RN-21 | **Limpeza na saída e na troca de usuário.** O contexto é apagado:<br>• no logout (`AuthService.logout`);<br>• em todo login (`setSession`), mesmo que seja o mesmo usuário;<br>• quando o 401 encerra a sessão.<br>Na leitura, se `userId` ou `tenantId` do storage forem diferentes dos do token atual, o contexto é descartado. Isso cobre a troca de usuário ou de escritório na mesma aba e o storage adulterado. |
| CTX-RN-22 | **Abas independentes.** Cada aba tem o seu contexto. Uma aba nova pode começar vazia ou com uma cópia, conforme o navegador. A garantia de abrir a empresa certa está na URL (CTX-RN-10), não no contexto. |

### 5.7 Acessibilidade e tela estreita

| RN | Regra |
|---|---|
| CTX-RN-23 | **Acessibilidade.**<br>• O indicador é um `role="group"` com `aria-label="Contexto de trabalho"`, e o texto completo é lido ("Empresa NOME, período outubro de 2026").<br>• "Limpar" é um `button` com nome acessível.<br>• Depois de limpar, o foco vai para o `main` do shell (`tabindex="-1"`), e uma região `aria-live="polite"` anuncia "Contexto limpo".<br>• Os avisos das CTX-RN-15/16/17 usam `role="status"`.<br>• Contraste AA e foco visível (o padrão do `month-nav`). |
| CTX-RN-24 | **390 px.** O indicador vira um botão de ícone (prédio), com `aria-label` que traz o contexto completo e `aria-expanded`. Ele abre um painel com o nome inteiro (quebrando a linha), o período e "Limpar", com alvo de no mínimo 44 × 44 px. O painel fecha com Esc e com clique fora, e o foco volta para o botão. Sem rolagem horizontal. |
| CTX-RN-25 | **Sigilo.** O contexto não entra em `console.*`, em mensagens de erro nem em query de serviço externo. O CNPJ só aparece onde já aparece hoje: no campo da tela. O indicador mostra só o nome. |

## 6. Contrato da API

Nenhuma rota nova nem alterada. Rotas existentes usadas:
- `GET /companies/{id}` (revalidação, CTX-RN-19): 404 para empresa de outro escritório ou fora da carteira;
- a Fronteira `GET /?companyId&periodo` (lista `periodos`);
- as buscas atuais de cada tela.

Nenhum code de erro novo.

## 7. Desenho no front

### 7.1 Serviço
- **`core/services/work-context.service.ts`** (`WorkContextService`) substitui o `CurrentCompanyService`. Para reduzir o diff, ele mantém `company()`, `remember(company)` e `bind(control, destroyRef, accept)` com a mesma semântica e acrescenta:
  - `period()` e `rememberPeriod(period)`;
  - `monthFor(defaultMonth): { month, notice | null }`;
  - `rangeFor(options: { allowAll, maxDays }): { period, notice | null }`;
  - `clear()`.

  O `CurrentCompanyService` fica como reexportação por uma release, para não quebrar spec em andamento.
- **`shared/utils/work-period.ts`**: as funções puras `monthOf`, `toIntervalPeriod`, `samePeriod` e `periodLabel`, todas com `today` por parâmetro e cobertas por teste unitário.
- `AuthService` ganha `tenantId` (computed da claim) e chama `WorkContextService.clear()` no logout e no `setSession`. Para evitar dependência circular, use um evento ou um signal `sessionStarted`.

### 7.2 Parâmetros de URL (padrão)
`empresa=<uuid>` vale em todas as telas que têm empresa. `mes=AAAA-MM` vale nas mensais e continua aceito na NF-e. `periodo=<preset>`, com `de`/`ate` no personalizado, é o formato que o CT-e já usa. A NF-e passa a **ler** também `periodo`/`de`/`ate`. Escrever o filtro completo na URL da NF-e fica para a fase 2 (P-CTX-04).

### 7.3 NFS-e (coordenação com a padronização em andamento)
- **Se continuar com `month-nav`:** é tela mensal e segue as CTX-RN-14 e 15.
- **Se virar chips como a NF-e:** é tela de intervalo e segue a CTX-RN-16 com `allowAll` conforme o que a padronização decidir. A API já aceita `dataEmissaoInicio`/`dataEmissaoFim`, então não há trabalho de backend.
- O botão "Buscar no SIEG" (`/notas-servico/sincronizar?inicio&fim`) usa o período **mostrado na tela**, nunca um período do contexto que não está visível.
- A F-CTX-06 é feita sobre o código já padronizado. Quem fizer a padronização deve usar o `WorkContextService.bind` no campo Empresa, e não o `currentCompany.bind` antigo, se a F-CTX-01 já tiver entrado.

## 8. Modelo de dados, variáveis e logs
- **Banco:** nada.
- **Variável de ambiente:** nenhuma. A conveniência não oferece risco operacional, e as telas de NFC-e/CT-e já ficam atrás da constante de build `nfceCteMenu`.
- **Logs:** nada. Front sem `console.*` com contexto, e backend sem mudança.

## 9. Critérios de aceite

| CA | Dado / Quando / Então | RN |
|---|---|---|
| CA-01 | Dado o FISCAL na NF-e que escolhe a empresa A e o chip "Mês anterior", quando abre Apuração, Retenções, Relatórios ou Auditoria, então todas mostram o mês anterior, e Relatórios e Auditoria já vêm com a empresa A. | 07, 14 |
| CA-02 | Dado um mês escolhido no `month-nav` da Apuração, quando o FISCAL abre a NF-e, então o período vem no chip correspondente: "Este mês", "Mês anterior" ou "Personalizado" com o mês inteiro. | 16 |
| CA-03 | Dado um intervalo que cruza meses, quando o FISCAL abre uma tela mensal, então ela mostra o próprio padrão com o aviso, e o contexto continua o intervalo. | 14, 15 |
| CA-04 | Dado um contexto com a empresa A, quando o FISCAL abre um link `?empresa=B&mes=2026-08` de uma empresa da carteira dele, então a tela mostra B em agosto, e o contexto passa a ser B/2026-08. | 10 |
| CA-05 | Dado um link para uma empresa fora da carteira ou de outro escritório, quando aberto, então a tela fica no estado vazio que já tem, sem revelar se a empresa existe, e o contexto não muda. | 11 |
| CA-06 | Dado que a empresa do contexto saiu da carteira do FISCAL, quando ele recarrega a página ou usa uma tela, então a empresa some do contexto sem toast, e as telas abrem sem empresa. | 19 |
| CA-07 | Dado um contexto com a empresa A, quando o FISCAL abre Pendências, Captura ou a Apuração geral, então essas telas mostram a carteira sem filtro de empresa, e ao voltar à NF-e a empresa A continua. | 18 |
| CA-08 | Dado um contexto qualquer, quando o usuário sai, ou quando outro usuário ou outro escritório entra na mesma aba, então não sobra contexto. | 21 |
| CA-09 | Dado um contexto ativo, então o cabeçalho mostra o nome e o período. Quando o usuário clica em "Limpar", o storage é apagado, a tela atual mantém os filtros, a próxima tela abre no próprio padrão, e o foco vai para o conteúdo com o anúncio "Contexto limpo". | 20, 23 |
| CA-10 | Dado uma largura de 390 px, então o indicador é um botão de ícone que abre o painel, operável por teclado, com alvo de no mínimo 44 px e sem rolagem horizontal. | 24 |
| CA-11 | Dado um contexto com empresa de outra UF, quando o usuário abre a Fronteira, então o campo não é preenchido e o contexto continua com a empresa. Dado um mês sem extrato, então a tela mostra o último extrato com o aviso, e o contexto não muda. | 17 |
| CA-12 | Dado que a NF-e tem a busca guardada de A/out e o contexto mudou para A/nov na Apuração, quando o FISCAL volta à NF-e, então ela busca novembro e não restaura outubro. | 12 |
| CA-13 | Dado o escritório bloqueado ou em teste grátis, então o contexto funciona igual e nenhuma chamada nova é feita, além da revalidação. | 01, 19 |
| CA-14 | Dado o storage indisponível, então o contexto funciona durante a página aberta, sem erro. | 02 |
| CA-15 | Dado o `taxify_current_company` antigo no storage, quando a aplicação carrega, então a empresa vira o contexto, e a chave antiga some. | 05 |

## 10. Casos de teste

"Hoje" é 28/11/2026, salvo quando indicado. As empresas são fictícias:
- **A:** "ALFA COMERCIO LTDA", CNPJ 11.222.333/0001-81, UF PE;
- **B:** "BETA SERVICOS LTDA", CNPJ 12.345.678/0001-95, UF PE;
- **C:** "GAMA INDUSTRIA LTDA", CNPJ 45.723.174/0001-10, UF SP.

O usuário é `fiscal1@exemplo.test`.

| CT | Cenário | Resultado esperado |
|---|---|---|
| CT-01 | NF-e: empresa A e chip "Mês anterior" → abrir `/apuracao` | Mês 2026-10. Contexto `{A, preset last-month}`. |
| CT-02 | Apuração: escolher 2026-09 no quadro → abrir NF-e | Chip "Personalizado", de 01/09/2026 a 30/09/2026, buscando. |
| CT-03 | Apuração: escolher 2026-11 → NF-e | Chip "Este mês", de 01/11 a 28/11. Escolher 2026-10 → chip "Mês anterior", de 01/10 a 31/10. |
| CT-04 | Bissexto: contexto `month 2028-02`, hoje 2028-05-10 → NF-e | De 01/02/2028 a 29/02/2028. |
| CT-05 | NF-e personalizado de 03/11 a 20/11 → Retenções | 2026-11, sem aviso. |
| CT-06 | NF-e personalizado de 15/10 a 10/11 → Apuração (recomendação de P-CTX-01) | 2026-10 (o padrão, mês anterior), com o aviso "…tem mais de um mês. Mostrando outubro de 2026." Contexto inalterado. Se o Tony escolher "mês final" (opção b), o resultado é 2026-11, sem aviso de padrão. |
| CT-07 | Chip "Últimos 90 dias" → Relatórios | 2026-10 com aviso. Na NFS-e mensal: 2026-11 (o padrão da NFS-e) com aviso. |
| CT-08 | Chip "Todo o período" → CT-e | "Este mês", de 01/11 a 28/11. O contexto continua `all`. Voltando à NF-e, o chip é "Todo o período". |
| CT-09 | Personalizado de 01/01/2025 a 28/11/2026 (698 dias) → CT-e | "Este mês" com o aviso de 366 dias, sem chamada com o intervalo grande. O contexto não muda. |
| CT-10 | Virada de mês: "Este mês" escolhido em 30/11/2026 às 23:58. A aba fica aberta, e às 00:01 de 01/12/2026 o usuário abre a Apuração | 2026-12. Abrindo a NF-e: de 01/12 a 01/12. |
| CT-11 | Contexto A/out. Abrir `/notas-fiscais?empresa=<B>&mes=2026-08` | B, de 01/08 a 31/08. Contexto B/`month 2026-08`. Indicador: "BETA SERVICOS LTDA · Agosto de 2026". |
| CT-12 | Na tela do CT-11, trocar para a empresa A | A URL perde `empresa` e `mes` (`replaceUrl`), e `cfops`/`tipo` ficam. Recarregar mantém A. |
| CT-13 | Contexto A. Link `?empresa=<id de outro escritório>` | GET 404 → estado vazio da tela, sem toast novo. O contexto continua A. |
| CT-14 | Link `?mes=2026-13&empresa=<B>` | O mês é ignorado e vale o período do contexto. A empresa B é aplicada. |
| CT-15 | FISCAL com contexto B. O ADMIN tira B da carteira dele. O FISCAL recarrega | A revalidação recebe 404 → `company` apagado. O período fica. Sem toast. A NF-e abre sem empresa. |
| CT-16 | Mesmo cenário sem recarregar: o FISCAL abre os Relatórios | A busca recebe 404 → `company` apagado, e a tela fica vazia sem toast. |
| CT-17 | GET da revalidação com 503 | Nada é apagado. |
| CT-18 | Contexto A/out. Abrir Pendências, depois Captura, depois Apuração geral | Pendências fica sem filtro e em "Todas as competências". A Captura é a mesma de hoje. A Apuração fica em 2026-10. O contexto continua A/out. |
| CT-19 | Em Retenções, escolher a empresa B no filtro | Contexto B. A NF-e abre em B. |
| CT-20 | Logout → login do mesmo usuário | Contexto vazio. |
| CT-21 | Mesma aba: `fiscal1@exemplo.test` (escritório X) sai, e `admin2@exemplo.test` (escritório Y) entra | Contexto vazio. Com `taxify_work_context` de X colado à mão no storage, o `userId`/`tenantId` não bate e o contexto é descartado. |
| CT-22 | Isolamento: storage adulterado com o `userId`/`tenantId` atuais e o `company.id` de uma empresa de outro escritório | A revalidação recebe 404 → apaga. Nenhum dado da outra empresa aparece. |
| CT-23 | Fronteira com contexto C (SP) | Campo vazio. O contexto continua C. |
| CT-24 | Fronteira com contexto A/`month 2026-09`, e extratos de A em 2026-10 e 2026-08 | Mostra 2026-10 com "Sem extrato de setembro de 2026…". O contexto continua 2026-09. |
| CT-25 | Mesmo cenário com o contexto em 2026-08 | Duas chamadas (sem período e 2026-08). A tela mostra 2026-08, sem aviso. |
| CT-26 | Busca guardada A/out na NF-e. Na Apuração, o usuário muda para 2026-11 e volta | A NF-e busca 01/11 a 28/11 e não restaura outubro. Se nada tiver mudado, restaura a página e a lista guardadas sem chamada. |
| CT-27 | Auditoria com contexto A/2026-10 | Empresa A preenchida, mês 2026-10, relatório carregado. Trocar para B escreve B. |
| CT-28 | Manifestação com contexto A/out | A preenchida. O período do contexto não muda. |
| CT-29 | Apuração da empresa: abrir B pela lista em 2026-09 | Contexto B/2026-09. A seta para 2026-10 escreve 2026-10. |
| CT-30 | "Limpar" no cabeçalho, estando na NF-e com A/out | A NF-e continua mostrando A/out. A chave do storage é apagada. Abrindo a Apuração: 2026-10 (o padrão, sem aviso). Abrindo a NF-e de novo: a busca guardada é restaurada (o contexto vazio não a invalida) ou "Este mês" sem empresa. Escolher entre os dois na F-CTX-03: o recomendado é restaurar, porque é o comportamento atual sem empresa lembrada. |
| CT-31 | Duas abas: aba 1 em A/out, aba 2 em B/set | Uma não altera a outra. |
| CT-32 | Storage bloqueado (modo privado restrito) | O contexto funciona até recarregar, sem exceção no console. |
| CT-33 | Migração: só `taxify_current_company` com o DTO completo de A | O contexto fica `{company: {id, name, documentNumber, uf}}`, e a chave antiga é apagada. |
| CT-34 | Escritório bloqueado: navegar NF-e → Apuração | O contexto funciona e nenhuma escrita é feita na API. |
| CT-35 | 390 px: botão do indicador, Tab, Enter, painel, "Limpar", Esc | O foco segue a ordem, o painel fecha com Esc e o foco volta. Sem rolagem horizontal. NVDA lê "Contexto de trabalho, Empresa ALFA COMERCIO LTDA, período outubro de 2026". |
| CT-36 | Nome com 60 caracteres | Indicador com 32 caracteres mais "…". `title` com o nome inteiro. No painel de 390 px, o nome inteiro quebra a linha. |
| CT-37 | Concorrência: dois cliques rápidos em chips diferentes (NF-e) | O contexto fica com o último chip, e a lista mostrada corresponde a ele (a busca anterior é cancelada ou descartada). |

## 11. Tarefas

O backend não tem tarefa. As de front são entregáveis sozinhas e seguem a ordem abaixo.

| Tarefa | Entrega | Depende de |
|---|---|---|
| F-CTX-01 | `WorkContextService` e `work-period.ts`, com as CTX-RN-01 a 07, 09, 14, 16, 19 (revalidação no shell), 21 e 22. Também a migração (05), o `tenantId` no `AuthService`, o `CurrentCompanyService` como reexportação e os testes unitários das conversões (CT-01 a 10, 20 a 22, 31 a 33). Nenhuma tela muda de comportamento visível, exceto pela limpeza no login. | — |
| F-CTX-02 | Telas mensais: Apuração geral e detalhe, Retenções, Relatórios e Auditoria (inclui o `bind` da empresa novo, CT-27) lendo e escrevendo o período, com o aviso da CTX-RN-15. Retenções e Pendências conforme a tabela 5.5. | F-CTX-01 |
| F-CTX-03 | NF-e/NFC-e: período do contexto, CTX-RN-12 (`InvoiceStateService` compara o período), leitura de `periodo`/`de`/`ate` e limpeza da URL desatualizada (CTX-RN-13). | F-CTX-01 |
| F-CTX-04 | CT-e: período do contexto, com as exceções `all` e 366 dias. Manifestação: troca para o `WorkContextService`. | F-CTX-01 |
| F-CTX-05 | Fronteira: CTX-RN-17. | F-CTX-01 |
| F-CTX-06 | NFS-e: seção 7.3, **depois do merge da padronização dos filtros da NFS-e**. | F-CTX-01 e a padronização |
| F-CTX-07 | Indicador no cabeçalho e "Limpar", com as CTX-RN-20, 23, 24 e 25 e o anúncio `aria-live` no shell. | F-CTX-01 |
| Q-CTX-01 | Unitários das conversões e da precedência (CT-01 a 17, 26, 33, 37), com `today` injetado. | F-CTX-01 a 06 |
| Q-CTX-02 | E2E manual/headless: isolamento e sessão (CT-13, 15, 16, 20 a 22, 31, 34), com dois escritórios fictícios no `taxify_dev`. | F-CTX-01 a 07 |
| Q-CTX-03 | Roteiro do fechamento (NF-e → Apuração → Retenções → Relatórios → Auditoria), contando as escolhas (meta: 0), mais acessibilidade e 390 px (CT-35, 36) com print headless. | todas |

## 12. Riscos, pré-requisitos e fora do escopo

**Riscos**
- **Conferir o mês errado.** É o risco principal: o Fiscal abre a Apuração num mês herdado sem perceber. Para mitigar, só a ação explícita escreve (07), não há conversão quando o intervalo é ambíguo (14), o indicador fica sempre visível (20) e o mês continua em destaque no `month-nav` de cada tela.
- **Fuso.** O front usa a data do navegador. Um usuário fora do horário de Recife pode ver "Este mês" diferente na virada. Esse comportamento já existe hoje e não é agravado aqui. Padronizar para `America/Recife` no front é uma mudança à parte.
- **Abas e token compartilhado.** O token fica no `localStorage` (compartilhado entre as abas) e o contexto no `sessionStorage` (por aba). A conferência de `userId`/`tenantId` na leitura (CTX-RN-21) evita herdar o contexto de outro usuário. A sincronização do login entre abas é um comportamento que já existe e fica fora desta spec.
- **Conflito com a padronização da NFS-e** e com specs em andamento que chamam o `CurrentCompanyService`. Para evitar quebras, ele fica como reexportação por uma release, e a F-CTX-06 entra depois do merge.

**Pré-requisitos de go-live:** nenhum (jurídico, SES ou infra). Só o deploy normal do front, com aprovação do Tony.

**Fora do escopo**
- Guardar o contexto no servidor ou entre dispositivos.
- "Trocar" a empresa pelo cabeçalho (fase 2).
- Escrever o filtro completo da NF-e na URL (fase 2).
- Contexto nas telas de Captura e no console da Plataforma.
- Lembrar outros filtros (CFOP, situação, participante) entre telas. O CFOP continua por tela, na URL (CF-RN-30 a 33).

## 13. Perguntas em aberto

Nenhuma bloqueia o início. A P-CTX-01 precisa de resposta antes do merge da F-CTX-02, mas a recomendação está aplicada.

| P | Pergunta | Opções | Recomendação | Impacto se for diferente |
|---|---|---|---|---|
| P-CTX-01 | Um intervalo que cruza meses (personalizado ou "Últimos 90 dias") chega a uma tela mensal. O que ela mostra? | (a) Não converte: a tela usa o próprio padrão e mostra o aviso. (b) O mês final do intervalo. (c) O mês inicial. | **(a)**. Numa tela de apuração, mostrar um mês que o usuário não escolheu é pior do que pedir um clique, e o aviso deixa isso explícito. A opção (b) com "90 dias" levaria ao mês corrente, ainda aberto, o que é pouco útil na Apuração. | Com (b) ou (c), muda só `monthOf` e os CT-06/07: o aviso passa a ser "Mostrando novembro de 2026 (mês final do período)". Esforço P. |
| P-CTX-02 | As telas da carteira (Retenções, Pendências) devem já vir filtradas pela empresa do contexto? | (a) Não preenchem, e escolher uma empresa nelas escreve no contexto. (b) Preenchem. (c) Mostram um atalho "Filtrar por ALFA". | **(a)**. Essas telas existem para olhar a carteira inteira, e vir filtradas esconderia pendências de outras empresas. A opção (c) pode vir na fase 2. | Com (b), muda uma linha por tela e os CT-18/19. |
| P-CTX-03 | O cabeçalho deve ter "Trocar" a empresa (autocomplete no próprio cabeçalho) já nesta entrega? | (a) Fase 2. (b) Agora. | **(a)**. A troca já acontece no campo de cada tela. O autocomplete no cabeçalho exige cuidado extra em 390 px e com o leitor de tela. | Com (b), entra uma tarefa F de tamanho M. |
| P-CTX-04 | A NF-e deve escrever a empresa e o período na URL a cada mudança, como o CT-e, para que qualquer URL copiada seja um link compartilhável? | (a) Fase 2. (b) Agora. | **(a)**. Nesta entrega a NF-e lê os parâmetros e limpa a URL desatualizada. A escrita completa mexe na restauração do `InvoiceStateService` e nos CFOPs (CF-RN-31). | Com (b), a F-CTX-03 cresce de P para M. |
| P-CTX-05 | Pendências deve herdar o mês do contexto como competência? | (a) Não, fica "Todas". (b) Sim. | **(a)**. A lista de pendências é um acumulado, e filtrar por mês esconderia pendências antigas abertas. | Com (b), Pendências vira tela mensal (CTX-RN-14). |

## Decisões do Tony (2026-11-29)
- **P-CTX-01:** período que cruza meses numa tela mensal → a tela usa o próprio padrão e mostra um aviso (recomendação aceita). As demais perguntas seguem a recomendação.
- **P-CTX-02 a 05:** seguem a recomendação do PO (decisão do Tony de 2026-11-29).
