# Captura de CT-e pela SEFAZ (CTeDistribuicaoDFe)

Spec do po-taxify, 2026-11-29. Pedido do Tony. Prefixo das regras: **CTD**.

## 0. Status e decisões

| Item | Situação |
|---|---|
| Decisão do Tony (2026-11-29) | **Ligado para todos** os escritórios com certificado A1 (da empresa ou da matriz). **Só capturar e mostrar**, como o CT-e do NSU hoje: tela de CT-e (`/ct-e`, rotas `/transport-documents`) e bloco de CT-e no detalhe da NF-e. Sem apuração, sem totais, sem relatórios |
| P-CX-10 a P-CX-13 (uso fiscal do frete) | **Continuam em aberto** (spec `2026-11-27-captura-nfce-cte.md`). Nada desta spec usa o CT-e em rotina fiscal (CX-RN-40) |
| Implementação | **Pronta para implementar.** Nenhuma pergunta bloqueia o início do backend. A **D-CTD-01** (ler o texto da NT 2015.002 vigente para confirmar três pontos, seção 4) precisa estar feita **antes do merge** da B-CTD-03 |
| Variável | `TAXIFY_SEFAZ_CTE_ENABLED`, padrão **`true`** (exceção à regra "feature arriscada nasce desligada", decidida pelo Tony: só lê da SEFAZ com o certificado que o escritório já enviou e só grava CT-e da própria empresa). Desligável sem deploy |
| Go-live | Depende só de: (1) telas de CT-e do NSU (B-NSU-10, F-NSU-04/05) em produção; (2) linha na política de privacidade (P-CTD-05, recomendação pronta); (3) aprovação do Tony para o deploy na EC2 |

## 1. Problema e objetivo

Hoje o CT-e só chega ao Taxify pelo SIEG (NSU, ainda em piloto no escritório CS Hub) ou por upload. Escritório sem SIEG
ou fora do piloto não vê o frete que a empresa contratou ou de que participou, e o Fiscal entra no portal da SEFAZ ou
pede o XML à transportadora, empresa por empresa.

O Taxify já tem o certificado A1 de boa parte da carteira (a captura de NF-e pela SEFAZ usa). A SEFAZ tem um serviço
irmão para o CT-e, o **CTeDistribuicaoDFe**, no mesmo Ambiente Nacional e com o mesmo desenho (NSU por interessado,
lotes de até 50, `docZip`).

**Objetivo:** todo CT-e em que a empresa é remetente, destinatário, expedidor, recebedor ou tomador chega sozinho, de
hora em hora, sem SIEG e sem upload, e aparece na tela de CT-e e no detalhe da NF-e transportada.

**Como medir (30 dias depois do go-live):**
- empresas com certificado que passaram a ter CT-e no Taxify (meta: todas que tiveram frete no período);
- CT-e só na SEFAZ e CT-e só no SIEG, nas empresas do piloto NSU (deve tender a zero dos dois lados, exceto o CT-e
  emitido pela própria empresa, que a SEFAZ não distribui ao emitente, seção 4);
- uploads manuais de CT-e (deve cair);
- falhas `SEFAZ_CONSUMO_INDEVIDO` no canal (deve ficar perto de zero).

## 2. Usuários e cenário

| Perfil | O que faz | Frequência |
|---|---|---|
| FISCAL | Vê os CT-e das empresas da carteira dele na tela de CT-e e no detalhe da NF-e; vê no painel da captura se o canal "SEFAZ CT-e" está em dia | Diária |
| ADMIN do escritório | O mesmo para o escritório inteiro; envia o certificado A1 (já existe); dispara "Capturar agora" na aba Certificado | Eventual |
| Plataforma (CS Hub) | Vê o canal no painel da captura na visão da plataforma, **sem dado de documento** (como os outros canais: só situação e códigos) | Eventual |
| Escritório bloqueado | Rotina parada (`RoutineGate`), NSU parado onde estava; telas em somente leitura | — |
| Teste grátis | Igual à captura SEFAZ de NF-e hoje: roda se o plano do teste tem `FISCAL_XML_IMPORT` + `SEFAZ_INTEGRATION` | — |

## 3. Histórias

- Como FISCAL, quero que os CT-e em que a empresa é tomadora apareçam sozinhos, para conferir o frete contratado sem
  pedir XML à transportadora.
- Como FISCAL, quero ver no detalhe da NF-e de entrada o CT-e que a transportou, mesmo sem SIEG, para ligar frete e
  mercadoria.
- Como FISCAL, quero saber de onde veio cada CT-e (SIEG, SEFAZ, upload), para confiar que nada falta.
- Como ADMIN, quero ver no painel da captura se o canal de CT-e da SEFAZ está em dia ou com erro, e por quê, sem abrir
  empresa por empresa.
- Como Tony, quero desligar o canal por variável, sem deploy, se a SEFAZ reclamar de consumo indevido.

## 4. O que o serviço oficial faz (fontes)

| Ponto | O que a fonte diz | Fonte | Situação |
|---|---|---|---|
| Serviço | `CTeDistribuicaoDFe`, do **Ambiente Nacional do CT-e** (Receita Federal), versão **1.00**, método síncrono `cteDistDFeInteresse` | Portal CT-e, Relação de Serviços Web; NT 2015.002 | Confirmado |
| Endpoint de produção | `https://www1.cte.fazenda.gov.br/CTeDistribuicaoDFe/CTeDistribuicaoDFe.asmx` | Portal CT-e, Relação de Serviços Web | Confirmado |
| Endpoint de homologação | `https://hom1.cte.fazenda.gov.br/CTeDistribuicaoDFe/CTeDistribuicaoDFe.asmx` | Portal de Homologação do CT-e, Relação de Serviços Web (`hom.cte.fazenda.gov.br/portal/webServices.aspx`, lido em 29/11/2026); NT 2015.002 v1.05, 2.12 | **Confirmado** (D-CTD-01); configurável |
| Pedido | `distDFeInt` com `tpAmb`, `cUFAutor` (obrigatório), `CNPJ` ou `CPF` do interessado e **`distNSU/ultNSU`** (documentos a partir do NSU) ou **`consNSU/NSU`** (um NSU específico). **Não há consulta por chave** (`consChCTe`) como a `consChNFe` da NF-e | NT 2015.002; `distDFeInt_v1.00.xsd` e `tiposDistDFe_v1.00.xsd` do pacote `PL_CTeDistDFe_100` (Portal CT-e, Esquemas, "Schemas XML - Web Service Distribuição de DF-e de Interesse dos Atores do CT-e") | **Confirmado** (D-CTD-01 a): `targetNamespace="http://www.portalfiscal.inf.br/cte"`, atributo `versao` obrigatório com único valor `1.00` (`TVerDistDFe`), `ultNSU`/`NSU` de 15 dígitos (`TNSU`). O invólucro SOAP `cteDistDFeInteresse`/`cteDadosMsg` (namespace `.../cte/wsdl/CTeDistribuicaoDFe`) segue o par da NF-e: o WSDL só abre com certificado cliente (403 sem ele), conferir na primeira chamada em homologação |
| Autenticação | Certificado digital do interessado (mTLS). Empresa autentica pela **raiz do CNPJ** e pode consultar qualquer CNPJ dessa raiz: o certificado da matriz serve à filial | NT 2015.002 (resumida por Dootax e Tributos.io) | Confirmado em duas leituras secundárias; bate com o uso atual na NF-e (`CompanyCertificateService.resolve`) |
| Resposta | Até **50** documentos por resposta, cada um em `docZip` (gzip + base64) com atributos `NSU` e `schema`; `ultNSU` e `maxNSU` | NT 2015.002 | Confirmado |
| O que vem | XML do **CT-e** e **eventos** (cancelamento, carta de correção, EPEC, comprovante de entrega, insucesso na entrega, prestação em desacordo, eventos de MDF-e ligados ao CT-e). Desde a v1.04 também **CT-e OS** e **GTV-e**; desde a v1.05 (13/11/2024) o **CT-e Simplificado**. **Não há resumo** (nada como o `resNFe`) nem Ciência da Operação: o CT-e vem completo | NT 2015.002 v1.05 (histórico de alterações; tabela da seção 2; B13 `schema`); `retDistDFeInt_v1.00.xsd`; pacote de liberação CT-e 4.00 (`procCTe`, `procCTeOS`, `procCTeSimp`, `procGTVe`, `procEventoCTe`) | **Confirmado** (D-CTD-01 c): o `schema` do `docZip` identifica "o tipo do documento e sua versão" (exemplos `procCTe_v2.00.xsd`, `procEventoCTe_v2.00.xsd`); a NT não prevê resumo nem Ciência. Raízes do pacote 4.00: `cteProc` (CT-e 57), `cteSimpProc`/`CTeSimp` (CT-e Simplificado, modelo 57 com `tpCTe` 5 ou 6), `cteOSProc` (67), `GTVeProc` (64), `procEventoCTe`. Por isso a classificação é pela raiz e pelo modelo, não pelo atributo |
| Quem recebe o CT-e | Remetente (`rem`), destinatário (`dest`), expedidor (`exped`), recebedor (`receb`), tomador (`toma4`, e pelo `toma3` o papel indicado) e terceiros do `autXML`. **O emitente não recebe o próprio CT-e** | NT 2015.002 v1.05, seção 1 (grupos `emit`, `rem`, `dest`, `exped`, `receb`, `toma4`, `autXML`), seção 2 (tabela de distribuição: CT-e e CT-e Simplificado "Não" para o emitente) e 2.5 ("Documentos emitidos pela própria empresa não estarão disponíveis para consulta") | **Confirmado** (D-CTD-01 d). Pela tabela, o emitente recebe alguns eventos do próprio CT-e (carta de correção, eventos de MDF-e, prestação em desacordo); a classificação da CTD-RN-10 já os trata como evento de chave modelo 57 |
| Terceiro do `autXML` | Recebe o CT-e com as chaves de CT-e e NF-e relacionadas trocadas por 44 noves | NT 2015.002 v1.01 (resumida pelo Portal SPED Brasil) | Leitura secundária |
| Retenção | Documentos disponíveis por **até 3 meses** depois da recepção no Ambiente Nacional | NT 2015.002 | Confirmado |
| Consumo indevido | Rejeição **656 – Consumo Indevido** para pedido repetido do que já foi entregue | NT 2015.002 | Confirmado |
| Espera depois de "em dia" | Na NF-e (NT 2014.002) a regra é 1 hora sem consultar depois de 137 ou `ultNSU = maxNSU`. Para o CT-e, a NT 2015.002 tem o mesmo desenho, mas o texto da espera **não foi lido** nesta spec | NT 2015.002 v1.05, 2.5: "A empresa deverá aguardar um tempo mínimo de uma hora para efetuar uma nova solicitação de distribuição caso receba a indicação que não existem mais documentos [...] Se o NSU informado (tag:ultNSU) for igual ao maior NSU do Ambiente Nacional (tag:maxNSU), então não existem mais documentos" | **Confirmado** (D-CTD-01 b): 1 hora mínima depois de 137 ou `ultNSU = maxNSU`. CTD-RN-07 usa 65 min (configurável, nunca abaixo de 60) |
| cStat 137 e 138 | 137 = "Nenhum documento localizado"; 138 = "Documento localizado"; 656 = "Rejeição: Consumo Indevido" (tentativas sucessivas de buscar o que já foi entregue) | NT 2015.002 v1.05, 2.5, 2.11 e seção 3 (mensagens) | **Confirmado** (D-CTD-01 b); qualquer outro cStat é erro (`SEFAZ_REJECTED`) |

**D-CTD-01 fechada em 29/11/2026 (dev backend):** lidos no Portal CT-e a NT 2015.002 v1.05 (publicada em 13/11/2024,
PDF convertido para texto) e o pacote "Schemas XML - Web Service Distribuição de DF-e de Interesse dos Atores do CT-e"
(`PL_CTeDistDFe_100`), mais o pacote de liberação CT-e 4.00 para as raízes. (a), (b), (c) e (d) confirmados na tabela
acima. Único ponto não lido na fonte: o WSDL (nomes `cteDistDFeInteresse`/`cteDadosMsg` do invólucro SOAP), servido só
com certificado cliente; o método `cteDistDFeInteresse` está na NT. Conferir na primeira chamada em homologação.

**D-CTD-01 (dependência, não é pergunta ao Tony):** o PDF da NT 2015.002 no Portal CT-e não pôde ser lido como texto
nesta sessão. Antes do merge da B-CTD-03, o dev backend (ou o PO) baixa a versão vigente (v1.05 ou posterior) e o pacote
`PL_CTeDistDFe_100`, e confirma: (a) namespace e `versao` do `distDFeInt`; (b) a regra de espera depois de 137/`maxNSU`
e os textos de 137/138/656; (c) a lista de `schema` possíveis no `docZip` (sem resumo); (d) a tabela de quem recebe o
quê (emitente). Divergência em (a) ou (c) muda só o cliente; em (b), só a constante de espera; em (d), só a seção 4 e
o CT-02. Nenhuma muda regra fiscal.

## 5. O que já existe e será reaproveitado

| Peça | Onde | Uso aqui |
|---|---|---|
| Captura de NF-e pela SEFAZ | `service/SefazDistService.java`, `service/SefazDistScheduler.java`, `integration/sefaz/SefazDistClient.java`, `SefazProperties.java` | Mesmo desenho: pré-condições (CNPJ, UF, certificado, vencimento, arquivo), lotes por NSU, 137/138/656, NSU salvo depois de cada lote, `capture_runs`, `capture_stage_status`. A seleção de empresas (`SefazDistScheduler.candidates()`) é extraída para um ponto só e usada pelos dois agendadores |
| Controle de NSU da NF-e | `domain/xml/SefazDistControl.java` (`sefaz_dist_control`) | **Não é reaproveitado como linha**: o CT-e tem NSU próprio (CTD-RN-04). A tabela nova copia o formato e acrescenta a reserva |
| Certificado | `CompanyCertificateService.resolve/open` (própria ou da matriz, mesma raiz no escritório) | Igual |
| Persistência comum | `FiscalXmlIntegrationService.persistAll` (eventos por `FiscalEventParser`, que já lê `chCTe`; CT-e pelo parser completo; `DocumentAdmission.ofCte`; referências `fiscal_document_references`, NSU-RN-31) | Igual, com origem `SEFAZ_DFE` e modo `CURSOR` (`DocumentSourceKey.SEFAZ_DFE`, `RetrievalMode.CURSOR`) |
| Modelo do CT-e | `domain/fiscaldocument/Cte.java`, `CteParticipation`, `CteParty`; `fiscal_documents` (`SINGLE_TABLE`), `fiscal_document_sources`, chave única `uk_fiscal_documents_company_key` | Igual. Nenhuma coluna nova em `fiscal_documents` |
| Telas de CT-e | `GET /api/v1/transport-documents`, `/{id}`, `GET /integrations/xmls/{id}/transport-documents` (`TransportDocumentQueryService`); front `features/transport-documents/cte-list`, `cte-detail`, `features/invoices/note-transport-documents` | Mostram o CT-e da SEFAZ sem mudança. Acréscimo: `sources` (CTD-RN-15) |
| Painel da captura | `CapturePanelQueryService`, `CaptureCompanyDTO.Channels`, `CaptureStage`, `CaptureChannel`, `CaptureFailureCode`, CNC-RN-01..07 (`NOT_CONFIGURED`) | Canal novo `SEFAZ_CTE` (CTD-RN-17) |
| Bloqueio | `FirmAccessService.routineGate(...)` (`RoutineGate`) | Igual, rotina `sefaz-cte` |

## 6. Regras de negócio

| RN | Regra |
|---|---|
| **CTD-RN-01 Quem entra** | A mesma regra da captura SEFAZ de NF-e (RN-19 da spec de captura), **num método só** compartilhado pelos dois agendadores e pelo painel: empresa não excluída, de escritório liberado pelo `RoutineGate`, com certificado A1 da raiz do CNPJ no escritório, UF coberta por `SEFAZ_DIST_UFS` e plano vigente com `FISCAL_XML_IMPORT` + `SEFAZ_INTEGRATION`. **Nenhum serviço de plano novo** (decisão "ligado para todos"; P-CTD-01). Empresa inativa (`active = false`): segue a regra da NF-e de hoje |
| **CTD-RN-02 Liga e desliga** | `TAXIFY_SEFAZ_CTE_ENABLED` (padrão `true`). Com `false`: o agendador não chama a SEFAZ, o botão "Capturar agora" não captura CT-e, o NSU fica parado e o painel mostra o canal `SEFAZ_CTE` como `FORA_DO_PLANO` com o motivo `capture.reason.cte.disabled` ("Captura de CT-e pela SEFAZ desligada"). Não depende de `SEFAZ_DIST_ENABLED`: cada canal desliga sozinho |
| **CTD-RN-03 Pedido** | `distDFeInt` (namespace do CT-e, D-CTD-01) com `tpAmb` (1 produção, 2 homologação, por `TAXIFY_SEFAZ_CTE_PRODUCTION`), `cUFAutor` = código IBGE da UF da empresa (tabela do `SefazDistClient.ufCode`), `CNPJ` = CNPJ da **própria empresa** (filial consulta com o CNPJ dela, assinando com o certificado da matriz) e `distNSU/ultNSU` = NSU salvo. SOAP 1.2, mTLS, **HTTP/1.1 obrigatório** (como na NF-e), timeout `TAXIFY_SEFAZ_CTE_TIMEOUT_SECONDS`. Documentos em `docZip`, gzip + base64, lidos em memória. `consNSU` **não** é usado nesta fase |
| **CTD-RN-04 NSU por empresa, separado** | Uma linha por empresa em `sefaz_cte_dist_control` (seção 9), independente de `sefaz_dist_control`. NSU inicial `000000000000000` (a SEFAZ entrega tudo o que ainda guarda: até 3 meses, seção 4). O NSU tem 15 dígitos, é comparado como número (`SefazDistService.isAhead`) e **nunca volta**. Salvo **depois de gravar cada lote**, na mesma transação do lote (CTD-RN-11) |
| **CTD-RN-05 Lotes por rodada** | Até `TAXIFY_SEFAZ_CTE_MAX_BATCHES` (padrão 20) lotes de até 50 documentos por empresa por rodada, com pausa de `TAXIFY_SEFAZ_CTE_PAUSE_MILLIS` (padrão 2000) entre lotes. Empresa que não terminou continua na rodada seguinte, do NSU salvo, sem espera |
| **CTD-RN-06 cStat 138** | Documentos processados (CTD-RN-09 e 10). `ultNSU` e `maxNSU` da resposta salvos. Se `ultNSU = maxNSU`, a empresa está em dia (CTD-RN-07) |
| **CTD-RN-07 Em dia: espera** | Com cStat 137, ou 138 com `ultNSU = maxNSU`: `next_query_at = agora + TAXIFY_SEFAZ_CTE_WAIT_MINUTES` (padrão **65**, o mesmo da NF-e; ajustável pela D-CTD-01 (b), nunca abaixo de 60). Enquanto `next_query_at` estiver no futuro, nem o agendador nem o botão chamam a SEFAZ para o CT-e da empresa |
| **CTD-RN-08 cStat 656 (consumo indevido)** | Para na hora, `next_query_at = agora + 65 min`, etapa com aviso `SEFAZ_CONSUMO_INDEVIDO` (como na NF-e). Se a resposta traz `ultNSU` **maior** que o salvo, o NSU avança até ele e o contador `nsuJumped` da rodada vira 1 (o painel mostra "NSU ajustado pela SEFAZ: CT-e anteriores a ele não vêm por este canal"). Nunca volta. **Nenhum texto de `xMotivo` é gravado** |
| **CTD-RN-09 Outro cStat ou falha** | Outro cStat: etapa `FAILURE` com `SEFAZ_REJECTED` e `provider_status` = cStat (só dígitos, até 4). `IOException`: `SEFAZ_CONNECTION` ou `SEFAZ_TIMEOUT` (`CaptureFailureClassifier.sefazIo`). Certificado recusado no TLS: `CERT_INVALID`. Pré-condições (sem CNPJ, sem UF, sem certificado, vencido, arquivo ausente, ilegível): os mesmos códigos da NF-e, **sem chamar a SEFAZ**. Em toda falha o NSU não muda e a próxima rodada tenta de novo (sem espera, exceto a 656) |
| **CTD-RN-10 O que é gravado de cada documento** | Cada `docZip` é classificado **pelo conteúdo** (raiz do XML), não pelo atributo `schema`: (a) **CT-e modelo 57 completo** (`cteProc`/`procCTe`, D-CTD-01): vai para a persistência comum como CT-e, com origem `SEFAZ_DFE`/`CURSOR`. (b) **Evento** (`procEventoCTe`): vai para a persistência comum de eventos **só se o modelo da chave do evento (posições 21 e 22 da `chCTe`) for 57**; outro modelo é descartado. (c) **CT-e OS (67), GTV-e (64), CT-e Simplificado** e qualquer raiz desconhecida: descartados em memória, contador `unsupported` (como `UNSUPPORTED_TYPE` do NSU-RN-33). (d) CT-e em que a empresa **não está** em nenhum dos grupos `emit`, `rem`, `exped`, `receb`, `dest`, `toma` (por exemplo, só no `autXML`): descartado em memória, contador `notParticipant` (não é erro; P-CTD-02). (e) XML que não abre ou CT-e que quebra invariante: contador `parseErrors`, log só com a classe da exceção (NSU-RN-36). Em todos os descartes: nada em disco, nada em tabela, nada em log além de contadores |
| **CTD-RN-11 Um lote, uma transação, sem chamada dentro** | A chamada à SEFAZ acontece **fora** de transação. Depois, numa transação curta: grava os documentos do lote, grava o NSU novo com `UPDATE ... WHERE company_id = :c AND ult_nsu = :lido AND lease_owner = :eu`. Zero linhas afetadas (outra instância avançou, ou a reserva expirou) = rollback do lote inteiro, rodada da empresa encerrada sem erro (contador `lostLease`); os documentos voltam na próxima leitura e caem como conhecidos |
| **CTD-RN-12 Mesma chave, um documento, várias origens** | A chave única `(company_id, access_key)` e a persistência comum garantem **uma** linha de CT-e por empresa. CT-e que já existe (veio do SIEG, NSU ou upload) só ganha a origem `SEFAZ_DFE`/`CURSOR` em `fiscal_document_sources` (`recordSeen`, upsert atômico); o XML, os campos e o papel **não mudam** (o primeiro gravado vale; o XML autorizado é o mesmo). O inverso também: CT-e da SEFAZ que depois vem pelo SIEG ganha a origem `SIEG`. Corrida entre o SIEG e a SEFAZ na mesma chave ao mesmo tempo (duas instâncias): a violação da chave única derruba só aquele lote da SEFAZ (rollback, NSU não avança, CTD-RN-11) e a próxima rodada acha o documento como conhecido. **Nenhuma soma lê `fiscal_document_sources`** (NSU-RN-30 b) |
| **CTD-RN-13 Mesma chave em duas empresas do escritório** | Não é duplicidade: CT-e em que E1 é remetente e E2 é tomadora vira uma linha em E1 e outra em E2, cada uma com os próprios papéis (como hoje no NSU e no upload). Cada empresa lê o próprio NSU com o próprio CNPJ |
| **CTD-RN-14 NF-e transportadas** | Cada `infDoc/infNFe/chave` vira referência (NSU-RN-31), ligada à NF-e da **mesma empresa**. Chave formada só por noves (a máscara do `autXML`, seção 4) ou com tamanho diferente de 44 dígitos é ignorada, sem erro |
| **CTD-RN-15 Origem visível** | O resumo e o detalhe do CT-e ganham `sources`: lista das origens do documento (`SIEG`, `SEFAZ_DFE`, `UPLOAD`), cada uma com `mode` e `firstSeenAt` (Recife, ISO com `-03:00`), ordem `firstSeenAt` crescente. Lida em **uma** consulta por página (`where document_id in (:ids)`), nunca por linha. Rótulos do front: "SIEG", "SEFAZ", "Upload" |
| **CTD-RN-16 Cadência** | Cron `TAXIFY_SEFAZ_CTE_CRON`, padrão `0 45 * * * *` (de hora em hora aos 45 min, Recife, longe da NF-e às :15 e das pendências). Uma rodada atende as empresas de CTD-RN-01 com `next_query_at` vencido ou nulo, **na ordem de `next_query_at` mais antigo primeiro, nulos primeiro**, até `TAXIFY_SEFAZ_CTE_TICK_BUDGET_MINUTES` (padrão 50) minutos; o que sobrar fica para a próxima, sem perder a vez (a ordem garante). Rodada em thread virtual, sem segurar a thread do agendador. Rodada anterior ainda rodando na mesma instância: pulada |
| **CTD-RN-17 Duas instâncias** | Reserva por empresa em `sefaz_cte_dist_control`: `UPDATE ... SET lease_owner = :eu, lease_until = agora + TAXIFY_SEFAZ_CTE_LEASE_MINUTES WHERE company_id = :c AND (lease_until IS NULL OR lease_until < agora) AND (next_query_at IS NULL OR next_query_at <= agora)`. Só quem afetou 1 linha chama a SEFAZ. A linha da empresa é criada antes com `INSERT ... ON DUPLICATE KEY` sem mudar nada que já existe. Ao terminar, a reserva é liberada (`lease_until = NULL`) junto com o resultado. Instantes (`lease_until`, `next_query_at`, `last_run_at`) gravados em UTC (política H2 da remodelagem); exibidos em Recife |
| **CTD-RN-18 "Capturar agora"** | O `POST /companies/{id}/sefaz/capturar` existente (ADMIN) passa a capturar também o CT-e, **depois** da NF-e, na mesma requisição, com a mesma reserva e respeitando o `next_query_at` do CT-e, limitado a `TAXIFY_SEFAZ_CTE_MANUAL_MAX_BATCHES` (padrão 5) lotes. Sem reserva (o agendador está com a empresa): o passo do CT-e é pulado, sem erro. Canal desligado (CTD-RN-02) ou empresa fora de CTD-RN-01: pulado. A resposta ganha o bloco `cte` (seção 7) |
| **CTD-RN-19 Escritório bloqueado** | `RoutineGate` com rotina `sefaz-cte`: nada é pedido, NSU e espera ficam como estão, telas em leitura. Ao desbloquear, continua do NSU salvo. Bloqueio maior que 3 meses: o que passou da retenção (seção 4) não vem mais por este canal; o painel não inventa lacuna (P-CTD-06). O botão "Capturar agora" já é recusado para escritório bloqueado pela regra de hoje |
| **CTD-RN-20 Histórico e etapa** | Cada rodada de uma empresa grava (a) uma linha em `capture_runs` com serviço `SEFAZ_CTE_DIST`, status `OK` (algum documento ou evento novo ou conhecido), `SEM_MOVIMENTO` ou `ERRO`, `newDocuments` e **`detail` nulo** (nada de texto de provedor); (b) o resultado na etapa `SEFAZ_CTE_DIST` de `capture_stage_status` (CP-RN-10/11, transação própria, nunca derruba a captura). Falha ao gravar só gera log |
| **CTD-RN-21 Canal no painel** | Canal novo `SEFAZ_CTE` em `channels` (aditivo), com o mesmo `Direct` e as mesmas situações da CP-RN-07 e das CNC-RN-01..07: `BLOQUEADA`, `FORA_DO_PLANO` (inclusive desligado, CTD-RN-02, e UF fora), `NOT_CONFIGURED` (sem certificado da empresa nem da matriz), `COM_ERRO` (etapa `SEFAZ_CTE_DIST` com falha aberta; certificado vencido), `NUNCA_TENTADA`, `ATRASADA` (`last_run_at` mais antigo que `TAXIFY_CAPTURE_PANEL_DIRECT_FRESH_HOURS`, hoje **3 h**), `EM_DIA`. **Entra na situação geral da empresa** como os outros canais (P-CTD-03). `summary.missingCertificate` ganha `sefazCte` (aditivo); `companies` continua contando a empresa uma vez. Nunca mostra `last_detail` |
| **CTD-RN-22 Nada fiscal** | O CT-e da SEFAZ não entra em apuração, auditoria, regra por produto, pendência fiscal, total da lista de notas ou relatório (CX-RN-40). Não gera pendência nova. P-CX-10 a 13 seguem em aberto |
| **CTD-RN-23 Isolamento** | A rodada de uma empresa só grava nela. As rotas de leitura seguem a carteira (FISCAL só a carteira, ADMIN o escritório); empresa ou documento de outro escritório ou fora da carteira = 404, nunca 403 |
| **CTD-RN-24 Sigilo e logs** | Log só com `companyId`, contadores, cStat (dígitos) e duração. **Nunca** CNPJ, chave de acesso, nome, valor, `xMotivo`, corpo da resposta ou mensagem de exceção de parser. Nenhum dado vai a serviço externo além da própria SEFAZ, que é a dona do dado |

## 7. Contrato da API

Formato de erro único `{timestamp, status, code, message, details}`. **Nenhuma rota nova**; só campos aditivos.

| Rota | Quem | Mudança |
|---|---|---|
| `GET /api/v1/transport-documents` (existente) | `INVOICES_VIEW`, carteira | Resumo ganha `sources: [{source, mode, firstSeenAt}]` (CTD-RN-15). Filtro novo opcional `source` (um de `SIEG`, `SEFAZ_DFE`, `UPLOAD`; `exists` em `fiscal_document_sources`, nunca `join`); valor inválido = 400 `error.transport.filter.invalid` com `invalidField: "source"` (code existente). Ordenação e paginação como hoje (`issueDate,desc`, desempate `number`, `id`; `size` até 200) |
| `GET /api/v1/transport-documents/{id}` (existente) | `INVOICES_VIEW`, carteira | Detalhe ganha `sources` (mesma forma). 404 `error.transport.document.not.found` como hoje |
| `GET /api/v1/integrations/xmls/{id}/transport-documents` (existente) | `INVOICES_VIEW` | Cada resumo ganha `sources`. Nada mais muda |
| `GET /api/v1/capture-panel/companies` e `/companies/{id}` (existentes) | como hoje | `channels.SEFAZ_CTE` (`Direct`: `status`, `reason`, `lastRunAt`, `lastStatus`, `nextQueryAt`, `certificate`, `failureCode`, `failureMessage`); `stages` inclui `SEFAZ_CTE_DIST`; `summary.missingCertificate.sefazCte`; filtro `canal=SEFAZ_CTE` aceito onde o filtro por canal já existe. No detalhe, `lastDocuments.cte` = `{SIEG, SEFAZ_DFE, UPLOAD}` (última criação de CT-e por origem, só da empresa) |
| `GET /api/v1/companies/{id}/certificado` (existente) | `COMPANIES_VIEW` | Bloco novo `cte`: `{enabled, lastRunAt, lastStatus, lastNewDocuments, lastEvents, nextQueryAt, failureCode, failureMessage}` (`failureMessage` do i18n, nunca texto da SEFAZ) |
| `POST /api/v1/companies/{id}/sefaz/capturar` (existente) | ADMIN | Captura também o CT-e (CTD-RN-18). Resposta = a do GET acima, com o bloco `cte`. Erros como hoje (`error.sefaz.not.in.plan`) |

**Codes e textos novos (pt):**

| Chave | Texto |
|---|---|
| `capture.reason.cte.disabled` | Captura de CT-e pela SEFAZ desligada |
| `capture.stage.SEFAZ_CTE_DIST` | SEFAZ (CT-e) |
| `capture.channel.SEFAZ_CTE` | SEFAZ CT-e |
| `capture.warning.nsu.jumped.cte` | NSU ajustado pela SEFAZ: CT-e anteriores a ele não vêm por este canal (use o SIEG ou o upload) |

Os códigos de falha são os já existentes (`CERT_*`, `COMPANY_WITHOUT_*`, `SEFAZ_*`, `INTERNAL_ERROR`). Nenhum
`CaptureFailureCode` novo.

## 8. Variáveis de ambiente

| Variável | Padrão | Quem liga | Para quê |
|---|---|---|---|
| `TAXIFY_SEFAZ_CTE_ENABLED` | `true` (decisão do Tony) | Tony desliga, sem deploy | Liga o canal (CTD-RN-02) |
| `TAXIFY_SEFAZ_CTE_CRON` | `0 45 * * * *` | — | CTD-RN-16 |
| `TAXIFY_SEFAZ_CTE_PRODUCTION` | `true` | — | `tpAmb` e endpoint |
| `TAXIFY_SEFAZ_CTE_URL` / `TAXIFY_SEFAZ_CTE_HOMOLOGATION_URL` | seção 4 | — | Endpoints |
| `TAXIFY_SEFAZ_CTE_MAX_BATCHES` | `20` | — | CTD-RN-05 |
| `TAXIFY_SEFAZ_CTE_MANUAL_MAX_BATCHES` | `5` | — | CTD-RN-18 |
| `TAXIFY_SEFAZ_CTE_PAUSE_MILLIS` | `2000` | — | CTD-RN-05 |
| `TAXIFY_SEFAZ_CTE_WAIT_MINUTES` | `65` (mínimo aceito 60) | — | CTD-RN-07/08 |
| `TAXIFY_SEFAZ_CTE_TICK_BUDGET_MINUTES` | `50` | — | CTD-RN-16 |
| `TAXIFY_SEFAZ_CTE_LEASE_MINUTES` | `30` | — | CTD-RN-17 (maior que a rodada mais longa de uma empresa: 20 lotes × (90 s + 2 s)) |
| `TAXIFY_SEFAZ_CTE_TIMEOUT_SECONDS` | `90` | — | CTD-RN-03 |

Todas em `application.yaml` (seção `taxify.sefaz-cte`) e listadas no `docker-compose.aws.yml` (env inline da EC2).

## 9. Modelo de dados

**Migration nova** (Java, `src/main/java/db/migration/`), número = a próxima livre no merge (hoje seria `V91_14`;
conferir contra as reservas de F1a e NCM): `V91_14__SefazCteDistControl`.

`sefaz_cte_dist_control`:

| Coluna | Tipo | Nota |
|---|---|---|
| `id` | `varchar(36)` PK | UUID |
| `company_id` | `varchar(36)` not null, FK `companies` | **único** (`uk_sefaz_cte_dist_control_company`) |
| `ult_nsu` | `varchar(15)` not null, padrão `000000000000000` | CTD-RN-04 |
| `max_nsu` | `varchar(15)` | |
| `next_query_at` | `datetime(6)` | UTC |
| `lease_owner` | `varchar(60)` | instância + rodada |
| `lease_until` | `datetime(6)` | UTC |
| `last_run_at` | `datetime(6)` | UTC |
| `last_status` | `varchar(20)` | `OK`, `SEM_MOVIMENTO`, `ERRO` |
| `last_new_documents`, `last_known_documents`, `last_events`, `last_unsupported`, `last_not_participant`, `last_parse_errors` | `int` | contadores da última rodada; nenhum texto |
| `last_nsu_jumped` | `boolean` | CTD-RN-08 |
| campos de auditoria (`AbstractAuditingEntity`) e `deleted` | | padrão |

Índice `idx_sefaz_cte_dist_next (next_query_at, lease_until)` para a ordem da CTD-RN-16. Tabela pequena (uma linha
por empresa: até 5.000). **Sem coluna `last_detail`** (diferente da NF-e, CTD-RN-24).

**Tabelas grandes:** nenhuma coluna nova. `fiscal_documents` recebe CT-e pelo caminho existente; `fiscal_document_sources`
recebe uma linha por CT-e vindo da SEFAZ. Volume estimado: frete é bem menos que NF-e (a decisão sobre o volume real fica
para os contadores do primeiro mês). A leitura de `sources` por página usa o índice existente por `document_id`
(conferir na B-CTD-05; criar só se não houver).

`capture_runs.service` e `capture_stage_status.stage` são `varchar`: os valores novos `SEFAZ_CTE_DIST` não pedem
migration (conferir o tamanho da coluna na B-CTD-01).

## 10. Logs

| Evento | Nível | Conteúdo |
|---|---|---|
| Início da rodada | INFO | número de empresas elegíveis, orçamento |
| Fim de empresa | INFO | `companyId`, status, novos, conhecidos, eventos, `unsupported`, `notParticipant`, `parseErrors`, `nsuJumped`, cStat, duração |
| Reserva perdida / lote revertido | INFO | `companyId`, motivo (`LEASE_LOST`, `UNIQUE_CONFLICT`) |
| Falha | WARN | `companyId`, código seguro, cStat; exceção só pela classe |
| Fim da rodada | INFO | atendidas, puladas por espera, sobras por orçamento |

Proibido em log: CNPJ, CPF, chave, nome, valor, `xMotivo`, corpo SOAP, mensagem de exceção de parser.

## 11. Critérios de aceite

| CA | Dado / Quando / Então | RN |
|---|---|---|
| CA-CTD-01 | Dado E1 (11.222.333/0001-81) com A1 próprio, plano com SEFAZ, canal ligado, quando o agendador roda, então a SEFAZ do CT-e é chamada com o CNPJ de E1 e `ultNSU` salvo | 01, 03 |
| CA-CTD-02 | Dado a filial E2 (11.222.333/0002-62) sem certificado e a matriz E1 com A1 no mesmo escritório, quando o agendador roda, então E2 é consultada com o CNPJ **dela** e o certificado da matriz | 01, 03 |
| CA-CTD-03 | Dado `TAXIFY_SEFAZ_CTE_ENABLED=false`, quando o agendador e o botão rodam, então a SEFAZ do CT-e não é chamada, o NSU não muda e o painel mostra `FORA_DO_PLANO` com "Captura de CT-e pela SEFAZ desligada"; a captura de NF-e segue igual | 02 |
| CA-CTD-04 | Dado um lote 138 com 3 CT-e de E1 tomadora e 2 eventos, quando grava, então 3 `Cte` novos com papéis, 2 eventos, origem `SEFAZ_DFE`/`CURSOR`, NSU salvo na mesma transação | 06, 10, 11 |
| CA-CTD-05 | Dado um CT-e de chave K1 já gravado em E1 pelo SIEG, quando a SEFAZ entrega K1, então continua **uma** linha, os campos não mudam e `sources` traz `SIEG` e `SEFAZ_DFE` | 12, 15 |
| CA-CTD-06 | Dado 137, ou 138 com `ultNSU = maxNSU`, então `next_query_at` = agora + 65 min e nenhuma chamada antes disso, nem pelo botão | 07, 18 |
| CA-CTD-07 | Dado 656 com `ultNSU` maior que o salvo, então o NSU avança, espera de 65 min, aviso `SEFAZ_CONSUMO_INDEVIDO`, `last_nsu_jumped = true` e nenhum texto da SEFAZ gravado | 08, 24 |
| CA-CTD-08 | Dado um lote com um CT-e OS (67), um evento de chave modelo 67 e um CT-e em que E1 só está no `autXML`, então nada disso é gravado; `unsupported = 2`, `notParticipant = 1`; o NSU avança | 10 |
| CA-CTD-09 | Dado duas instâncias no mesmo minuto, então só uma reserva E1 e chama a SEFAZ | 17 |
| CA-CTD-10 | Dado o escritório bloqueado, então nenhuma chamada, NSU parado, painel `BLOQUEADA` | 19 |
| CA-CTD-11 | Dado um CT-e da SEFAZ de E1, então ele aparece em `GET /transport-documents` de E1 e no bloco de CT-e da NF-e transportada de E1; um FISCAL sem E1 na carteira recebe 404 | 14, 15, 23 |
| CA-CTD-12 | Dado CT-e gravados pela SEFAZ, então nenhum total, apuração ou relatório muda | 22 |
| CA-CTD-13 | Dado E3 sem certificado da empresa nem da matriz, então `channels.SEFAZ_CTE = NOT_CONFIGURED` e `summary.missingCertificate.sefazCte` conta E3 | 21 |
| CA-CTD-14 | Dado qualquer rodada, então os logs e `capture_runs.detail` não têm CNPJ, chave, nome, valor nem `xMotivo` | 20, 24 |

## 12. Casos de teste

Dados fictícios. E1 = 11.222.333/0001-81 (matriz, PE), E2 = 11.222.333/0002-62 (filial), E3 = empresa de outro
escritório. K1, K2… = chaves fictícias de 44 dígitos com modelo 57 nas posições 21-22; K67 com modelo 67. Horários de Recife.

| CT | Cenário | Esperado | RN |
|---|---|---|---|
| CT-01 | E1 `ult_nsu = 000000000000000`; SEFAZ 138, 50 docs, `ultNSU = 50`, `maxNSU = 120`; depois 138, 50 docs, `ultNSU = 100`; depois 138, 20 docs, `ultNSU = 120 = maxNSU` | 3 lotes, 120 docs processados, `ult_nsu = 000000000000120`, `next_query_at` = fim + 65 min | 04, 05, 06, 07 |
| CT-02 | `MAX_BATCHES = 20`, `maxNSU = 1500`, 50 por lote | Rodada para em `ult_nsu = 1000` (20 × 50), sem espera; próxima rodada (1 h depois) lê de 1000 a 1500 (10 lotes) e entra em espera | 05, 16 |
| CT-03 | Rodada às 10:45:00 termina em dia às 10:46:10 | `next_query_at = 11:51:10`; a rodada das 11:45 pula E1; a das 12:45 atende | 07, 16 |
| CT-04 | 656 com `ultNSU = 300`, salvo 100 | `ult_nsu = 300`, `nsuJumped = true`, espera 65 min, etapa SUCCESS com aviso | 08 |
| CT-05 | 656 com `ultNSU = 50`, salvo 100 | `ult_nsu = 100` (nunca volta), espera 65 min | 04, 08 |
| CT-06 | cStat 215 (fictício para "outro") | Etapa FAILURE `SEFAZ_REJECTED`, `provider_status = 215`, NSU igual, sem espera | 09 |
| CT-07 | Certificado da matriz vencido em 28/11/2026, rodada em 29/11/2026 | `CERT_EXPIRED`, SEFAZ não chamada, E1 e E2 com erro | 09 |
| CT-08 | Lote: K1 (E1 tomadora, `toma4`), K2 (E1 remetente e tomadora pelo `toma3`), evento de cancelamento de K1 | 2 `Cte`; K2 com `cte_is_sender = cte_is_taker = true`, papel principal `TAKER`; K1 `CANCELED` pelo evento | 10 |
| CT-09 | Lote: K67 (CT-e OS), evento de chave K67, GTV-e, CT-e Simplificado, CT-e com E1 só no `autXML` | Nada gravado; `unsupported = 4`, `notParticipant = 1`; NSU avança; nenhum arquivo no storage | 10 |
| CT-10 | CT-e K3 com `infNFe/chave` = NF-e de E1 já gravada + uma chave de 44 noves | 1 referência ligada à NF-e de E1; a dos noves ignorada | 14 |
| CT-11 | K1 já em E1 pelo SIEG (NSU) em 20/11; SEFAZ entrega K1 em 29/11 | 1 linha; `sources` = [SIEG/NSU 20/11, SEFAZ_DFE/CURSOR 29/11]; `total_amount` igual | 12, 15 |
| CT-12 | K4 com E1 remetente e E2 tomadora; cada uma lê o próprio NSU | 1 linha em E1 (papel `SENDER`) e 1 em E2 (`TAKER`); nenhuma duplicidade | 13 |
| CT-13 | Duas instâncias disparam às 10:45:00 | Uma afeta 1 linha na reserva e chama; a outra afeta 0 e pula E1 | 17 |
| CT-14 | Instância A reserva E1 às 10:45 e trava 31 min (lease 30, vence 11:15); B reserva às 11:16 e grava o lote; A tenta gravar com `ult_nsu` lido antigo | `UPDATE` de A afeta 0 linhas, rollback do lote de A, `lostLease = 1`; nenhum CT-e duplicado | 11, 17 |
| CT-15 | SIEG e SEFAZ gravam K5 em E1 ao mesmo tempo em instâncias diferentes | Um grava; o lote da SEFAZ que perdeu faz rollback e o NSU não anda; na rodada seguinte K5 vira "conhecido" e ganha a origem | 11, 12 |
| CT-16 | Escritório bloqueado de 01/11 a 20/11 | Nenhuma chamada no período; em 20/11 às 10:45 continua do NSU salvo | 19 |
| CT-17 | FISCAL com só E2 na carteira abre `GET /transport-documents/{id de K1 em E1}`; usuário de outro escritório abre o mesmo id | 404 nos dois | 23 |
| CT-18 | `source=SEFAZ_DFE` na lista de E1 com K1 (SIEG+SEFAZ) e K6 (só upload) | Só K1; total da página 1; `source=XYZ` = 400 `error.transport.filter.invalid`, `invalidField = "source"` | 15 |
| CT-19 | Página de 50 CT-e | `sources` carregado em 1 consulta (contar queries no teste) | 15 |
| CT-20 | Virada de mês: CT-e emitido 31/10 23:50 (-03:00) chega pela SEFAZ em 01/11 00:30 | `issue_date` em 31/10; aparece no filtro de outubro | 10 |
| CT-21 | Rodada com 600 empresas e orçamento de 50 min esgotado na 480ª | As 120 restantes ficam para a rodada seguinte e vão primeiro (`next_query_at` mais antigo) | 16 |
| CT-22 | Apuração e totais de E1 antes e depois de gravar 10 CT-e (vTPrest somando R$ 12.345,67) | Números idênticos | 22 |
| CT-23 | Botão "Capturar agora" com E1 em espera do CT-e até 11:51 | NF-e roda como hoje; CT-e pulado; resposta com `cte.nextQueryAt = 11:51` | 18 |
| CT-24 | Conferência de log e `capture_runs` em CT-01 a CT-15 | Nenhum CNPJ (regex de 14 dígitos), chave (44 dígitos) ou `xMotivo` | 20, 24 |

## 13. Tarefas por agente

O contrato está fechado nesta spec; front e back podem rodar em paralelo depois da B-CTD-01 (máximo 2 agentes
simultâneos).

| Tarefa | Agente | O quê | Tamanho | Depende |
|---|---|---|---|---|
| B-CTD-01 | backend | Migration `sefaz_cte_dist_control`, entidade, repositório com reserva atômica, `INSERT ... ON DUPLICATE KEY` e avanço condicional do NSU (CTD-RN-04, 11, 17); propriedades `taxify.sefaz-cte` | P | — |
| B-CTD-02 | backend | `SefazCteDistClient`: envelope `cteDistDFeInteresse`, parse no namespace do CT-e, gunzip em memória, HTTP/1.1, endpoints configuráveis. Teste com XML fictício. Fecha a D-CTD-01 (a), (c) | M | B-CTD-01 |
| B-CTD-03 | backend | `SefazCteDistService`: pré-condições extraídas do `SefazDistService` para um componente comum (**sem mudar o comportamento da NF-e**), lotes, 137/138/656, classificação e descartes (CTD-RN-10), persistência pela via comum com `SEFAZ_DFE`/`CURSOR`, rollback por reserva perdida ou chave única, referências com noves ignoradas, `capture_runs` e etapa `SEFAZ_CTE_DIST`. Fecha a D-CTD-01 (b), (d) | G | B-CTD-02 |
| B-CTD-04 | backend | `SefazCteDistScheduler`: seleção única de empresas (extraída de `SefazDistScheduler.candidates()`), `RoutineGate("sefaz-cte")`, ordem e orçamento, thread virtual; "Capturar agora" com o passo do CT-e e o bloco `cte` no `CompanyCertificateDTO` | M | B-CTD-03 |
| B-CTD-05 | backend | Painel: `CaptureChannel.SEFAZ_CTE`, `CaptureStage.SEFAZ_CTE_DIST`, `channels.SEFAZ_CTE`, `missingCertificate.sefazCte`, `lastDocuments.cte`, filtro de canal; `sources` no resumo e no detalhe do CT-e e filtro `source` (uma consulta por página); i18n pt/en | M | B-CTD-01 (contrato); merge depois da B-CTD-03 |
| F-CTD-01 | frontend | Painel da captura: coluna/selo "SEFAZ CT-e" com as situações existentes (cinza para `NOT_CONFIGURED`), bloco no detalhe, filtro de canal | P | contrato (seção 7) |
| F-CTD-02 | frontend | Aba Certificado da empresa: bloco "CT-e pela SEFAZ" (última consulta, situação, novos, próxima consulta) | P | contrato |
| F-CTD-03 | frontend | Tela de CT-e e bloco no detalhe da NF-e: selos de origem ("SIEG", "SEFAZ", "Upload") e filtro "Origem" na lista | P | contrato |
| F-CTD-04 | frontend | Menu: CT-e visível sem depender do NSU (P-CTD-04), separando a constante `nfceCteMenu` em NFC-e e CT-e | P | P-CTD-04 |
| Q-CTD-01 | QA | CT-01 a CT-15 e CT-20 a CT-24 automatizados (SEFAZ simulada) | M | B-CTD-04 |
| Q-CTD-02 | QA | CT-16 a CT-19 (bloqueio, carteira, filtro, N+1) e CA-CTD-11/13 nas telas | P | B-CTD-05, F-CTD-01..03 |
| Q-CTD-03 | QA | Depois do deploy aprovado: acompanhar 24 h no painel (canal `SEFAZ_CTE`, avisos 656) e conferir 10 CT-e da SEFAZ contra o portal, com o Fiscal | P | go-live |

## 14. Riscos, pré-requisitos e fora do escopo

**Riscos**
- **Consumo indevido** por empresa: mitigado pela espera de 65 min, pela reserva entre instâncias e pela variável de
  desligar. Se aparecer em volume, o Tony desliga e o PO revisa a cadência.
- **Captura de NF-e pela SEFAZ não tem reserva entre instâncias** (só o `AtomicBoolean` em memória do
  `SefazDistScheduler`): com duas instâncias, pode chamar duas vezes e levar 656. Fora deste escopo; registrado para uma
  correção própria (recomendo usar o mesmo padrão da CTD-RN-17).
- **Rodada longa em carteira grande:** 5.000 empresas × ~1 s por chamada passa de 1 h; o orçamento e a ordem por
  `next_query_at` evitam fome, mas a empresa pode ficar `ATRASADA` (3 h) no painel. Acompanhar no Q-CTD-03.
- **O emitente não recebe o próprio CT-e:** empresa transportadora não vê os CT-e que emitiu por este canal (só SIEG ou
  upload). O painel e a ajuda devem dizer isso para não parecer falha.
- **Primeira carga:** até 3 meses de CT-e por empresa na primeira semana; volume de armazenamento a medir.

**Pré-requisitos de go-live**
- Telas de CT-e do NSU em produção (B-NSU-10, F-NSU-04/05).
- D-CTD-01 fechada antes do merge da B-CTD-03.
- Linha na política de privacidade (P-CTD-05).
- Aprovação do Tony para o deploy na EC2; backup conferido (rotina de deploy de sempre).

**Fora do escopo**
- Apuração, totais, relatórios, crédito de ICMS do frete e qualquer uso fiscal do CT-e (P-CX-10 a 13).
- `consNSU` para buscar NSU específico, recuperação de lacuna, confronto "só no SIEG / só na SEFAZ" para CT-e.
- CT-e OS, GTV-e, CT-e Simplificado e MDF-e.
- Manifestação/evento do tomador (prestação em desacordo etc.).
- Reserva entre instâncias da captura de NF-e (risco acima).

## 15. Perguntas em aberto

Nenhuma bloqueia o início. Todas têm recomendação aplicada no texto; se a resposta for outra, o impacto está na coluna.

| P | Pergunta | Opções | Recomendação | Impacto se diferente | Bloqueia? |
|---|---|---|---|---|---|
| P-CTD-01 | Serviço do plano | (a) o mesmo da NF-e pela SEFAZ (`SEFAZ_INTEGRATION`); (b) serviço novo `SEFAZ_CTE_INTEGRATION`; (c) qualquer escritório com certificado, ignorando o plano | **(a)**: "ligado para todos" sem criar item de plano; um ponto só de direito | (b) migration de plano + catálogo; (c) muda CTD-RN-01 e o painel | Não |
| P-CTD-02 | CT-e em que a empresa só está no `autXML` | (a) descartar; (b) gravar como `THIRD_PARTY` | **(a)**: a regra atual (I-15, `COMPANY_NOT_IN_DOCUMENT`) não aceita CT-e novo sem papel, e as chaves vêm mascaradas | (b) muda a invariante I-15 e as telas | Não |
| P-CTD-03 | O canal entra na situação geral da empresa? | (a) sim; (b) só informativo no primeiro mês | **(a)**: falha real tem que aparecer; sem certificado já é `NOT_CONFIGURED` e não pesa | (b) uma linha em `company()` com a exceção | Não |
| P-CTD-04 | Liberar o menu de CT-e sem esperar o NSU sair do piloto | (a) sim, separando a constante; (b) esperar | **(a)**: com a SEFAZ, a tela passa a ter dado para todos | (b) F-CTD-04 sai | Não |
| P-CTD-05 | Política de privacidade | (a) acrescentar "CT-e obtidos na SEFAZ com o certificado da empresa" na lista de fontes; (b) o texto atual já cobre | **(a)**, texto curto, aprovado pelo Tony; sem novo aceite dos termos | (b) nada a fazer | Não (só go-live) |
| P-CTD-06 | Avisar lacuna depois de bloqueio maior que 3 meses | (a) não nesta fase; (b) aviso no painel | **(a)**: sem fonte para medir o que se perdeu | (b) regra e campo novos | Não |

## 16. Fontes

- Portal CT-e, Relação de Serviços Web (CTeDistribuicaoDFe, AN, versão 1.00, URL de produção):
  https://www.cte.fazenda.gov.br/portal/webServices.aspx
- NT 2015.002 do CT-e (Web Service de Distribuição de DF-e de Interesse dos Atores do CT-e), Portal CT-e:
  https://www.cte.fazenda.gov.br/portal/exibirArquivo.aspx?conteudo=5c1PwLTdrCA%3D (PDF não lido como texto; ver D-CTD-01)
- Histórico da NT 2015.002 (v1.01 a v1.05; 50 por resposta; 3 meses; 656), leitura secundária:
  https://blog.tecnospeed.com.br/ct-e-nota-tecnica-2015-002-web-service-de-distribuicao-de-df-e-de-interesse-dos-atores-do-ct-e-o-ctedistribuicaodfe/
- Tabela de quem recebe o quê (emitente não recebe o próprio CT-e), raiz do CNPJ, leitura secundária:
  https://dootax.com.br/webservice-distribuicao-de-cte/
- Regra de distribuição e máscara do `autXML` (v1.01), leitura secundária:
  https://portalspedbrasil.com.br/forum/ct-ect-e-osgtve-nt-2015-002-versao-1-01-regra-de-distribuicao/
- NT 2014.002 da NF-e (espera de 1 h e 656, referência do desenho): https://www.nfe.fazenda.gov.br/portal/exibirArquivo.aspx?conteudo=Enkznb1F1SM%3D

Material de terceiros aqui só resume a NT; a regra vale pelo texto oficial (D-CTD-01).
