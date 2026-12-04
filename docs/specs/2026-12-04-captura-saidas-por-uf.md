# Captura das saídas (NF-e 55 e NFC-e 65) nos portais estaduais, por UF

Prefixo das regras: `PES-` (Portal Estadual, Saídas). Spec escrita em 2026-12-04 pelo po-taxify, a pedido do Tony (2026-12-03). **Revisão 2 (04/12/2026):** traz o resultado da LEV-PE de 03/12/2026, e o provedor automático de PE deu lugar ao **modo assistido** (importação do ZIP do e-Fisco). **Revisão 3 (04/12/2026):** traz a decisão do Tony de reaproveitar, de forma moderada, a sessão que o Fiscal abre no e-Fisco (seção 1.1a), e a **coleta assistida no navegador** (fase 1b, seção 5.5). **Decisões do usuário (04/12/2026, chat, registradas na correção da revisão):** sem teto por sessão ("pegar o máximo até a sessão dar erro"; 450 vira opção desligada), trava de segurança diária de 3.000 requisições por escritório (não contestada), rodadas 24 h e heartbeat `requested=0` durante a espera do captcha. **Revisão 4 (04/12/2026):**
- tetos a partir do volume medido em produção: 2,5 s por requisição, 450 **por sessão** e 1.500 por dia na carga inicial ou com dias pendentes;
- modo atraso: uma rodada a cada 10 min enquanto houver dia pendente e a sessão estiver válida. Ao alcançar o dia corrente, volta ao normal (8h + a cada 2 h). O painel mostra os dias pendentes e a previsão de término;
- divisão adaptativa semana → dia → meio-dia;
- carga inicial retomável com cursor por empresa × modelo × dia;
- fluxo em que o Fiscal só vê o captcha (PES-RN-26);
- teste em produção só na CS Hub, **autorizado já**, antes da evidência da P-PES-13, que o Tony entrega depois. A evidência bloqueia só ligar para outros escritórios ou de forma permanente;
- agendamento na extensão (`chrome.alarms`): uma rodada principal às 8h e rodadas menores a cada 2 h, enquanto a sessão continuar válida naturalmente. Keep-alive é proibido. Alerta no painel depois de 24 h sem importar (PES-RN-27/28).

Spec irmã, aprovada e em desenvolvimento: [Captura das NF-e de saída pela autXML](2026-12-04-captura-saidas-nfe-autxml.md) (`AX-`).

## 1. Status e decisões

### 1.1 Achado da LEV-PE (03/12/2026, Chrome, login do usuário com o e-CPF do contador)

| Fato | Consequência |
|---|---|
| No menu do e-Fisco, "Consulta e Download de NFe" e "Consulta e Download de NFCe" abrem janelas auxiliares em **outras aplicações**, com a sessão passada pela URL (`_nmJanelaAuxiliar`, `in_janela_auxiliar=S`, `id_sessao`, `cd_usuario`). NF-e: `nfeconsulta.sefaz.pe.gov.br:444/nfe-web/downloadNfe`; NFC-e: `nfce.sefaz.pe.gov.br:444/nfce-web/downloadNfce` | Não é o mesmo fluxo do extrato da Fronteira (`EfiscoClient`) |
| NF-e: `POST downloadNfe` com `dataIni`, `dataFim`, `tipoContrib` (`E` emitente / `D` destinatário), `ieEmitente`, `cpfCnpjEmitDest`, `numNota`, `serie`, `chave`, `prot`, `pages` (25 por página) e os hidden `chamadaInterna`, `execCons`, `cd_usuario`. NFC-e: campos parecidos. **Na prática, a IE do emitente é exigida na NFC-e** | Guia do Fiscal (seção 5.4) |
| **As duas telas exigem reCAPTCHA ("Não sou um robô") para Consultar** | **O provedor automático de PE no servidor, com login próprio, não é viável** (a revisão 3 traz a coleta na sessão do Fiscal, seção 1.1a). O Taxify não resolve nem contorna captcha. Também não se testa se o servidor aceita a consulta sem captcha: isso seria burlar a proteção, e o bloqueio do e-CPF derrubaria a Fronteira e as certidões. **P-PES-03 respondida** |
| Uma consulta devolve no máximo 500 registros ("A consulta resultou em mais de 500 registros. Por favor, refine sua pesquisa"). Uma filial passou de 500 NF-e de saída num mês | Período curto (semanal) no guia |
| A lista vem em páginas de 25 (displaytag, links GET), e trocar de página não pede o captcha de novo | Baixar página a página |
| O "Download" baixa só as notas marcadas na página visível (até 25) e entrega `downloadNotas_AAAAMMDD.zip`. NF-e: 25 notas renderam 54 arquivos (25 `<chave>.xml` com `nfeProc` completo, 25 `<chave>_cteAtz.xml` e 4 `<chave>_RegPassag.xml`). NFC-e: 25 `<chave>.xml` (`nfeProc` completo, modelo 65) | Formato do importador (PES-RN-08 a 12) e P-PES-10 |

### 1.1a Decisão do Tony (04/12/2026): reaproveitar a sessão do Fiscal, de forma moderada

Segundo o Tony, a SEFAZ-PE informou que não há problema em reaproveitar a sessão aberta pela tela, "de maneira moderada". O Fiscal faz o login e resolve o captcha; o Taxify usa aquela sessão para consultar e baixar as NF-e e NFC-e de saída das empresas de PE vinculadas ao contador. Condições obrigatórias:

| # | Condição | Onde está |
|---|---|---|
| 1 | **Evidência da autorização** (protocolo, e-mail ou nome e data do atendimento) guardada fora do repositório e referenciada aqui. Até ela existir, a coleta fica desligada para todos, **exceto o teste na CS Hub, que o Tony autorizou em 04/12 antes da evidência** | P-PES-13 (bloqueia ligar para outros escritórios e de forma permanente; não bloqueia o teste) |
| 2 | **Moderação codificada**, com limites configuráveis e conservadores (valores da revisão 4 na PES-RN-19): <br>- no mínimo 2,5 s entre requisições (no máximo 24/min);<br>- período semanal com divisão adaptativa;<br>- só empresas da lista "Empresas sob Responsabilidade";<br>- parada imediata em captcha, erro, logout ou resposta inesperada;<br>- **sem teto por sessão** (decisão do usuário em 04/12: "pegar o máximo até a sessão dar erro"; o antigo teto de 450 vira opção desligada, `TAXIFY_STATE_PORTAL_COLLECTOR_MAX_REQUESTS_PER_SESSION=0`);<br>- **trava de segurança diária de 3.000 requisições por escritório** (Recife), configurável por escritório (`..._MAX_REQUESTS_PER_DAY`, `..._FIRM_DAILY_LIMITS`), não contestada pelo usuário em 04/12;<br>- rodadas em qualquer horário (24 h; a janela das menores é opcional e desligada) | PES-RN-18 a 21 |
| 3 | **O captcha é sempre do Fiscal.** Nenhum agente de IA, nenhum código do Taxify e nenhum serviço de terceiros resolve, contorna, reaproveita ou falsifica captcha | PES-RN-17 |
| 4 | O núcleo continua: importação de ZIP, cobertura, histórico, deduplicação pela chave, origem `STATE_PORTAL_PE` | Seções 5.2 e 5.3 |

**Arquitetura (avaliação do PO, decisão final na P-PES-16):**

| Critério | **A) Extensão no navegador do Fiscal (recomendada)** | B) Sessão copiada para o servidor |
|---|---|---|
| IP da sessão | O mesmo do login (a tela mostra "Seu IP"), então a sessão não cai por troca de IP | IP da AWS, diferente: pode derrubar a sessão ou parecer sequestro de sessão |
| Segredo da sessão | `id_sessao` e cookies **nunca saem do navegador** | Trafega e é guardado no backend: cifra, TTL curto, nunca em log, e ainda assim é um segredo do contador fora do controle dele |
| Duas pontas na mesma sessão | Não: só a aba do Fiscal usa a sessão | Sim: navegador e servidor usando a mesma sessão ao mesmo tempo |
| Moderação "visível" | O Fiscal está presente, com a aba aberta, e vê o progresso; fechou a aba, parou | Roda sem ninguém olhando |
| Postura diante da autorização | É o uso mais próximo de "reaproveitar a sessão aberta pela tela" | Vai além: a sessão passa a ser usada de outro lugar |
| Custo | Um artefato novo (extensão Manifest V3), distribuição e atualização (P-PES-14) | Menos código no cliente, mais segurança no backend |
| Duas instâncias do backend | Indiferente: o backend só entrega o plano e recebe os ZIPs | Precisa de reserva da sessão entre instâncias |

**Recomendação: A.** A arquitetura B não entra nesta spec.

### 1.2 O que está pronto
- **Fase 1, pronta para implementar e desligada (`TAXIFY_STATE_PORTAL_IMPORT_ENABLED=false`):**
  - o núcleo por UF: registro de provedores, situação por empresa e `NOT_APPLICABLE` com motivo;
  - para PE, o **modo assistido**: o Fiscal baixa os ZIPs no e-Fisco e os sobe no Taxify, vários de uma vez. O Taxify acha a empresa pelo emitente, grava como saída com a origem `STATE_PORTAL_PE` sem duplicar pela chave, e o painel mostra a cobertura por empresa.
  - **Nenhuma pergunta bloqueia a fase 1.**
- **Fase 1b (coleta assistida no navegador, seção 5.5), desligada (`TAXIFY_STATE_PORTAL_COLLECTOR_ENABLED=false`):**
  - pode ser **desenvolvida** já: plano de coleta, lista de vinculadas, token do coletor, execuções e a extensão;
  - **ligar em produção depende de:**
    - P-PES-13: evidência da autorização da SEFAZ-PE. Vale para outros escritórios e para o uso permanente; **o teste na CS Hub está autorizado já**;
    - LEV-PE-3: o que a tela pede numa segunda consulta na mesma sessão. É observação do Fiscal, não teste de contorno;
    - P-PES-14: distribuição da extensão;
    - aprovação do Tony.
- **Fase 2 (em especificação):** o primeiro provedor **automático**. O candidato é SP NFC-e pelo webservice oficial SAE-NFC-e (seção 12.2). Só então entram o job agendado, as sessões, as reservas entre instâncias, o cursor e o "Sincronizar agora" (seção 13). Antes disso: LEV-SP.
- **Caminhos automáticos recomendados para PE:**
  - **NF-e 55:** autXML (spec AX, em andamento);
  - **NFC-e 65:** envio do XML pelo PDV, por e-mail ou pasta. Fica para outra spec (P-PES-11).
  - Esses dois caminhos continuam recomendados mesmo com a fase 1b, porque a coleta no navegador depende do Fiscal logado.
- **Pendência de levantamento:** o "Solicitar Download de NF-e e NFC-e" do Portal de Atendimento (gov.br) não foi verificado (LEV-PE-2). O login gov.br não será automatizado.
- **Regras que não mudam:**
  - F1-RN-15: a plataforma não vê dado de empresa cliente;
  - nenhuma proteção de portal é contornada (captcha, Cloudflare, login);
  - nenhuma regra fiscal nova: modelo, direção e situação vêm do XML e das regras que já existem.

### 1.3 Reaproveitamento (o que já existe)

| Peça | Onde está | Uso aqui |
|---|---|---|
| Upload de XML/ZIP em fluxo, em lotes, com rejeições por arquivo | `FiscalXmlIntegrationService.importManual(companyId, InputStream, fileName)` e `FiscalXmlPackageExtractor.forEachNamedXml` | Mesmo extrator. A rota nova é **por escritório** (sem `companyId`), com roteamento pelo emitente |
| Gravação única por chave, origem por fonte | `persistAll(company, xmls, names, source, mode, withItems)`; `uk (company_id, access_key)`; `fiscal_document_sources` (`recordSeen`) | Origem `STATE_PORTAL_PE`, modo `NONE` (`enumerated/RetrievalMode`: enviado à mão) |
| Origem aberta, sem migration | `domain/fiscaldocument/ProviderKey` (valor aberto) / `DocumentSourceKey` | `STATE_PORTAL_PE` |
| Eventos idempotentes | `FiscalXmlEventService.record`, `FiscalDocumentEvent.CANCELLATION_TYPES` | Cancelamento, se vier no ZIP (P-PES-04) |
| Direção pela `tpNF` | `FiscalDirections` | `OUTBOUND`/`INBOUND` |
| Roteamento pelo emitente com mapa da rodada | AX-RN-13/14 (spec AX) | Mesmo desenho, numa única consulta de empresas por requisição |
| Painel e completude por origem | `enumerated/CaptureChannel`, `CapturePanelQueryService`, spec da completude (2026-11-30) | Canal `STATE_PORTAL` e coluna `STATE_PORTAL_PE` |
| Bloqueio do escritório | `FirmAccessInterceptor` (`error.firm.access.blocked`) | Escritório bloqueado não importa |
| Funcionalidade por escritório | `service/feature/FeatureCatalog` | `state-portal-import` |
| IE de PE da empresa | `EfiscoSyncService.stateRegistration(company)` | Guia e lembrete (a NFC-e exige a IE) |

## 2. Problema e objetivo

As saídas chegam hoje pelo SIEG (custo e limite global de 2 req/min), pela autXML (spec AX: só NF-e 55, e hoje só 10 de 43 emitentes) ou por upload **empresa por empresa**. **A NFC-e de saída não tem fonte nenhuma fora do SIEG.** O Fiscal já pode baixar as saídas no e-Fisco, mas hoje teria de subir cada ZIP na tela da empresa certa e não tem como saber quais empresas e períodos já cobriu.

**Objetivo da fase 1:**
- subir de uma vez os ZIPs do e-Fisco de várias empresas e vários períodos, com o Taxify distribuindo cada nota para a emitente;
- saber, por empresa de PE, até quando a saída está coberta.

O objetivo de longo prazo continua: um job por UF que traz as saídas sozinho onde houver serviço automatizável.

**Como medir (30 dias na CS Hub):**
- NFC-e de PE no Taxify antes × depois;
- notas novas trazidas pela importação, ou seja, que não estavam no Taxify por nenhuma origem (`stored` × `alreadyPresent`);
- empresas PE emitentes com cobertura em dia (lembrete `COVERED`);
- horas por semana que o Fiscal gasta para baixar e importar. Se passar de 2 h, isso reforça a prioridade da P-PES-11.

## 3. Usuários e cenário

| Perfil | O que faz | Frequência |
|---|---|---|
| FISCAL | Baixa os ZIPs no e-Fisco (resolve ele mesmo o captcha), sobe no Taxify e acompanha a cobertura **da carteira dele** | Semanal |
| ADMIN | O mesmo, para o escritório inteiro | Semanal |
| Plataforma | Liga a funcionalidade por escritório no catálogo. Não vê nota nem empresa | No rollout |

- **Escritório bloqueado:** a importação é recusada (`error.firm.access.blocked`), e os GETs respondem.
- **Teste grátis:** segue o plano das empresas (PES-RN-04).

## 4. Histórias
- Como FISCAL, quero subir de uma vez os ZIPs que baixei no e-Fisco, para que cada NF-e e NFC-e vá para a empresa emitente sem eu escolher a empresa.
- Como FISCAL, quero ver, por empresa de PE, até que dia as saídas estão importadas, para saber o que falta baixar.
- Como Tony, quero que uma UF nova com serviço automatizável entre só com o provedor dela, sem refazer painel nem telas.

## 5. Regras de negócio (fase 1)

### 5.1 Núcleo por UF

| Regra | Descrição |
|---|---|
| **PES-RN-01 Registro de provedores** | Interface `StateOutboundProvider` e registro `StateOutboundProviderRegistry` montado pelos beans:<br>- `providerKey()`: `STATE_PORTAL_<UF>`;<br>- `uf()`;<br>- `mode()`: `ASSISTED` (importação de arquivo) ou `AUTOMATIC` (fase 2);<br>- `models()`: os modelos aceitos;<br>- `supports(company)`: vazio, ou o motivo de não atender.<br>Na fase 1 existe só `PeAssistedProvider` (`ASSISTED`, modelos `55` e `65`). Os métodos de sessão e de busca da fase 2 (seção 13) entram na interface só junto com o primeiro provedor automático. |
| **PES-RN-02 UF da empresa** | O provedor sai de `companies.uf` (sem espaços, maiúsculas):<br>- UF sem provedor: `NOT_APPLICABLE` com `UF_WITHOUT_PROVIDER`;<br>- UF com provedor fora de `TAXIFY_STATE_PORTAL_UFS`: `UF_DISABLED`;<br>- empresa sem UF: `COMPANY_WITHOUT_UF`.<br>Nada disso é erro, e o canal não entra na situação geral da empresa. |
| **PES-RN-03 Liga e desliga** | Teto `TAXIFY_STATE_PORTAL_IMPORT_ENABLED` (padrão `false`): as rotas novas respondem 404 `error.stateportal.disabled` e o canal some.<br>Com o teto ligado, valem dois filtros:<br>- a UF tem de estar em `TAXIFY_STATE_PORTAL_UFS` (padrão vazio = nenhuma; fase 1: `PE`);<br>- o escritório tem de ter a funcionalidade `state-portal-import` no `FeatureCatalog`. Com o catálogo desligado, vale `TAXIFY_STATE_PORTAL_FIRMS` (vazio = nenhum). |
| **PES-RN-04 Plano** | A emitente precisa de `FISCAL_XML_IMPORT` (o mesmo do upload manual de hoje). Serviço próprio: P-PES-06. |

### 5.2 Importação assistida do ZIP do e-Fisco (PE)

| Regra | Descrição |
|---|---|
| **PES-RN-05 Quem importa** | ADMIN (escritório inteiro) e FISCAL (só as empresas da carteira, `users_companies`). A rota não recebe `companyId`: usa o escritório logado. |
| **PES-RN-06 O que se envia** | Um ou mais arquivos (`files`), cada um ZIP ou XML, até `TAXIFY_STATE_PORTAL_IMPORT_MAX_FILES` (padrão 50) por envio e `TAXIFY_STATE_PORTAL_IMPORT_MAX_MB` (padrão 50) no total. A leitura é em fluxo, com o `FiscalXmlPackageExtractor`, um XML em memória por vez, gravação em lotes e o contexto limpo entre os lotes (padrão do `importManual`). Nada é guardado do arquivo enviado além do XML de cada nota gravada, no armazenamento de sempre. |
| **PES-RN-07 Mapa da requisição** | Uma consulta carrega as empresas do escritório (CNPJ → empresa, ativa, plano vigente e, para o FISCAL, se está na carteira). Não há consulta por nota. |
| **PES-RN-08 Classificação de cada arquivo do pacote** | Pelo nome **e** pelo conteúdo, nesta ordem:<br>(a) nome terminado em `_cteAtz.xml` ou `_RegPassag.xml`: ignorado, contado em `ignoredCteAuthorized` ou `ignoredPassageRecord` (P-PES-10). Não é gravado;<br>(b) `nfeProc` (ou `NFe` com `protNFe`): segue a PES-RN-09;<br>(c) `procEventoNFe`: segue a PES-RN-11;<br>(d) qualquer outro XML: `unsupported`;<br>(e) XML que não abre: `parseErrors`, com o nome **dentro do pacote** na lista de rejeições (o padrão `rejections[].fileName` de hoje). O nome do arquivo não é gravado no histórico. |
| **PES-RN-09 Roteamento da nota** | Pelo `emit/CNPJ` e pelo `ide/mod`:<br>(a) modelo fora de `55`/`65`: `notNfe`;<br>(b) emitente é empresa ativa do escritório, com o plano e (se FISCAL) na carteira: grava na emitente (PES-RN-10);<br>(c) emitente inativa: `inactive`;<br>(d) emitente sem o plano: `notInPlan`;<br>(e) emitente fora da carteira do FISCAL: `notInPortfolio`. A resposta **não** diz qual empresa é (isolamento de carteira);<br>(f) emitente sem cadastro no escritório: `notRegistered`. Inclui as notas de **entrada** de um ZIP baixado como destinatário (`tipoContrib=D`): elas ficam fora do escopo desta fase (P-PES-12).<br>Empresa de **outro** escritório nunca recebe a nota. A UF da emitente não precisa ser PE para gravar; se não for, conta `ufMismatch` (aviso, sem bloquear). |
| **PES-RN-10 Gravação e duplicidade** | Pelo `persistAll` com a origem `STATE_PORTAL_PE` e o modo `NONE`:<br>- a direção vem de `FiscalDirections` (`tpNF=1` = `OUTBOUND`);<br>- vale a `uk (company_id, access_key)`: a nota já trazida pelo SIEG, pela autXML, pelo DistDFe ou por upload não é inserida de novo, só ganha a linha de origem (`alreadyPresent`);<br>- a corrida com outra fonte que viola a chave única conta como duplicada, nunca como erro (AX-RN-22);<br>- `source_system` fica com a primeira origem. Nenhuma fonte sobrescreve o XML de outra;<br>- o B-PES-02 confere se o `persistAll` aceita o modelo 65 pelo caminho do SIEG (`SiegPeriodDocumentService`, etapa `SIEG_NFCE`). |
| **PES-RN-11 Eventos** | Um `procEventoNFe` que vier no pacote é gravado por `FiscalXmlEventService.record`, de forma idempotente com as outras fontes (AX-RN-17/18), na empresa da chave pelo mesmo roteamento. O cancelamento é terminal. Na LEV não apareceu nota cancelada no ZIP; o que vem nesse caso é pendência (LEV-PE-2, P-PES-04). |
| **PES-RN-12 Resposta e histórico** | A importação é síncrona e devolve as contagens totais e por empresa (só as que o usuário pode ver). Uma linha em `state_portal_imports` guarda o escritório, o usuário, o horário, a quantidade de arquivos e as contagens em JSON: sem nome de arquivo, chave, CNPJ ou valor. Duas importações simultâneas do mesmo pacote: a chave única garante um documento, e as contagens de cada uma refletem o que ela gravou. |

### 5.3 Cobertura e lembrete no painel

| Regra | Descrição |
|---|---|
| **PES-RN-13 Cobertura por empresa e modelo** | Tabela `state_portal_coverage` (empresa, modelo), atualizada na mesma transação de cada lote gravado ou já presente que veio pelo portal:<br>- `covered_until`: a maior data de emissão (Recife) entre as notas de saída do portal;<br>- `covered_from`: a menor data de emissão;<br>- `last_import_at`;<br>- `documents`: quantidade acumulada.<br>A atualização é por upsert atômico com `GREATEST`/`LEAST`, segura com duas instâncias. A cobertura **não prova** que não há buracos dentro do intervalo: a tela diz "importado até", não "completo até". |
| **PES-RN-14 Situação do canal (lembrete)** | Para empresas com UF e provedor `ASSISTED` ligados, por modelo, nesta ordem:<br>1. `NOT_APPLICABLE` + motivo (PES-RN-02);<br>1a. `NOT_LINKED` (fase 1b): a lista de vinculadas (PES-RN-22) foi lida com sucesso nas últimas 48 h e a empresa não está nela. A tela orienta "Vincule a empresa ao contador no e-Fisco";<br>2. `NO_RECENT_EMISSION`: nenhuma saída daquele modelo, por **qualquer** origem, em 90 dias, e nenhuma importação. Sem lembrete;<br>3. `NEVER_IMPORTED`: emite (saída do modelo em 90 dias por outra origem), mas nunca importou pelo portal;<br>4. `STALE`: `daysWithoutImport = hoje (Recife) − covered_until` maior que `TAXIFY_STATE_PORTAL_REMINDER_DAYS` (padrão 7);<br>5. `COVERED`.<br>A situação da empresa no canal é a pior entre os modelos que se aplicam. No paralelo, o canal não entra na situação geral. |
| **PES-RN-15 Desempenho** | A situação é calculada por página do painel, com uma consulta em `state_portal_coverage` e outra de "última saída por modelo em 90 dias", sobre o índice de `fiscal_documents` usado pela completude. Sem N+1. |

### 5.4 Guia do Fiscal (texto da tela, F-PES-02)

1. No e-Fisco, abra **Consulta e Download de NFe** (ou **NFCe**). A janela abre em outra aplicação da SEFAZ.
2. Escolha **Emitente** e informe a **IE do emitente**, obrigatória na NFC-e e recomendada na NF-e.
3. Use **uma semana** por consulta. Se aparecer "mais de 500 registros", divida o período ao meio.
4. Marque o captcha e clique em Consultar. Depois, em cada página (25 notas), **marque todas** e clique em Download. Trocar de página não pede o captcha de novo.
5. Repita em todas as páginas e suba todos os `downloadNotas_*.zip` de uma vez em **Captura → Importar do e-Fisco**. Pode misturar empresas, semanas, NF-e e NFC-e.
6. Os arquivos `_cteAtz` e `_RegPassag` podem ir junto: o Taxify ignora (P-PES-10).

O guia mostra a IE de PE de cada empresa na lista de cobertura, para o Fiscal copiar. O FISCAL só vê as empresas da carteira.

### 5.5 Fase 1b: coleta assistida no navegador do Fiscal (arquitetura A)

Componente novo: a extensão **"Taxify Coletor e-Fisco"** (Chrome, Manifest V3). **Revisão 4 (04/12/2026):** a única coisa que o Fiscal faz é o captcha. A extensão faz o resto no próprio navegador:
- abre o e-Fisco e chega às telas de download;
- preenche os filtros, consulta, pagina e baixa;
- envia ao Taxify, retoma de onde parou e para quando precisa.

O backend não toca na sessão do contador. Volume medido em produção (PE, 8 semanas, só o que veio do SIEG):
- **NF-e:** 31 emitentes, 2.762 notas/semana em média e pico de 3.781. Três empresas fazem 83% do volume. Duas passam de 500/semana sempre (médias de 1.284 e 742), com picos diários de 602 e 553;
- **NFC-e:** 7 emitentes, 324/semana em média e pico de 535. Nenhuma passa de 500/semana.

| Regra | Descrição |
|---|---|
| **PES-RN-16 Liga e desliga** | Teto `TAXIFY_STATE_PORTAL_COLLECTOR_ENABLED` (padrão `false`) e funcionalidade `state-portal-collector` no `FeatureCatalog`. Exige também a importação ligada (PES-RN-03). Ligar para outros escritórios ou de forma permanente exige a P-PES-13 respondida e a evidência registrada. O teste só na CS Hub está autorizado antes disso (Tony, 04/12). Com o teto desligado, as rotas 6.5 a 6.7 respondem 404 `error.stateportal.collector.disabled`, e a extensão mostra "Coleta indisponível" e não faz nenhuma requisição ao e-Fisco. |
| **PES-RN-17 Captcha** | O captcha é sempre do Fiscal. A extensão:<br>- **nunca** preenche, resolve, reaproveita ou envia token de captcha, e não chama serviço de resolução;<br>- **nunca** remove campo de formulário nem monta requisição diferente da que a própria tela enviaria;<br>- quando a página mostra um captcha (widget reCAPTCHA presente, ou resposta pedindo verificação), **pausa** e mostra ao Fiscal a **própria página da SEFAZ** (PES-RN-26 passo 4). Segue sozinha quando o widget indicar que foi marcado e o formulário da página puder ser enviado como a tela enviaria. Não lê nem copia o token;<br>- se o captcha voltar no meio, pausa e mostra de novo.<br>Isso também vale para qualquer agente de IA do projeto, sem exceção. |
| **PES-RN-18 Captcha só quando a página pede** | No teste de 03/12, depois do primeiro captcha, a mesma sessão consultou e baixou de novo sem captcha. A confirmação numa sessão nova é a LEV-PE-3. A extensão não supõe nada:<br>- se a página exibe o captcha, pausa (PES-RN-17);<br>- se não exibe, segue.<br>Se o captcha aparecer em toda consulta, o fluxo continua o mesmo: o Fiscal vê um captcha por consulta e nada mais (P-PES-15). O encadeamento sem captcha só é ligado se a evidência da P-PES-13 cobrir consultas seguidas na mesma sessão. |
| **PES-RN-19 Ritmo e tetos** | **"Requisição" é qualquer chamada ao e-Fisco: consulta, página ou download.** Os limites vêm do backend no plano (6.5), e a extensão traz mínimos embutidos que nenhum plano reduz:<br>- **ritmo:** no mínimo 2.500 ms entre requisições (no máximo 24/min), com sorteio entre `pauseMinMs` (padrão 2.500, mínimo embutido 2.500) e `pauseMaxMs` (padrão 3.000). Nunca há duas em paralelo;<br>- **por rodada (sessão de trabalho): sem teto** (decisão do usuário em 04/12: "pegar o máximo até a sessão dar erro"). A extensão consome até a sessão do e-Fisco cair (login, captcha de novo ou erro). O teto de 450 vira opção desligada: `maxRequestsPerSession` só vale com `limits.sessionCapEnabled=true` (`TAXIFY_STATE_PORTAL_COLLECTOR_MAX_REQUESTS_PER_SESSION` > 0);<br>- **por dia e escritório** (Recife), em qualquer modo: trava de segurança de **3.000** (`dailyLimit`, `TAXIFY_STATE_PORTAL_COLLECTOR_MAX_REQUESTS_PER_DAY`; por escritório em `TAXIFY_STATE_PORTAL_COLLECTOR_FIRM_DAILY_LIMITS`), não contestada pelo usuário em 04/12. Nunca é ultrapassada. Duas abas ou dois Fiscais dividem o mesmo teto. O backend não entrega plano nem bloco depois do teto (429 `error.stateportal.collector.daily.limit`, com `retryAt`, `limit` e `used`). O consumo vai em cada resposta da 6.6 (`requestsUsedToday`, `dailyLimit`, `requestsUsedRun`);<br>- **heartbeat:** enquanto espera o captcha ou o login do Fiscal, a extensão chama a 6.6 com `requested=0` a cada ~2 min. Isso só move o `heartbeat_at` (sem consumir cota), e a execução não é marcada `ABANDONED`;<br>- a cota é reservada **em blocos** de `quotaBlock` (padrão 25 requisições) por chamada à 6.6, com upsert atômico. A sobra é devolvida no `finish`, ao dia (Recife) em que a cota foi concedida;<br>- **rotina recomendada:** 1 sessão por dia, para o dia anterior (cerca de 75 requisições, ~3 min). |
| **PES-RN-19a Baixar só o que falta** | Em cada página (até 25 linhas), a extensão envia as chaves listadas a `POST /collection-runs/{id}/missing-keys` (6.10). O Taxify devolve as que **não existem** na empresa. A extensão marca só essas e baixa; sem nenhuma, pula o download da página. As já presentes ganham a origem `STATE_PORTAL_PE` pela própria 6.10 (`recordSeen`). Isso poupa downloads ao e-Fisco, e as chaves trafegam só entre a extensão e o Taxify. |
| **PES-RN-20 Parada imediata** | A extensão encerra a execução, sem tentar de novo, e informa o motivo (`stopReason`) diante de:<br>- captcha no modo (a): passa para a pausa da PES-RN-17;<br>- página de login ou de sessão encerrada (`LOGGED_OUT`);<br>- HTTP diferente de 200 (`HTTP_ERROR`, com o status);<br>- página sem os elementos esperados, ou seja, sem a tabela displaytag ou o formulário (`UNEXPECTED_PAGE`);<br>- ZIP que não abre ou tipo de conteúdo diferente (`UNEXPECTED_DOWNLOAD`);<br>- aba fechada ou navegada para fora (`TAB_CLOSED`);<br>- erro da rota de importação (`IMPORT_FAILED`);<br>- teto atingido (`LIMIT_REACHED`);<br>- botão "Parar" do Fiscal (`STOPPED_BY_USER`).<br>A mensagem "mais de 500 registros" é esperada e não para: vale a divisão adaptativa da PES-RN-20a. |
| **PES-RN-20a Divisão adaptativa** | A consulta começa no maior período do plano (semana) e, a cada "mais de 500", desce um nível: **semana → dia → meio-dia** (00:00–11:59 e 12:00–23:59). O meio-dia só existe se o formulário aceitar hora (LEV-PE-3, P-PES-18). Se não aceitar, ou se o meio-dia ainda passar de 500, o dia fica `TOO_MANY_RESULTS` no cursor, a extensão segue o plano e a cobertura mostra o dia em aberto.<br>Uma empresa que já precisou descer de nível começa no nível que funcionou nas consultas seguintes (`preferredGranularity` no plano). É o caso das 2 empresas com mais de 500 por semana, que começam por dia.<br>Cada "mais de 500" conta como requisição. |
| **PES-RN-21 Plano de coleta** | O backend monta o plano (6.5): **só** as empresas que estão na lista de vinculadas (PES-RN-22) **e** no Taxify, ativas, com plano, de UF PE e (se FISCAL) na carteira, por modelo. **Cursor por empresa × modelo × dia** (`state_portal_collection_days`: `PENDING`, `DONE` ou `TOO_MANY_RESULTS`). Um dia vira `DONE` quando todas as páginas das consultas que o cobrem foram tratadas e os ZIPs foram aceitos pela 6.1. Se a sessão parar no meio, o dia continua `PENDING`.<br>- **Carga inicial:** os dias de hoje − `TAXIFY_STATE_PORTAL_COLLECTOR_INITIAL_LOAD_DAYS` (padrão 56, 8 semanas) até ontem. Enquanto houver dia `PENDING` anterior a hoje, o escritório fica no modo atraso (`CATCH_UP`, PES-RN-27): rodadas a cada 10 min, 450 por sessão e 1.500 por dia. **É retomável:** cada sessão continua do primeiro dia `PENDING`, e o dia já `DONE` não é consultado de novo;<br>- **Rotina:** o dia anterior, mais os dias `PENDING` que sobraram e a releitura de `TAXIFY_STATE_PORTAL_COLLECTOR_REREAD_DAYS` (padrão 2) dias já `DONE`, para pegar as notas transmitidas depois (contingência). A releitura entra na mesma consulta do dia anterior, porque o período é contínuo e só as chaves que faltam são baixadas (PES-RN-19a);<br>- dias contíguos `PENDING` são agrupados em consultas de até 7 dias (ou no `preferredGranularity`);<br>- ordem: empresas em `NEVER_IMPORTED` e `STALE` primeiro, depois a maior defasagem; NF-e e NFC-e intercaladas;<br>- a NFC-e só entra se a empresa tiver IE de PE; sem IE, fica `NO_STATE_REGISTRATION` no plano;<br>- **modelo sem histórico (correção do QA, 04/12):** a empresa elegível de PE entra no plano para 55 e 65 **mesmo sem nota de saída em 90 dias e sem importação**, para descobrir NF-e/NFC-e que só existem no e-Fisco. Para não gastar requisição, esse modelo (`discovery: true` no item) entra **no fim da fila**, só com os dias `PENDING`, agrupados por semana, e **só uma vez por semana**: a consulta acontece quando há 7 dias pendentes acumulados ou um dia pendente com mais de 7 dias. Não há releitura, não entra nas rodadas menores, não põe o escritório no modo `CATCH_UP` e não conta na estimativa. Fora da semana, o item não aparece e conta em `skipped.NO_RECENT_EMISSION`. Quando a primeira nota aparece (importação ou captura), o modelo passa a ter cobertura e segue o ritmo normal desta regra;<br>- o dia corrente só entra nas rodadas menores (PES-RN-27), com o período até o momento, e **nunca vira `DONE`** no próprio dia: fica `PENDING` até a rodada principal do dia seguinte.<br>A extensão reserva a cota em blocos (6.6) e envia os ZIPs pela 6.1 com o `collectionRunId`. Ao fechar cada consulta, informa os dias cobertos (6.11). |
| **PES-RN-22 Lista de vinculadas (backend)** | O backend lê "Empresas sob Responsabilidade" (`PRConsultarEmpresasPorContador`, sem captcha) com o login da Fronteira (`EfiscoClient.login()` e o e-CPF em `firm_certificates`):<br>- uma vez por dia (`TAXIFY_STATE_PORTAL_LINKED_CRON`, padrão `0 40 6 * * *`, Recife, antes da Fronteira das 7h), e no botão "Atualizar lista" (ADMIN), com no mínimo 1 h entre leituras;<br>- reserva por escritório entre instâncias (`state_portal_linked_sync.lease_owner/lease_until`);<br>- desafio da Cloudflare ou login recusado: para, sem contorno, como a Fronteira.<br>Grava só o **casamento** com empresas do escritório (CNPJ ou IE → `company_id`) e a contagem das que não estão no Taxify (`unmatchedCount`, sem guardar o CNPJ delas). Lista vazia ou falha não apaga a lista anterior. A navegação exata da página entra na LEV-PE-3 (`cd_menu`, campos, paginação). |
| **PES-RN-23 Token do coletor** | A extensão não usa a senha nem o token de login do Taxify. Quando o usuário (ADMIN ou FISCAL) clica "Importar saídas de PE" no Taxify, o Taxify emite um token e o entrega à extensão sem passo extra. Pelo ícone da extensão sem token, ela abre essa página do Taxify, que exige o login de sempre. O token é:<br>- JWT com escopo `state-portal-collector`;<br>- TTL `TAXIFY_STATE_PORTAL_COLLECTOR_TOKEN_TTL_HOURS` (padrão 12, para cobrir as rodadas do dia);<br>- `jti` registrado;<br>- válido só nas rotas 6.1, 6.5, 6.6 e 6.7, com a carteira do usuário;<br>- revogado ao encerrar a execução ou pelo botão "Desconectar".<br>A entrega vai da página do Taxify para a extensão por `externally_connectable` restrito ao domínio do Taxify. |
| **PES-RN-24 Permissões da extensão** | `host_permissions` só para `nfeconsulta.sefaz.pe.gov.br`, `nfce.sefaz.pe.gov.br`, `efisco.sefaz.pe.gov.br`, `efiscoi.sefaz.pe.gov.br` e o domínio do Taxify. Sem `cookies`, sem `webRequest` de leitura de cabeçalho, sem acesso a outras abas. As requisições ao e-Fisco saem do content script da própria aba (mesma origem). `id_sessao`, cookies e o HTML do portal **nunca** são enviados ao Taxify nem gravados no `storage` da extensão. Para o Taxify vão só os ZIPs, as contagens e os códigos de parada. Sem telemetria de terceiros. |
| **PES-RN-25 Transparência** | **Obrigatória: nada fica escondido.**<br>- A aba do e-Fisco é uma aba normal, sempre acessível e nunca oculta nem minimizada à força;<br>- o painel de progresso é mínimo e discreto (popup da extensão ou faixa no canto da aba): "Empresa X de Y", notas baixadas, requisições usadas/teto e o botão **Parar**;<br>- no fim, um resumo: empresas, dias concluídos, notas novas, já existentes, dias `TOO_MANY_RESULTS` e o motivo da parada;<br>- o log de cada execução fica no Taxify (`state_portal_collection_runs`, rota 6.7, tela de histórico), só com contagens e códigos.<br>As rodadas agendadas (PES-RN-27) rodam em segundo plano, mas continuam visíveis:<br>- o ícone da extensão mostra um selo enquanto roda, e o painel abre com um clique;<br>- a aba do e-Fisco usada fica numa janela normal, nunca oculta;<br>- cada rodada aparece no histórico do Taxify. |
| **PES-RN-26 Fluxo do Fiscal ("só o captcha")** | 1. O Fiscal clica **"Importar saídas de PE"** no Taxify (Captura) ou no ícone da extensão.<br>2. A extensão pede o plano (6.5). Sem plano (teto, nada pendente, execução ativa), mostra o motivo e para.<br>3. **Login:** sem sessão do e-Fisco aberta, a extensão abre o e-Fisco numa aba e aciona o "Entrar com certificado" da própria página. **A escolha do certificado é do Chrome**, que mostra o seletor. Opcional, por configuração do usuário ou da TI (não da extensão): a política do Chrome `AutoSelectCertificateForUrls` para `https://efisco.sefaz.pe.gov.br` e `https://efiscoi.sefaz.pe.gov.br`, com o filtro pelo emissor ou pelo titular do e-CPF, escolhe o certificado sozinha. Ela fica documentada na ajuda, com o aviso de que vale para qualquer site daquela URL naquele perfil do Chrome. A extensão nunca digita PIN nem senha. A3 com PIN continua pedindo o PIN ao Fiscal.<br>4. **Captcha:** quando a página pede, a extensão traz a aba da SEFAZ para a frente, numa janela pequena (`chrome.windows` tipo popup), rolada até o widget e com a faixa "Confirme que você não é um robô para a SEFAZ-PE". O widget é o da própria página, nunca copiado nem embutido em outra página. O Fiscal marca e a extensão segue.<br>5. **Automático:** a extensão navega pelo menu até "Consulta e Download de NFe/NFCe" (a janela auxiliar com a sessão na URL fica no navegador; a URL nunca vai ao Taxify nem ao log). Depois:<br>- preenche os filtros (`tipoContrib=E`, IE, CNPJ, período);<br>- consulta e pagina;<br>- consulta as chaves que faltam (PES-RN-19a), marca e baixa;<br>- envia à 6.1, fecha os dias (6.11) e passa para o próximo item.<br>6. **Retomar e parar:** "Parar", fim do plano ou teto encerram a execução (6.7) com o resumo. A próxima sessão continua do cursor. Se o captcha voltar, volta ao passo 4. Logout, erro ou página inesperada: para (PES-RN-20). |

| **PES-RN-27 Agendamento na extensão (decisão do Tony, 04/12)** | Uma sessão por dia, criada pelo Fiscal (login e captcha). A partir dela, a extensão roda em segundo plano pelo `chrome.alarms` no service worker:<br>- **rodada principal**, diária, no horário `mainRunAt` (padrão 08:00, Recife; configurável no plano). Importa o dia anterior, mais os pendentes e a releitura (PES-RN-21);<br>- **rodadas menores**, a cada `intradayEveryMinutes` (padrão 120), entre `intradayFrom` e `intradayTo` (padrão 08:00 a 18:00). Importam o dia corrente até o momento, **só enquanto a sessão do e-Fisco continuar válida naturalmente**.<br>Todas respeitam o ritmo e os tetos da PES-RN-19 (a cota diária é a soma das rodadas) e a execução única por escritório (6.5).<br>**Modo atraso (`CATCH_UP`, decisão do Tony, 04/12):** existe atraso quando há dia `PENDING` anterior a hoje, seja na carga inicial ou depois de uma sessão expirada. Nesse caso, a extensão roda a cada `catchUpEveryMinutes` (padrão 10), sempre que a sessão continuar válida naturalmente, e:<br>- cada rodada vai até a sessão cair (sem teto por rodada, decisão de 04/12);<br>- o dia tem no máximo 3.000 (trava de segurança por escritório);<br>- o ritmo é de 2,5 s;<br>- um alarme que dispara com uma rodada ainda em curso não abre outra; a próxima espera o fim da atual.<br>Quando não sobra dia `PENDING` anterior a hoje ("importado tudo"), a extensão **volta sozinha ao modo normal**: a principal às 8h e as menores a cada 2 h no horário comercial. **Não se mantém o ritmo de 10 min depois de alcançar:** uma rodada de manutenção custa cerca de 38 consultas (1 por empresa × modelo), e a cada 10 min isso daria cerca de 2.300 requisições por dia. O modo vem do backend em cada plano (`schedule.mode`), e a extensão reprograma os alarmes ao recebê-lo.<br>**É proibido manter a sessão viva de propósito.** Nada de keep-alive, ping, recarga periódica ou requisição feita só para a sessão não expirar ou para evitar o captcha. A extensão só chama o e-Fisco dentro de uma rodada com trabalho no plano.<br>**Sessão expirada:** a rodada não roda. A extensão mostra uma notificação do Chrome ("A sessão do e-Fisco expirou. Clique para entrar e confirmar o captcha") e o Fiscal resolve quando puder (PES-RN-26 passos 3 e 4). Nada se perde: o cursor retoma.<br>**Só funciona com o Chrome aberto** na máquina do Fiscal, com a extensão ativa. Não é cron de servidor: o backend não dispara nada. Um alarme perdido (Chrome fechado ou computador suspenso) roda uma vez quando o Chrome volta, se ainda estiver dentro da janela; os alarmes atrasados não se acumulam.<br>Os horários vêm do plano (6.5, `schedule`) e ficam guardados no `storage` da extensão. Ali não há segredo de sessão. |
| **PES-RN-28 Alerta de atraso no painel** | O painel e a tela de cobertura mostram **"Última importação de saídas PE"**: o `finished_at` da última execução com pelo menos um dia `DONE` ou um ZIP aceito, por escritório. Com mais de `TAXIFY_STATE_PORTAL_COLLECTOR_STALE_HOURS` (padrão 24) sem importar, aparece uma faixa amarela para o ADMIN e para o FISCAL: "Saídas de PE sem importar há X h. Abra o Chrome e confirme o captcha do e-Fisco". Escritório sem a 1b ligada não vê a faixa.<br>**Progresso da carga (modo atraso):** o painel mostra os dias pendentes por empresa e modelo e a previsão de término:<br>- `R` = requisições estimadas para os dias pendentes. A estimativa é 1 consulta por intervalo de dias mais `ceil(notas/25)` páginas e downloads, com as notas pela média diária da empresa nos últimos 56 dias, de qualquer origem;<br>- `C` = trava diária (3.000), descontado o já usado hoje;<br>- `estimatedFinishDate` = hoje + `ceil(max(0, R − C_hoje) / 3.000)` dias (Recife).<br>O texto diz "se a sessão do e-Fisco continuar válida". Exemplo: R = 2.400 e 0 usado hoje → hoje + ceil(0/3.000) = hoje (com a trava antiga de 1.500 seria amanhã). |

**Conta de carga (medida em produção, 2,5 s por requisição):**

| Cenário | Requisições | Tempo |
|---|---|---|
| Rotina diária (dia anterior + releitura) | ~75 | ~3 min |
| Uma semana | ~300 (pico ~400) | ~12 min (pico ~17 min) |
| Um mês | ~1.200 | ~50 min |
| Carga inicial de 8 semanas | ~2.400 | ~1 h 40, no mesmo dia se a sessão durar (trava de 3.000/dia), retomável |

O SIEG não é chamado.

## 6. Contrato da API (fase 1)

Base `/api/v1`, formato de erro único. Com o teto desligado, as rotas novas respondem 404 `error.stateportal.disabled`. `companyId` de outro escritório ou de fora da carteira responde 404 `error.company.not.found`.

### 6.1 `POST /integrations/state-portal/{uf}/imports` (ADMIN e FISCAL; multipart `files`)
Resposta 200:
```json
{
  "importId": "…",
  "files": 3,
  "totals": {"xmlRead": 104, "stored": 30, "alreadyPresent": 20, "events": 0,
             "ignoredCteAuthorized": 25, "ignoredPassageRecord": 4, "unsupported": 0, "parseErrors": 0,
             "notNfe": 0, "inactive": 0, "notInPlan": 0, "notInPortfolio": 0, "notRegistered": 25, "ufMismatch": 0},
  "companies": [{"companyId": "…", "companyName": "Empresa Alfa Ltda", "model": "55", "stored": 20, "alreadyPresent": 5,
                 "coveredUntil": "2026-12-01"}],
  "rejections": [{"fileName": "downloadNotas_20261203.zip/abc.xml", "code": "error.fiscalXml.import.parse"}]
}
```
- `companies` é ordenado por `companyName` e depois por `model`, e lista só as empresas visíveis ao usuário.
- `rejections` vem limitado a 100 itens.
- Conta: `xmlRead` = soma de todas as outras contagens de `totals`, exceto `ufMismatch` (aviso). No exemplo: 30 + 20 + 25 + 4 + 25 = 104.

| Status | code | Texto (pt) |
|---|---|---|
| 404 | `error.stateportal.disabled` | A importação do portal estadual não está disponível. |
| 404 | `error.stateportal.provider.not.found` | Não há importação para este estado. |
| 409 | `error.stateportal.provider.disabled` | A importação deste estado ainda não está ligada. |
| 400 | `error.stateportal.import.empty` | Envie ao menos um arquivo ZIP ou XML baixado do portal. |
| 400 | `error.stateportal.import.too.many.files` | Envie no máximo {maxFiles} arquivos por vez. Campo extra: `maxFiles` |
| 413 | `error.stateportal.import.too.large` | Os arquivos passam de {maxMb} MB. Envie em partes. Campo extra: `maxMb` |
| 400 | `error.fiscalXml.import.no.xml.found` (existente) | (texto existente) |
| 403 | `error.firm.access.blocked` (existente) | (texto existente) |

### 6.2 `GET /integrations/state-portal/coverage?uf=PE&status=&model=&companyId=&page=0&size=50` (ADMIN e FISCAL, carteira)
```json
{
  "summary": {"STALE": 6, "NEVER_IMPORTED": 3, "COVERED": 25, "NO_RECENT_EMISSION": 145},
  "content": [{
    "companyId": "…", "companyName": "Empresa Alfa Ltda", "companyDocument": "12345678000195",
    "stateRegistration": "0123456-78", "status": "STALE",
    "models": [{"model": "55", "status": "STALE", "coveredFrom": "2026-11-01", "coveredUntil": "2026-11-24",
                "daysWithoutImport": 10, "lastImportAt": "2026-11-25T10:02:00-03:00", "documents": 230,
                "lastOutboundAnySourceAt": "2026-12-03T16:40:00-03:00"}]
  }],
  "page": 0, "size": 50, "totalElements": 179
}
```
- Ordenação: `status` na ordem `NEVER_IMPORTED`, `STALE`, `COVERED`, `NO_RECENT_EMISSION`; depois `daysWithoutImport` decrescente; depois `companyName`.
- `size` máximo: 200.
- `NOT_APPLICABLE` só aparece com `status=NOT_APPLICABLE`.

### 6.3 `GET /integrations/state-portal/imports?page=0&size=20` (ADMIN vê todas; FISCAL vê as dele)
Histórico com `importId`, `createdAt`, `userName`, `files` e `totals`, ordenado por `createdAt` decrescente; `size` máximo: 100.

### 6.5 `GET /integrations/state-portal/PE/collection-plan` (token do coletor ou sessão do Taxify; ADMIN e FISCAL)
```json
{
  "collectionRunId": "…",
  "phase": "INITIAL_LOAD",
  "limits": {"pauseMinMs": 2500, "pauseMaxMs": 3000, "maxRequestsPerSession": 1500, "requestsLeftToday": 1500,
             "quotaBlock": 25},
  "linkedListReadAt": "2026-12-05T06:40:12-03:00",
  "items": [
    {"companyId": "…", "companyName": "Empresa Alfa Ltda", "cnpj": "12345678000195", "stateRegistration": "012345678",
     "model": "55", "preferredGranularity": "DAY", "discovery": false,
     "ranges": [{"from": "2026-10-10", "to": "2026-10-16"}, {"from": "2026-10-17", "to": "2026-10-23"}]}
  ],
  "totals": {"pendingDays": 1820, "estimatedRequests": 2400},
  "schedule": {"mainRunAt": "08:00", "intradayEveryMinutes": 120, "intradayFrom": "08:00", "intradayTo": "18:00",
               "catchUpEveryMinutes": 10, "mode": "CATCH_UP|NORMAL",
               "zone": "America/Recife", "runType": "MAIN|INTRADAY|CATCH_UP|MANUAL"},
  "catchUp": {"pendingDays": 1820, "estimatedRequests": 2400, "estimatedFinishDate": "2026-12-06"},
  "skipped": {"NOT_LINKED": 9, "NO_STATE_REGISTRATION": 1, "NOT_IN_PORTFOLIO": 0}
}
```
- Cria a linha da execução (`STARTED`).
- A ordem dos itens segue a PES-RN-21.

| Status | code | Texto (pt) |
|---|---|---|
| 404 | `error.stateportal.collector.disabled` | A coleta no e-Fisco não está disponível. |
| 409 | `error.stateportal.collector.linked.list.missing` | Atualize a lista de empresas vinculadas ao contador antes de coletar. |
| 429 | `error.stateportal.collector.daily.limit` | O limite diário de consultas ao e-Fisco foi atingido. Tente amanhã. Campo extra: `retryAt` |
| 409 | `error.stateportal.collector.run.active` | Já existe uma coleta em andamento neste escritório. Campo extra: `startedBy` (nome) |

Uma execução ativa por escritório de cada vez: reserva atômica em `state_portal_collection_runs` (`status=STARTED` com `heartbeat_at` nos últimos 5 min). Isso reforça a moderação.

### 6.6 `POST /integrations/state-portal/collection-runs/{id}/quota` (token do coletor)
- Corpo: `{"requested": 25, "usedSinceLast": 25}`.
- Resposta: 200 `{"granted": 25, "requestsLeftToday": 2950, "requestsLeftSession": null, "requestsUsedToday": 50, "dailyLimit": 3000, "requestsUsedRun": 25}` (`requestsLeftSession` null = sem teto por sessão). `requested=0` = só heartbeat (sem cota), usado durante a espera do captcha ou do login.
- `granted` pode ser menor que o pedido, ou 0 (teto). A extensão nunca passa do que recebeu.
- Também atualiza o `heartbeat_at`.
- Erros: 429 `daily.limit` com `retryAt`; 409 `error.stateportal.collector.session.limit`.

### 6.10 `POST /integrations/state-portal/collection-runs/{id}/missing-keys` (token do coletor)
- Corpo: `{"companyId": "…", "model": "55", "keys": ["<44 dígitos>", …]}`, até 25 chaves.
- Resposta: 200 `{"missing": [...], "alreadyPresent": 18}`.
- Registra a origem `STATE_PORTAL_PE` nas presentes.
- Uma consulta por lote, pela `uk (company_id, access_key)`.
- Empresa fora do plano da execução: 404.
- Não conta na cota do e-Fisco.

### 6.11 `POST /integrations/state-portal/collection-runs/{id}/days` (token do coletor)
- Corpo: `{"companyId": "…", "model": "55", "from": "2026-10-10", "to": "2026-10-16", "status": "DONE"|"TOO_MANY_RESULTS", "granularity": "WEEK"|"DAY"|"HALF_DAY", "listed": 412}`.
- Grava o cursor dos dias (upsert idempotente).
- `DONE` só é aceito se as importações da execução para aquela empresa e modelo não tiveram erro.

### 6.7 `POST /integrations/state-portal/collection-runs/{id}/finish` (token do coletor)
- Corpo: `{"stopReason": "COMPLETED|LIMIT_REACHED|LOGGED_OUT|HTTP_ERROR|UNEXPECTED_PAGE|UNEXPECTED_DOWNLOAD|TAB_CLOSED|IMPORT_FAILED|STOPPED_BY_USER|CAPTCHA_ABANDONED", "httpStatus": null, "captchas": 1, "requests": 74, "queries": 12, "pages": 30, "downloads": 32, "skippedTooMany": 0, "unusedQuota": 1}`.
- `unusedQuota` devolve a sobra do último bloco ao contador do dia.
- Resposta: 200 com o resumo da execução e o token revogado.
- Execução sem `heartbeat_at` por 10 min vira `ABANDONED` (rotina leve, idempotente).

### 6.8 Lista de vinculadas
- `GET /integrations/state-portal/PE/linked` (ADMIN e FISCAL): `{readAt, status, matchedCount, unmatchedCount, companies: [...carteira]}`.
- `POST /integrations/state-portal/PE/linked/refresh` (ADMIN): 202 `STARTED` ou `ALREADY_RUNNING`; 429 `error.stateportal.linked.too.soon` com `retryAt`; 409 `error.stateportal.credential.missing` (sem o e-CPF da Fronteira).

### 6.9 Uso da rota 6.1 pela extensão
Usa o mesmo contrato, com o header `X-Taxify-Collection-Run: <id>`. As contagens também somam na execução.

### 6.4 Painel (aditivo)
- `channels.STATE_PORTAL = {status, reason, providerKey, mode: "ASSISTED", coveredUntil, daysWithoutImport}`;
- filtro `statePortalStatus`;
- `summary.statePortalStale`.

## 7. Modelo de dados (fase 1; migrations provisórias V91_55/V91_56, renumerar no merge, depois da AX e do Asaas)

- **`state_portal_imports`:**
  - colunas: `id`; `accounting_firm_id`; `user_id`; `provider_key` varchar(30); `files` int; `totals` varchar(1000) (JSON só de contagens); `created_date`;
  - índice (`accounting_firm_id`, `created_date`).
- **`state_portal_coverage`:**
  - colunas: `company_id`; `model` char(2); `accounting_firm_id`; `provider_key`; `covered_from` date; `covered_until` date; `last_import_at`; `documents` int;
  - PK (`company_id`, `model`); índice (`accounting_firm_id`, `covered_until`).
- **Tabelas grandes:** nenhuma coluna nova em `fiscal_documents` nem em `fiscal_document_sources`. A origem nova é só um valor.

**Fase 1b (migrations provisórias V91_57 a V91_59):**
- **`state_portal_linked_companies`**:
  - colunas: `accounting_firm_id`; `company_id`; `read_at`;
  - PK (`accounting_firm_id`, `company_id`);
  - não guarda o CNPJ de quem não é empresa do Taxify.
- **`state_portal_linked_sync`**:
  - colunas: `accounting_firm_id` PK; `read_at`; `status`; `last_error_code`; `matched_count`; `unmatched_count`; `lease_owner`; `lease_until`.
- **`state_portal_collection_runs`**:
  - colunas: `id`; `accounting_firm_id`; `user_id`; `token_jti`; `extension_version` varchar(20); `mode`; `status` (`STARTED`/`FINISHED`/`ABANDONED`); `stop_reason`; `http_status`; `queries`; `pages`; `downloads`; `skipped_too_many`; `import_totals` (JSON de contagens); `started_at`; `heartbeat_at`; `finished_at`;
  - índice (`accounting_firm_id`, `status`, `heartbeat_at`).
- **`state_portal_collector_daily`**:
  - colunas: `accounting_firm_id`; `day` date (Recife); `requests` int;
  - PK (`accounting_firm_id`, `day`);
  - reserva em bloco por `UPDATE … SET requests = requests + :g WHERE requests + :g <= :max` (atômico, duas instâncias). Sem linha, cria antes; sem bloco cheio, concede o que sobra.
- **`state_portal_collection_days`**:
  - colunas: `company_id`; `model` char(2); `day` date; `accounting_firm_id`; `status` (`PENDING`/`DONE`/`TOO_MANY_RESULTS`); `granularity`; `listed` int; `run_id`; `updated_at`;
  - PK (`company_id`, `model`, `day`); índice (`accounting_firm_id`, `status`, `day`);
  - volume: 38 empresas × até 2 modelos × 56 dias ≈ 4.300 linhas na carga inicial e cerca de 60 por dia depois. Linhas `DONE` com mais de 400 dias podem ser expurgadas.
- **`state_portal_collection_runs`** ganha `phase` (`INITIAL_LOAD`/`ROUTINE`) e `requests`.

## 8. Variáveis de ambiente (fase 1)

| Variável | Padrão | Quem liga |
|---|---|---|
| `TAXIFY_STATE_PORTAL_IMPORT_ENABLED` | `false` | devops, com aprovação do Tony |
| `TAXIFY_STATE_PORTAL_UFS` | vazio | devops (fase 1: `PE`) |
| `TAXIFY_STATE_PORTAL_FIRMS` | vazio | devops, só com o catálogo desligado |
| `TAXIFY_STATE_PORTAL_IMPORT_MAX_FILES` | `50` | devops |
| `TAXIFY_STATE_PORTAL_IMPORT_MAX_MB` | `50` | devops (alinhar ao limite de multipart do Spring e do Caddy) |
| `TAXIFY_STATE_PORTAL_REMINDER_DAYS` | `7` | devops |

Nenhuma rotina agendada e nenhuma chamada externa na fase 1.

**Fase 1b:**

| Variável | Padrão | Quem liga |
|---|---|---|
| `TAXIFY_STATE_PORTAL_COLLECTOR_ENABLED` | `false` | devops, com aprovação do Tony. Teste só na CS Hub: autorizado já. Outros escritórios ou uso permanente: só com a P-PES-13 respondida |
| `TAXIFY_STATE_PORTAL_COLLECTOR_PAUSE_MIN_MS` / `_MAX_MS` | `2500` / `3000` (mínimo embutido na extensão: 2500) | devops |
| `TAXIFY_STATE_PORTAL_COLLECTOR_MAX_REQUESTS_PER_SESSION` | `0` = sem teto por sessão (decisão de 04/12); `450` liga a opção antiga | devops |
| `TAXIFY_STATE_PORTAL_COLLECTOR_MAX_REQUESTS_PER_DAY` | `3000` (trava de segurança por escritório e dia, Recife, em qualquer modo) | devops |
| `TAXIFY_STATE_PORTAL_COLLECTOR_FIRM_DAILY_LIMITS` | vazio (`firmId:limite,...` sobrepõe a trava de um escritório) | devops |
| `TAXIFY_STATE_PORTAL_COLLECTOR_TOKEN_TTL_HOURS` | `12` (token do coletor; o `finish` não revoga, só o "Desconectar" ou a validade) | devops |
| `TAXIFY_STATE_PORTAL_COLLECTOR_CATCHUP_EVERY_MINUTES` | `10` | devops |
| `TAXIFY_STATE_PORTAL_COLLECTOR_QUOTA_BLOCK` | `25` | devops |
| `TAXIFY_STATE_PORTAL_COLLECTOR_INITIAL_LOAD_DAYS` | `56` | devops |
| `TAXIFY_STATE_PORTAL_COLLECTOR_REREAD_DAYS` | `2` | devops |
| `TAXIFY_STATE_PORTAL_COLLECTOR_TOKEN_TTL_HOURS` | `12` (cobre o dia das rodadas; renovado pela página do Taxify quando aberta, nunca com a sessão do e-Fisco) | devops |
| `TAXIFY_STATE_PORTAL_COLLECTOR_MAIN_RUN_AT` | `08:00` (Recife) | devops |
| `TAXIFY_STATE_PORTAL_COLLECTOR_INTRADAY_EVERY_MINUTES` | `120` (0 = sem rodadas menores) | devops |
| `TAXIFY_STATE_PORTAL_COLLECTOR_INTRADAY_FROM` / `_TO` | `08:00` / `18:00` | devops |
| `TAXIFY_STATE_PORTAL_COLLECTOR_STALE_HOURS` | `24` | devops |
| `TAXIFY_STATE_PORTAL_LINKED_CRON` | `0 40 6 * * *` (Recife) | devops (não pode coincidir com a Fronteira) |
| `TAXIFY_STATE_PORTAL_LINKED_ENABLED` | `false` | devops, com aprovação do Tony (é uma leitura do e-Fisco no backend, como a Fronteira) |

## 9. Logs (só ids e contagens)
- `stateportal.import firm={id} user={id} provider=STATE_PORTAL_PE files=… xmlRead=… stored=… alreadyPresent=… ignoredCteAuthorized=… ignoredPassageRecord=… notRegistered=… notInPortfolio=… parseErrors=… ms=…`
- `stateportal.collector.run run={id} firm={id} user={id} version=… mode=… status=… stopReason=… httpStatus=… queries=… pages=… downloads=… ms=…`
- `stateportal.collector.query run={id} company={id} model=… days=…`
- `stateportal.linked.sync firm={id} status=… matched=… unmatched=… code=…`
- **Nunca:** CNPJ, IE, chave, nome de arquivo interno (contém a chave), nome de empresa, valor, `id_sessao`, cookie, token do coletor ou HTML do portal.

## 10. Critérios de aceite

| CA | RN | Dado / Quando / Então |
|---|---|---|
| CA-PES-01 | 03 | Dado o teto desligado; então 404 `error.stateportal.disabled` nas rotas e nenhum canal no painel. |
| CA-PES-02 | 02 | Dado `UFS=PE`; então empresa de SP fica `NOT_APPLICABLE/UF_WITHOUT_PROVIDER`, empresa sem UF fica `COMPANY_WITHOUT_UF`, e a situação geral delas não muda. |
| CA-PES-03 | 06, 08, 09, 10 | Dado um ZIP de NF-e com 25 `.xml` de Alfa, 25 `_cteAtz.xml` e 4 `_RegPassag.xml`; quando um ADMIN importa; então 25 notas são gravadas em Alfa como `OUTBOUND`, com a origem `STATE_PORTAL_PE`, e as contagens são `ignoredCteAuthorized=25` e `ignoredPassageRecord=4`. |
| CA-PES-04 | 10 | Dado 5 dessas notas já gravadas pelo SIEG; então ficam 20 novas e 5 `alreadyPresent`, e as 5 ganham a segunda origem sem novo documento. |
| CA-PES-05 | 09, 10 | Dado um ZIP de NFC-e (modelo 65) de Beta; então as notas aparecem na lista de NFC-e de Beta como saída. |
| CA-PES-06 | 09 | Dado três ZIPs misturando Alfa, Beta e um emitente sem cadastro; então cada nota vai para a emitente, e as do emitente sem cadastro contam `notRegistered`, sem gravar. |
| CA-PES-07 | 05, 09 | Dado um FISCAL com Alfa na carteira e sem Beta; quando importa um ZIP com notas das duas; então só Alfa recebe, as de Beta contam `notInPortfolio`, e `companies` não mostra Beta. |
| CA-PES-08 | 09 | Dado que o CNPJ de Alfa também existe no escritório B; quando A importa; então nada é gravado em B. |
| CA-PES-09 | 12 | Dado o mesmo pacote importado duas vezes ao mesmo tempo; então cada nota existe uma vez e nenhuma requisição dá erro. |
| CA-PES-10 | 13, 14 | Dado Alfa importada até 24/11 e hoje 04/12 (Recife); então `daysWithoutImport=10` e a situação é `STALE`. Dado Gama sem saída em 90 dias; então `NO_RECENT_EMISSION`. Dado Delta com saída pelo SIEG e nenhuma importação; então `NEVER_IMPORTED`. |
| CA-PES-11 | 06 | Dado 51 arquivos; então 400 `too.many.files` com `maxFiles=50`. |
| CA-PES-12 | 03 | Dado o escritório bloqueado; então a importação é recusada com `error.firm.access.blocked` e a cobertura responde. |
| CA-PES-13 | 12 | Dado uma importação; então o histórico e o log não trazem chave, CNPJ, IE nem nome de arquivo. |
| CA-PES-14 | 16 | Dado o coletor desligado; então 6.5 a 6.7 respondem 404 `collector.disabled`, e a extensão não faz nenhuma requisição ao e-Fisco. |
| CA-PES-15 | 17, 18, 26 | Dado que a página mostra um captcha; então a extensão pausa, traz a aba da SEFAZ para a frente rolada até o widget, com a faixa "Confirme que você não é um robô para a SEFAZ-PE", e segue sozinha depois que o Fiscal marca. Se o captcha voltar, mostra de novo. A revisão do código não encontra leitura ou preenchimento de token, chamada a serviço de captcha nem remoção de campo. |
| CA-PES-16 | 19 | Dado o plano com pausa de 2.500 a 3.000 ms; então o intervalo medido entre duas requisições quaisquer ao e-Fisco (consulta, página ou download) nunca é menor que 2.500 ms, nunca há mais de 24 por minuto e nunca há duas em paralelo. Dado um plano adulterado com 500 ms; então a extensão usa 2.500. |
| CA-PES-17 | 19 | Dado `requestsLeftToday=10` e duas abas pedindo bloco de 25 ao mesmo tempo; então a soma concedida é 10, e o contador do dia não passa do teto. Sem teto por sessão (padrão), uma sessão só para por queda da sessão do e-Fisco ou pela trava diária de 3.000 (`LIMIT_REACHED`). |
| CA-PES-17a | 19, 21, 27 | Dado o escritório com dias pendentes; então o modo é `CATCH_UP`, com rodadas a cada 10 min, sem teto por rodada (até a sessão cair) e no máximo 3.000 no dia (trava diária). Quando o último dia pendente anterior a hoje fica `DONE`; então o modo volta sozinho a `NORMAL` (8h + a cada 2 h), e os alarmes de 10 min são removidos. |
| CA-PES-17b | 21 | Dado uma carga inicial interrompida por "Parar" no dia 20/10 de Alfa; quando a próxima sessão começa; então o plano começa no primeiro dia `PENDING` (20/10), e nenhum dia `DONE` é consultado de novo. |
| CA-PES-17c | 19a | Dado uma página com 25 chaves, das quais 18 já estão no Taxify; então a extensão marca e baixa só 7, e as 18 ganham a origem `STATE_PORTAL_PE`. Dado 25 de 25 presentes; então não há download daquela página. |
| CA-PES-17d | 26 | Dado o Fiscal sem sessão no e-Fisco; quando clica "Importar saídas de PE"; então a extensão abre o login com certificado, o seletor é o do Chrome (ou nenhum, com `AutoSelectCertificateForUrls`), e o Fiscal só interage com o seletor e o captcha. |
| CA-PES-17f | 27 | Dado a sessão criada às 07:50 e válida; então às 08:00 roda a principal (dia anterior) e, a cada 2 h até 18:00, uma menor com o dia corrente até o momento. Todas ficam no histórico (`runType`), e a soma do dia não passa do teto. |
| CA-PES-17g | 27 | Dado que a sessão expirou às 13:00; então a rodada das 14:00 não chama o e-Fisco além do que detecta a expiração, mostra a notificação e encerra com `LOGGED_OUT`. Quando o Fiscal resolve o captcha às 15:30, a rodada seguinte retoma pelo cursor. |
| CA-PES-17h | 27 | Revisão do código e medição no simulado: entre as rodadas, **nenhuma** requisição ao e-Fisco (sem keep-alive, ping nem recarga). Fora das rodadas, o tráfego para os hosts da SEFAZ é zero. |
| CA-PES-17i | 28 | Dado a última importação há 26 h; então o painel mostra "Última importação de saídas PE" com a faixa amarela. Com 23 h, sem faixa. |
| CA-PES-17e | 25 | Durante a execução, a aba do e-Fisco continua visível e navegável, o painel mostra "Empresa X de Y", as notas e o botão Parar, e o resumo final aparece também no histórico do Taxify. |
| CA-PES-18 | 20 | Dado que, no meio da execução, a resposta é a página de login; então a extensão para com `LOGGED_OUT`, sem nova tentativa, e os ZIPs já enviados ficam gravados. |
| CA-PES-19 | 20a | Dado "mais de 500 registros" para a semana de 24/11 a 30/11; então a extensão consulta dia a dia. Dado o dia 26/11 com mais de 500 e o formulário aceitando hora; então consulta 00:00–11:59 e 12:00–23:59. Sem hora, ou com o meio-dia ainda acima de 500, o dia fica `TOO_MANY_RESULTS` e o plano segue. Na sessão seguinte, a empresa começa por dia (`preferredGranularity=DAY`). |
| CA-PES-20 | 21, 22 | Dado Delta fora da lista de vinculadas; então Delta não aparece no plano (`skipped.NOT_LINKED`) e fica `NOT_LINKED` na cobertura. |
| CA-PES-21 | 22 | Dado uma falha na leitura da lista; então a lista anterior continua valendo, com `status=ERROR` e só o código gravado. |
| CA-PES-22 | 23, 24 | Dado o token do coletor; então ele é aceito em 6.1, 6.5, 6.6 e 6.7 e recusado (401) em qualquer outra rota. Os ZIPs enviados não carregam `id_sessao` nem cookie, e nada disso aparece no log do Taxify. |
| CA-PES-23 | 6.5 | Dado uma execução ativa do usuário X; quando Y pede um plano; então 409 `run.active`. Dado X sem heartbeat por 10 min; então a execução vira `ABANDONED` e Y pode começar. |

## 11. Casos de teste (dados fictícios)

Escritório A. Empresas: Alfa `12.345.678/0001-95` (PE, IE 0123456-78, NF-e), Beta `98.765.432/0001-98` (PE, NFC-e), Gama `45.678.901/0001-23` (PE, não emite), Delta `11.444.777/0001-61` (PE, emite, nunca importou), Épsilon `33.444.555/0001-00` (SP). O escritório B tem uma empresa com o CNPJ de Alfa.

| CT | Cenário | Esperado |
|---|---|---|
| CT-PES-01 | ZIP com 54 arquivos (25 + 25 `_cteAtz` + 4 `_RegPassag`) de Alfa | `stored=25`, `ignored`=25+4; `xmlRead`=54 |
| CT-PES-02 | Três ZIPs: 25 de Alfa (55), 25 de Beta (65), 10 de emitente sem cadastro | Alfa 25, Beta 25, `notRegistered=10`; 60 lidos |
| CT-PES-03 | Mesmo pacote reenviado | `stored=0`, `alreadyPresent=50` (Alfa e Beta), `notRegistered=10` |
| CT-PES-04 | ZIP baixado como destinatário (emitentes de fora, destinatária Alfa) | Tudo `notRegistered`; nada gravado (P-PES-12) |
| CT-PES-05 | Nota de Alfa emitida às 23:50 de 30/11 (Recife), servidor em UTC (02:50 de 01/12) | `covered_until`=30/11 |
| CT-PES-06 | Virada: importação com notas de 28/12 a 03/01 | `covered_from`=28/12, `covered_until`=03/01; notas em seus meses pela emissão |
| CT-PES-07 | Importação mais antiga depois de uma mais nova (20/11 depois de 01/12) | `covered_until` continua 01/12; `covered_from` vai a 20/11 |
| CT-PES-08 | Duas instâncias gravando a cobertura de Alfa ao mesmo tempo | Upsert com `GREATEST/LEAST`: o resultado final é o mesmo da execução em sequência |
| CT-PES-09 | FISCAL sem Beta na carteira importa o ZIP de Beta | `notInPortfolio=25`, nada gravado, `companies` vazio |
| CT-PES-10 | XML corrompido dentro do ZIP | `parseErrors=1`; rejeição com o nome interno na resposta, ausente do log e do histórico |
| CT-PES-11 | Cobertura: hoje 04/12; Alfa até 24/11; Beta até 01/12; Gama sem emissão; Delta com saída do SIEG em 02/12 | `STALE`(10), `COVERED`(3), `NO_RECENT_EMISSION`, `NEVER_IMPORTED`; Épsilon `NOT_APPLICABLE` |
| CT-PES-12 | Carga: 20 ZIPs, 500 notas, 300 empresas no escritório | Uma consulta de empresas, gravação em lotes, sem N+1 |
| CT-PES-13 | Usuário de B chama a cobertura com `companyId` de Alfa de A | 404 |
| CT-PES-14 | Rotina em 05/12 (Recife): Alfa 55 com tudo `DONE` até 04/12 e `REREAD_DAYS=2` | Uma consulta de 02/12 a 04/12; hoje (05/12) não entra; só as chaves que faltam são baixadas |
| CT-PES-15 | Teto por sessão **ligado** (opção, `MAX_REQUESTS_PER_SESSION=450`): 430 usadas e bloco de 25. Padrão (desligado): nenhum limite por sessão | Ligado: `granted=20`; ao chegar a 450, 409 `session.limit`/`LIMIT_REACHED`; sobra 0. Desligado: `granted=25`, só a trava diária limita |
| CT-PES-15a | 2.980 usadas no dia (trava de 3.000), rodada nova pede 25 | `granted=20`; depois 429 `daily.limit` com `retryAt` à 00:00 de Recife |
| CT-PES-15b | Carga inicial: R = 2.400, às 10:00 do dia 1, sessão válida o dia todo | Uma rodada consome até a sessão cair, dentro da trava de 3.000 no dia; previsão = hoje (2.400 ≤ 3.000); ao concluir, volta ao `NORMAL`. Com a sessão caindo antes, o resto fica para a próxima rodada (cursor) |
| CT-PES-16 | Virada do dia: 23:59 com 1.500 usadas, novo bloco às 00:01 (Recife) com o servidor em UTC (03:01) | O dia novo (Recife) tem a cota zerada |
| CT-PES-17 | Duas instâncias concedendo blocos da mesma execução | Contador exato (upsert atômico), nunca acima do teto |
| CT-PES-17a | Carga inicial: 56 dias, 38 empresas/modelos, ~2.400 requisições estimadas | Com a sessão válida, conclui no dia 1 (2.400 ≤ trava de 3.000) e a fase vira `ROUTINE`. Se a sessão cair antes, os dias concluídos ficam `DONE` e o resto `PENDING` para a próxima rodada; acima de 3.000 no dia, `LIMIT_REACHED` e continua no dia seguinte |
| CT-PES-17b | Empresa com média de 1.284 NF-e por semana e pico diário de 602 | Semana: "mais de 500" (1 requisição), depois por dia; no dia de 602, meio-dia (se houver hora) ou `TOO_MANY_RESULTS`; `preferredGranularity=DAY` daí em diante |
| CT-PES-17d | Rodada menor às 14:00 de 05/12 | Período de 05/12 até agora; 05/12 continua `PENDING`; na principal de 06/12 às 08:00, 05/12 é consultado inteiro e vira `DONE` |
| CT-PES-17e | Chrome fechado das 09:00 às 15:10; janela das menores até 18:00 | Uma rodada só às 15:10 (sem acumular as das 10, 12 e 14), se a sessão ainda for válida; se não for, a notificação |
| CT-PES-17f | Conta do dia normal: principal ~75 + 5 menores de ~30 | ≈ 225 requisições; cada sessão bem abaixo de 450 |
| CT-PES-17h | Depois de alcançar o dia corrente às 11:20 | Nenhuma rodada de 10 min a mais; próxima às 12:00 (menor); custo evitado ≈ 38 consultas × 6 por hora |
| CT-PES-17g | Fuso: computador do Fiscal em outro fuso | Os alarmes seguem `America/Recife` do plano, não o fuso local |
| CT-PES-17c | Conta da rotina: 38 empresas/modelos, ~60% sem nota no dia anterior | ≈ 38 consultas + ~20 páginas + ~17 downloads ≈ 75 requisições × 2,5 s ≈ 3 min |
| CT-PES-18 | Lista de vinculadas com 183 empresas, 170 casam com empresas do Taxify | `matched=170`, `unmatched=13`, nenhum CNPJ das 13 gravado |
| CT-PES-19 | Leitura da lista com desafio da Cloudflare | Para sem contorno; `status=BLOCKED`; a lista anterior continua |
| CT-PES-20 | Extensão de um FISCAL sem Beta na carteira | Beta não aparece no plano; um ZIP de Beta enviado mesmo assim conta `notInPortfolio` |
| CT-PES-21 | Escritório B tenta usar o `collectionRunId` de A | 404 |

## 12. Tarefas por agente

| Id | Agente | Tarefa | Depende |
|---|---|---|---|
| B-PES-01 | backend | Migrations da seção 7; `StateOutboundProvider` (fase 1: `providerKey`, `uf`, `mode`, `models`, `supports`), registro e `PeAssistedProvider`; `CaptureChannel.STATE_PORTAL`; `FeatureCatalog` (`state-portal-import`); propriedades | — |
| B-PES-02 | backend | `StatePortalImportService` e rota 6.1: limites, extrator em fluxo, classificação (PES-RN-08), mapa e roteamento (PES-RN-07/09), `persistAll` com `STATE_PORTAL_PE`/`NONE` (aceite do modelo 65), eventos, cobertura com upsert, histórico, log | B-PES-01 |
| B-PES-03 | backend | Rotas 6.2 e 6.3, painel (6.4), coluna `STATE_PORTAL_PE` na completude; isolamento e carteira | B-PES-01 |
| F-PES-01 | frontend | Tela "Importar do e-Fisco" (Captura): soltar vários ZIP/XML, barra de envio, resultado por empresa com as contagens e as rejeições | 6.1 |
| F-PES-02 | frontend | Lista de cobertura (6.2) com filtros, IE para copiar, "importado até", dias sem importação, o guia da seção 5.4 recolhível e o histórico (6.3) | 6.2, 6.3 |
| F-PES-03 | frontend | Canal no painel, filtro e atalho para a importação | 6.4 |
| Q-PES-01 | QA | CA-PES-01 a 13 e CT-PES-01 a 13, com ZIPs **fictícios** no formato observado (nomes `<chave>.xml`, `_cteAtz`, `_RegPassag`) | B-PES-03, F-PES-03 |
| Q-PES-02 | QA | Paralelo de 30 dias na CS Hub: importação semanal de 3 empresas (uma NF-e grande, uma NFC-e, uma pequena), com relatório só de contagens e horas gastas | go-live |
| DV-PES-01 | devops | Variáveis da seção 8 com o teto desligado; conferir que o limite de multipart (Spring e Caddy) comporta `MAX_MB`. Ligar só com o Tony | deploy |
| LEV-PE-2 | Tony + agente (Chrome) | (a) O que o ZIP traz para uma nota **cancelada** (P-PES-04). (b) O "Solicitar Download de NF-e e NFC-e" do Portal de Atendimento: o que pede, se é assíncrono e o formato. Só leitura; o agente nunca digita senha nem resolve captcha; sem dado real no registro | — |
| B-PES-04 | backend | Fase 1b: lista de vinculadas (PES-RN-22) com o `EfiscoClient` (método novo, sem logar HTML), agendador, reserva e rota 6.8 | LEV-PE-3 (navegação da lista) |
| B-PES-05 | backend | Fase 1b: token do coletor (PES-RN-23); plano por fase com o cursor por dia (6.5, PES-RN-21); cota em blocos atômica (6.6); chaves que faltam (6.10); dias (6.11); fim e abandono (6.7); header na 6.1; `FeatureCatalog` (`state-portal-collector`) | B-PES-02 |
| EXT-PES-01 | frontend | Extensão "Taxify Coletor e-Fisco" (Manifest V3, repositório próprio `taxify-collector-extension`): o fluxo da PES-RN-26 de ponta a ponta:<br>- login pela página com o seletor do Chrome;<br>- captcha mostrado na janela pequena;<br>- navegação até as telas, filtros, consulta, divisão adaptativa, chaves que faltam, marcação e download por página, envio à 6.1 e dias à 6.11;<br>- ritmo com mínimo embutido de 2,5 s, cota em blocos, parada imediata, retomada pelo cursor;<br>- painel discreto, resumo final e "Parar".<br>Sem permissão de cookies, sem telemetria | 6.5 a 6.7, LEV-PE-3 |
| F-PES-04 | frontend | Tela "Coletar no e-Fisco": conectar e desconectar a extensão, lista de vinculadas com "Atualizar lista", histórico das execuções com `stopReason` e o aviso de que o captcha é do Fiscal | 6.5 a 6.8 |
| Q-PES-03 | QA | CA-PES-14 a 23 e CT-PES-14 a 21 com uma **página simulada** do e-Fisco (HTML fictício com displaytag, login e captcha simulados), nunca contra o e-Fisco real. Revisão estática da extensão para a PES-RN-17/24 | EXT-PES-01, B-PES-05 |
| Q-PES-04 | QA | Primeira execução real na CS Hub, assistida pelo Tony (autorizada já): 3 empresas e 1 semana, com o ritmo medido | go-live 1b |
| DV-PES-02 | devops | Publicação da extensão (P-PES-14) e variáveis da fase 1b desligadas | P-PES-14 |
| LEV-PE-3 | Tony + agente (Chrome) | Com o Fiscal logado: (a) numa **segunda** consulta na mesma sessão, a tela mostra o captcha de novo? Só se observa o que a tela exibe: nada de enviar requisição sem o captcha; (b) a navegação de "Empresas sob Responsabilidade" (`PRConsultarEmpresasPorContador`: `cd_menu`, campos, paginação); (c) os seletores da tabela displaytag, do "marcar todas" e do Download; (d) se os filtros de data aceitam hora, para o meio-dia (P-PES-18); (e) os passos do login com certificado até as janelas auxiliares, e o elemento que indica o captcha marcado; (f) **a duração da sessão do e-Fisco** sem uso e com uso moderado (o Tony está medindo). Ela define quantas rodadas menores cabem por sessão (PES-RN-27), e a medição é só observação, sem requisição feita para prolongar a sessão. O agente nunca digita senha e nunca resolve captcha | — |
| LEV-SP | PO | Ler o "SAE-NFC-e v1.0.0" (credencial, limites, layout) e levantar a NF-e 55 em SP, para especificar a fase 2 | — |

### 12.1 LEV-UF: o que se sabe das outras UFs (sem implementar)

| UF | Empresas | O que se sabe | Automatizável? | Credencial |
|---|---|---|---|---|
| PE | 179 | Telas com reCAPTCHA (LEV-PE, 03/12/2026) | **Não** pelo e-Fisco. Modo assistido | e-CPF do contador (humano no navegador) |
| SP | 40 | **NFC-e:** a SEFAZ-SP publica o SAE-NFC-e, com os webservices `NFCeListagemChaves` (chaves por CNPJ e período) e `NFCeDownloadXML` (XML com eventos, por chave), documento "SAE-NFC-e v1.0.0". A página diz que exige o **e-CNPJ do próprio contribuinte** e que há limite por IP/minuto (valor não informado). **NF-e 55:** a levantar | NFC-e: sim (webservice oficial). NF-e: a levantar | A1 da empresa (`COMPANY_A1`) |
| PB, RS, AL | 14, 10, 10 | Não levantado | A levantar | A levantar |

## 13. Fase 2: primeiro provedor automático (em especificação)

Vale quando houver um serviço sem captcha e com uso automatizado permitido (candidato: SP NFC-e). As regras abaixo ficam como desenho, e serão detalhadas na revisão da fase 2:
- **Job:** `StateOutboundScheduler` com cron em Recife (`TAXIFY_STATE_OUTBOUND_CRON`), candidatas em quantidade fixa de consultas (padrão `SefazCaptureCandidates`), `RoutineGate("state-outbound")`, plano e UF ligada.
- **Credencial:** `credentialKind()` `COMPANY_A1` (SP) ou `FIRM_ACCOUNTANT_CERT`. Sessão por escritório só quando a credencial for do escritório.
- **Duas instâncias:** reserva atômica por empresa, provedor e modelo (`CaptureLeaseRepository`, `Table.STATE_OUTBOUND` com discriminador fechado), renovada por página e liberada em `finally`.
- **Cursor:** data por empresa, provedor e modelo; `[max(cursor + 1 − lookback, hoje − backfill), hoje]`; hoje nunca fecha o cursor; janela partida conforme os limites do serviço.
- **Download:** baixa só a chave que falta; a que já existe só registra a origem; teto por rodada com `deferred`.
- **Modo de teste:** só lista, conta `listedNotInTaxify` e não avança o cursor.
- **Falhas:** `CaptureFailureClassifier.statePortal` pelo tipo, nunca pelo texto. Bloqueio do serviço → espera longa sem contorno.
- **Painel e "Sincronizar agora":** `SyncNowSource.STATE_PORTAL`, `ALREADY_RUNNING`/`WAITING`, e motivos novos em `SyncNowNotApplicableReason` (`UF_WITHOUT_PROVIDER`, `UF_DISABLED`, `ASSISTED_ONLY`, `NO_STATE_REGISTRATION`).
- O provedor `ASSISTED` continua valendo para as UFs sem serviço automatizável.

## 14. Riscos, go-live e fora do escopo

**Riscos**
- **Trabalho manual:** o modo assistido exige o Fiscal toda semana. Com páginas de 25 e o teto de 500 por consulta, uma filial com 500 NF-e por mês dá cerca de 20 downloads. Mitigação: a cobertura mostra só quem emite, e os caminhos automáticos (autXML para NF-e, P-PES-11 para NFC-e) reduzem a dependência.
- **Cobertura não é completude:** "importado até" não garante que não faltou uma página. Mitigação: o texto da tela e a matriz de completude contra o SIEG.
- **Proteção do portal (fase 1b):**
  - um uso acima do "moderado" pode bloquear o e-CPF do contador, e com ele a Fronteira e as certidões. Mitigação: limites codificados com mínimo embutido na extensão, cota diária atômica, uma execução por escritório, parada imediata e Fiscal presente;
  - a autorização é verbal até a P-PES-13. Sem evidência, só o teste na CS Hub pode ser ligado.
- **Extensão:** é um artefato novo, a manter quando a tela da SEFAZ mudar (seletores). Mitigação: `UNEXPECTED_PAGE` para e informa a versão, e a atualização vai pela loja (P-PES-14).
- **Arquitetura B rejeitada:** se um dia for reconsiderada, exige spec própria (cifra, TTL, IP, sessão dupla).
- **Arquivos ignorados:** `_cteAtz` e `_RegPassag` podem ter valor para o Fiscal (P-PES-10).

**Go-live:** Q-PES-01 aprovado, DV-PES-01 com o limite de upload conferido e aprovação do Tony. Nenhum requisito de SES, jurídico ou chamada externa.

**Go-live da fase 1b:**
- para outros escritórios ou uso permanente: P-PES-13 respondida, com a evidência registrada (referência nesta spec, documento fora do repositório);
- LEV-PE-3 feita;
- Q-PES-03 aprovado;
- extensão publicada (P-PES-14);
- Q-PES-04 assistido pelo Tony;
- aprovação do Tony para `COLLECTOR_ENABLED` e `LINKED_ENABLED`.
- **Teste em produção autorizado pelo Tony (04/12; a produção é beta), só para o escritório CS Hub:** a funcionalidade `state-portal-collector` (ou `TAXIFY_STATE_PORTAL_FIRMS`) só com a CS Hub. **O teste não espera a P-PES-13:** o Tony entrega o comprovante depois. Começa pela carga inicial retomável no modo atraso e depois passa ao modo normal. Outros escritórios só depois do paralelo de 30 dias e de nova aprovação.

**Fora do escopo:**
- automação do e-Fisco no servidor (com sessão própria ou copiada, arquitetura B). A única exceção é a leitura da lista de vinculadas, que não tem captcha (PES-RN-22);
- qualquer tratamento de captcha que não seja o Fiscal resolvendo na tela;
- login gov.br;
- notas recebidas (P-PES-12);
- outras UFs (fase 2);
- envio de NFC-e pelo PDV (outra spec, P-PES-11);
- dado de cliente no console da plataforma.

## 15. Perguntas em aberto (nenhuma bloqueia a fase 1)

### 15.1 Fase 1b

| P | Pergunta | Opções | Recomendação | Impacto |
|---|---|---|---|---|
| **P-PES-13** (bloqueia ligar a 1b para outros escritórios ou de forma permanente; o teste na CS Hub está autorizado já) | Qual é a evidência da autorização da SEFAZ-PE? | Protocolo, e-mail, ou nome do atendente e data do atendimento | O Tony fornece. A evidência deve citar consultas e downloads repetidos na sessão aberta pelo usuário e, se possível, o ritmo aceito. O documento fica guardado fora do repositório, e aqui entra só a referência (tipo, data e nº de protocolo) | Sem evidência, a 1b fica desligada. Se a resposta limitar o ritmo ou o volume, os padrões da seção 8 mudam antes de ligar |
| **P-PES-14** | Como distribuir a extensão | (a) Chrome Web Store, **não listada**; (b) instalação por política do Chrome (empresas gerenciadas); (c) modo desenvolvedor (pasta) | (a): atualização automática, revisão da loja e sem modo desenvolvedor nos computadores dos escritórios. (c) só no piloto da CS Hub | Com (c), cada atualização exige reinstalar, e o Chrome avisa a cada abertura |
| **P-PES-15** | Se a LEV-PE-3 mostrar, numa sessão nova, captcha a cada consulta, a 1b ainda vale? (Em 03/12 a mesma sessão consultou de novo sem captcha) | (a) sim: o Fiscal vê um captcha por consulta, e o resto segue automático; (b) não, só o modo assistido manual | (a): a extensão já trata o captcha quando ele aparece, e a rotina diária tem cerca de 38 consultas | Com (b), a fase 1b não é implementada |
| **P-PES-18** | Dia com mais de 500 notas (picos de 602 e 553 em 2 empresas), quando o formulário não aceita hora | (a) marcar `TOO_MANY_RESULTS` e deixar esses dias para o SIEG ou a autXML; (b) tentar o filtro por série (campo `serie`), quando a empresa usar mais de uma; (c) baixar à mão | **(a)** na fase 1b: o dia fica em aberto, com alerta no painel ("dia acima de 500 notas no e-Fisco: coberto pelo SIEG") e o SIEG como fonte. **(b) como alternativa:** se a empresa usar mais de uma série (as séries das notas que já estão no Taxify naquele dia), a extensão tenta uma consulta por série antes de marcar o dia em aberto. Cada tentativa conta como requisição | Com (a), 2 empresas podem ter alguns dias por ano sem a origem do portal; o SIEG continua cobrindo |
| **P-PES-16** | Arquitetura | (A) extensão no navegador do Fiscal; (B) sessão copiada para o servidor | **(A)** (seção 1.1a): mesmo IP, segredo que não sai do navegador, sem sessão dupla, Fiscal presente | Com (B): cifra e TTL da sessão, IP da AWS, reserva da sessão entre instâncias, e um risco maior de bloqueio e de exposição da sessão do contador |
| **P-PES-17** | A leitura da lista de vinculadas pelo backend entra no escopo da autorização? | (a) sim, é como a Fronteira, sem captcha, uma vez por dia; (b) só na extensão | (a), registrando na P-PES-13 que o Taxify já acessa o e-Fisco com o e-CPF para a Fronteira | Com (b), a extensão lê a lista no início de cada execução: mais uma requisição por sessão, sem rotina no backend |

### 15.2 Fases 1 e 2

| P | Pergunta | Opções | Recomendação | Impacto |
|---|---|---|---|---|
| ~~P-PES-03~~ | Como o download do e-Fisco funciona | **Respondida pela LEV-PE (03/12/2026):** reCAPTCHA obrigatório, até 500 registros por consulta, páginas de 25 e ZIP por página. Provedor automático inviável | — | Modo assistido |
| ~~P-PES-01~~ | Termos e ritmo do acesso automatizado ao e-Fisco | **Superada para PE:** não há automação. Volta na fase 2 para cada serviço automático | — | — |
| **P-PES-10** | O que fazer com `_cteAtz.xml` e `_RegPassag.xml` | (a) ignorar e contar; (b) gravar como eventos da NF-e (CT-e vinculado, passagem) | (a) na fase 1. Esses arquivos não mudam a situação da nota, e o formato precisa ser lido antes de gravar. (b) depois, se o Fiscal quiser usar o CT-e vinculado na conferência de frete | Com (b), mais um tipo de evento no modelo e a leitura do layout (fonte oficial do Portal da NF-e) |
| **P-PES-11** | Caminho automático para a NFC-e de saída | (a) e-mail de recebimento por escritório (o PDV manda o XML para um endereço do Taxify); (b) pasta/sincronizador local no cliente; (c) só o modo assistido | (a) numa spec própria: a maioria dos PDVs já envia o XML por e-mail ao contador. Exige recebimento de e-mail no SES (região e regra de entrada), endereço com token por escritório e descarte de anexo que não seja XML de emitente da carteira | Com (c), a NFC-e de PE fica dependente de trabalho manual semanal |
| **P-PES-04** | Nota cancelada no ZIP do e-Fisco | Depende da LEV-PE-2 (a) | Se vier o `procEventoNFe` oficial, gravar (PES-RN-11). Se não vier, a varredura de eventos de hoje continua | Sem o evento, a nota cancelada só no portal aparece autorizada até outra fonte trazer o cancelamento |
| **P-PES-12** | Aceitar o ZIP baixado como **destinatário** (entradas) | (a) não, contar `notRegistered`; (b) rotear para a destinatária como `INBOUND` | (a) na fase 1, para manter o recorte em saídas; (b) depois, porque daria entradas a empresas sem A1 | Com (b), o roteamento ganha a regra pela destinatária, e o painel, a cobertura de entradas |
| **P-PES-02** | Silenciar o lembrete de uma empresa (ex.: não vinculada ao contador no e-Fisco, ou coberta pela autXML) | (a) não, por enquanto; (b) marca "não acompanhar pelo portal" por empresa | (a) agora; (b) se o paralelo mostrar lembretes inúteis | Sem (b), algumas empresas ficam `STALE` sem ação possível |
| **P-PES-06** | Serviço do plano | (a) `FISCAL_XML_IMPORT`, como o upload; (b) serviço novo | (a) | Com (b), migrar os planos antes de ligar |
| **P-PES-07** | Portal de Atendimento (gov.br) | (a) não automatizar; no máximo, um link de ajuda; (b) automatizar | (a), depois da LEV-PE-2 (b) | Com (b), risco jurídico e técnico (conta pessoal, 2 fatores) |
| **P-PES-08** | Ordem das próximas UFs | (a) por volume (SP, PB, RS, AL); (b) por facilidade (webservice primeiro) | (b): SP NFC-e pelo SAE-NFC-e primeiro | Com (a), PB pode exigir tela com login, mais cara e frágil |

**Fontes externas consultadas:**
- SEFAZ-PE, "Download do arquivo XML das NF-e emitidas e recebidas pelo contribuinte": https://www.sefaz.pe.gov.br/Servicos/nota-fiscal-eletronica/Paginas/download.aspx
- SEFAZ-SP, SAE-NFC-e: https://portal.fazenda.sp.gov.br/servicos/nfce/Paginas/sae-nfce.aspx
