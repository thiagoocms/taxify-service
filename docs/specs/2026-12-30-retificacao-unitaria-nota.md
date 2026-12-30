# Retificação unitária: o analista corrige a nota por dentro da nota

Spec do po-taxify, 2026-12-30. Decisão do Tony de 30/12: "retificar a nota por dentro da nota, como uma retificação unitária". Continua a [spec de retificação e trilha](2026-11-26-retificacao-e-trilha-de-auditoria.md) (as-built, RN-01 a RN-18) e a de [regras fiscais por produto](2026-11-26-regras-fiscais-por-produto.md). Consumidores da versão retificada: [Fronteira, CFOP retificado visível](2026-12-30-fronteira-cfop-retificado-visivel.md), [Domínio XML com CFOP espelho](2026-12-10-dominio-xml-cfop-espelho-saida.md).

## Status e decisões

| Parte | Situação |
|---|---|
| Escopo | **Pronta para implementar.** Na tela da NF-e de entrada, o analista edita item a item os campos da regra fiscal do produto, com motivo; o Taxify gera o XML retificado pelo mesmo caminho da retificação por regra, e a correção manual vence a regra campo a campo |
| Decidido pelo Tony (30/12) | Mesmos campos da regra (`correctNcm`, `correctCfop` e o `ProductTaxRule`); valores monetários nunca editáveis; XML retificado pelo `FiscalXmlRectificationService`; "retificada = tudo com a versão nova"; motivo livre obrigatório; trilha por campo (quem, quando, antes, depois); reversível; opção "aplicar também às próximas notas deste produto" pelo fluxo de regra existente; **a regra nunca desfaz a manual**, e conflito regra × manual aparece na nota para o analista decidir |
| Contrato da API | **Fechado na seção 6.** Back e front em paralelo |
| Migration | Três tabelas novas e pequenas, mais uma linha no catálogo de features. **Número a conferir pelo dev:** o próximo livre acima de **V91_98** (V91_97/98 são do ajuste de ICMS da Fronteira, ainda fora da master). Provisório: V91_99 |
| Variável | `TAXIFY_MANUAL_RECTIFICATION_ENABLED=false` (teto) + chave de rollout `taxify.invoices.manual-rectification` (seção 8). Ligar na EC2: Tony |
| Perguntas | P-01 a P-07. **Nenhuma bloqueia o dev**: todas têm padrão seguro que não inventa regra fiscal. P-01 (alíquotas) e P-02 (CST de IBS/CBS) contrariam em parte o pedido e merecem a confirmação do Tony antes de ligar |

**Atenção para o dev:** o checkout local (`feature/painel-captura-completude`) **está atrás da master** (não tem as migrations V91_4x a V91_9x nem o CFOP efetivo na Fronteira). Parta da master (memória "deploy a partir da master"); as linhas citadas abaixo são do checkout local e são aproximadas.

## 1. O que existe e é reaproveitado

| O quê | Onde |
|---|---|
| Retificação por regra: lê o original, `applyRules` (CFOP pelo `idDest`, NCM, `TaxCodeRectifier`), `markAsRectified`, `storeRectified`, `setRectifiedFilePath`, trilha `RECTIFIED`, desfaz com `RECTIFICATION_REVERTED`, `lastRectificationCheckedAt`, `refreshEffectiveCfops` | `service/FiscalXmlRectificationService.rectify` (~:116-176) |
| Troca de código só dentro do mesmo grupo do XML (ICMS40 aceita 40/41/50, PISNT 04-09...); nada é inserido; alíquota e valor nunca | `service/TaxCodeRectifier` (RN-04 da spec as-built) |
| CFOP da regra com o 1º dígito pela operação (`ide/idDest`) | `service/fiscalcheck/OperationCfops.forOperation` |
| CFOP efetivo por item (coluna `effective_cfop`, índice `idx_fdi_document_effective_cfop`), usado pela lista, filtro de CFOP, apuração (`CFOP_ITEM_TOTALS`), Fronteira e Domínio | `FiscalDocumentItem.effectiveCfop`, `GoodsInvoice.refreshEffectiveCfops`, `service/fiscalcheck/EffectiveCfops.rectified` |
| Conferência por regra do produto (`RULE_CFOP`, `RULE_NCM`, `RULE_CST_ICMS`...) e a supressão de CFOP/NCM em nota retificada pela regra atual | `service/fiscalcheck/ProductRuleCheck` (`rectifiedUnder` ~:137) |
| Retificação ao salvar a regra (listener depois do commit) e rotina agendada | `ProductFiscalRuleRectificationListener`, `FiscalXmlRectificationScheduler` (RN-10/11 da as-built) |
| CRUD da regra com validação (duplicidade por empresa+código+fornecedor, cClassTrib × CST) | `rest/ProductFiscalRuleResource` (`FISCAL_RULES_VIEW`/`FISCAL_RULES_MANAGE`), `validation/ProductFiscalRuleValidation` |
| Itens da nota com o CFOP efetivo e `cfopEmitido` | `GET /integrations/xmls/{id}/produtos` → `FiscalXmlQueryService` (~:374) |
| Trilha da nota (aba Auditoria) | `InvoiceAuditTrail`, `InvoiceAuditStatus`, `invoice_audit_log` (`status` varchar(30)) |
| Permissão da retificação | `Permission.INVOICES_RECTIFY` (perfil FISCAL e ADMIN, `AccessProfile`) |
| Isolamento | `TenantAccessService.assertCompanyAccess` (404) |
| Escritório bloqueado | `security/FirmAccessInterceptor` (só `@ReadOnlyOperation` e GET passam; o resto 403 `error.firm.access.blocked`) |
| Trava de linha no MySQL 5.7 (native `SELECT ... FOR UPDATE`, sem `FOR UPDATE OF`) | padrão de `AccountingFirmRepository`, `FirmSubscriptionRepository` |
| Rollout por escritório (catálogo, kill switch, `GET /features/me`) | [spec MVP de rollout](2026-11-29-rollout-funcionalidades-mvp.md), `domain/feature/FeatureKeys`, `featureService.isEnabledForCurrentUser` |
| Tela da nota | front `features/invoices/invoice-detail` (tabela de itens ~:200-280 do HTML; botões "Retificar nota"/"Retificar códigos" ~:349-418) |

## 2. Problema, objetivo e medida

**Problema.** Hoje só existe retificação por regra: para corrigir uma nota, o analista tem de criar ou editar uma regra do produto, e ela pega todas as notas do produto na janela. Quando a correção vale só para aquela nota (fornecedor errou numa nota, operação atípica), ou quando ele quer corrigir antes de decidir a regra, volta para o XML editado à mão fora do Taxify, e aí a lista, a divergência, a Fronteira, a apuração e a exportação para o Domínio ficam com a versão errada.

**Objetivo.** Corrigir os códigos de um item direto na nota, com motivo e trilha, e ter essa versão valendo em todo lugar, sem que a rotina de regras a desfaça.

**Medida (paralelo de janeiro).** Zero XML editado fora do Taxify nas empresas do paralelo; zero nota com correção manual "perdida" (desfeita por regra) no mês; tempo de correção de uma nota com 3 itens abaixo de 2 minutos (cronometrado no paralelo); contagem mensal de notas com retificação manual e de conflitos resolvidos (log, seção 9).

## 3. Usuários e cenário

| Perfil | O que faz |
|---|---|
| FISCAL com `INVOICES_RECTIFY` (carteira, `users_companies`) | Edita, desfaz e resolve conflito nas notas das empresas da carteira |
| FISCAL ou ADMIN com `FISCAL_RULES_MANAGE` | Além disso, marca "aplicar também às próximas notas deste produto" |
| ADMIN | O mesmo, no escritório inteiro |
| Só `INVOICES_VIEW` | Vê os valores efetivos, selos, conflitos e histórico; não vê os botões de edição |
| Plataforma (CS Hub) | Nada (F1-RN-15 não muda). Nenhuma rota no console |
| Escritório bloqueado | Somente leitura: tudo aparece; salvar, desfazer e resolver dão 403 `error.firm.access.blocked`; botões ocultos |

Plano: mesmo serviço da retificação de hoje (notas de entrada, `FISCAL_XML_IMPORT`), sem serviço novo; no teste grátis funciona igual. Frequência esperada: algumas notas por empresa e mês; a tela abre uma nota por vez.

## 4. Histórias

- Como FISCAL, quero corrigir o CFOP e o NCM de um item na própria nota, com o motivo, para que a lista, a Fronteira, a apuração e o Domínio usem a versão certa sem eu criar regra.
- Como FISCAL, quero ver, por campo, o valor emitido, o que a regra diz e o que eu corrigi, para conferir antes de salvar.
- Como FISCAL, quero que uma regra nova ou alterada nunca desfaça a minha correção e me mostre o conflito, para eu decidir se mantenho ou se uso a regra.
- Como FISCAL, quero desfazer a correção de um campo ou da nota inteira, para voltar ao original ou ao que as regras fizerem.
- Como FISCAL, quero transformar a correção numa regra do produto já preenchida, para as próximas notas virem certas.
- Como ADMIN, quero saber quem corrigiu cada campo, quando, de quanto para quanto e por quê, para responder ao cliente e à fiscalização.

## 5. Regras de negócio

### 5.1 Quais notas e quais campos

| Regra | Descrição |
|---|---|
| **MR-RN-01 Nota elegível** | As mesmas condições da RN-01 da as-built: NF-e (`GoodsInvoice`, XML com `infNFe`), não excluída, **não cancelada**, **não emitida pela própria empresa**, com o XML original legível no storage. Fora disso: 409 `error.fiscalXml.manualRectification.not.allowed` com `motivo` = `CANCELADA` \| `PROPRIA` \| `NAO_NFE` \| `SEM_XML`. Nota de outro escritório, fora da carteira ou inexistente: **404 `error.entity.not.found`** (mesmo code nos três casos; não usar o `error.Company.not.found` do `assertCompanyAccess`, para não revelar que a nota existe) |
| **MR-RN-02 Campos** | Por item (`det/@nItem` = `FiscalDocumentItem.itemNumber`), os campos da regra: `CFOP`, `NCM`, `ORIGEM`, `CST_ICMS`, `CSOSN`, `ALIQUOTA_ICMS`, `CEST`, `CST_IPI`, `ALIQUOTA_IPI`, `CST_PIS`, `ALIQUOTA_PIS`, `CST_COFINS`, `ALIQUOTA_COFINS`, `CST_IBSCBS`, `CLASS_TRIB`. Base, valores, quantidades, preços, totais e qualquer `v*` do XML **nunca** são editáveis (precisam bater com o XML autorizado) |
| **MR-RN-03 Só o que cabe no XML** | Um campo só é editável quando a troca pode ser escrita no XML **sem inserir tag e sem mudar o grupo**, com as mesmas regras de hoje: CFOP e NCM se a tag existe; CEST e `orig` se a tag existe; CST/CSOSN de ICMS, CST de IPI, PIS e COFINS só para um código do **mesmo grupo** (tabela da RN-04 da as-built, a mesma do `TaxCodeRectifier`); cClassTrib se o grupo `IBSCBS` existe e o novo código começa pelo CST de IBS/CBS do item. O GET devolve, por campo, `editavel`, `motivoNaoEditavel` e `opcoes` (os códigos aceitos no grupo). Valor fora disso: 400 `error.fiscalXml.manualRectification.field.not.writable` com `numeroItem`, `campo` e `opcoes` |
| **MR-RN-04 Alíquotas (P-01)** | `ALIQUOTA_ICMS`, `ALIQUOTA_IPI`, `ALIQUOTA_PIS` e `ALIQUOTA_COFINS` aparecem (emitido e regra) mas **não são editáveis na fase 1**: mudar a alíquota sem mudar o valor do imposto deixaria `vBC × p ≠ v` no XML, e o valor não é editável (decisão do Tony). `motivoNaoEditavel` = "A alíquota muda o valor do imposto, que precisa bater com o XML autorizado. Corrija com o emissor ou registre a divergência na conferência." Enviar: 400 `field.not.writable` com `opcoes: []` |
| **MR-RN-05 CST de IBS/CBS (P-02)** | `CST_IBSCBS` não é editável na fase 1, como na retificação por regra ("o CST de IBS/CBS em si nunca é reescrito"): o CST decide quais grupos o `IBSCBS` tem, e o Taxify ainda não tem a tabela oficial versionada de CST × grupos. `motivoNaoEditavel` = "O CST de IBS/CBS muda a estrutura do grupo IBSCBS; ainda não é corrigido pelo Taxify." |
| **MR-RN-06 Formato** | Depois de `strip`: `CFOP` 4 dígitos, 1º dígito de entrada **igual ao da operação da nota** (`1` interna, `2` interestadual, `3` exterior, pelo `ide/idDest`, a mesma convenção do `OperationCfops`; `idDest` ausente aceita 1, 2 ou 3); `NCM` 8 dígitos (sem pontos; a tela aceita com pontos e o front tira); `CEST` 7 dígitos; `ORIGEM` 1 dígito de 0 a 8 (mesma faixa do cadastro de regra; o dev confere a validação existente); CSTs de 2 dígitos; `CSOSN` 3 dígitos; `CLASS_TRIB` 6 dígitos. Fora: 400 `error.fiscalXml.manualRectification.value.invalid` com `numeroItem` e `campo`. Existência na tabela oficial (CFOP, NCM, cClassTrib) fica fora da fase 1: o Taxify não tem essas tabelas versionadas hoje (`NcmCatalog` só tem `UnavailableNcmCatalog`) |
| **MR-RN-07 Valor igual** | O valor manual tem de ser diferente do **valor efetivo atual** do campo (o que está na versão em vigor). Igual: 400 `error.fiscalXml.manualRectification.same.value`. É permitido gravar manualmente o **valor emitido** quando uma regra o trocou (é assim que o analista "segura" o valor do fornecedor contra a regra naquela nota) |
| **MR-RN-08 Motivo** | Obrigatório em toda escrita (salvar, desfazer, resolver conflito). `strip` e sem caracteres de controle (mantém quebra de linha); **10 a 500** caracteres. Fora: 400 `error.fiscalXml.manualRectification.reason.required`. Placeholder: "Ex.: Fornecedor informou CFOP de venda; a operação é compra para industrialização (pedido 0000, fictício)". Um motivo por operação, gravado em cada campo da operação. Nunca vai para log |

### 5.2 Como a versão retificada é montada (ordem de aplicação)

| Regra | Descrição |
|---|---|
| **MR-RN-10 Uma montagem só** | A versão retificada é sempre montada do zero a partir do **original** (`xml_file_path`), nunca a partir de um retificado anterior, pelo mesmo serviço (`FiscalXmlRectificationService`), seja a chamada do botão "Retificar", da rotina, do listener da regra ou da retificação manual. Ordem por `det`: **(1) regras** (`applyRules` de hoje: CFOP, NCM, `TaxCodeRectifier`), **pulando os campos que têm valor manual ativo naquele item**; **(2) manuais**: cada campo manual ativo é escrito com o valor manual. Resultado: **a manual vence a regra campo a campo**, e os campos sem manual seguem a regra |
| **MR-RN-11 Lista de correções** | A lista junta as duas fontes, na ordem do `nItem` e do campo, comparando com o **original**: regra `"Item <cProd>: <rótulo> <de> -> <para>"` (como hoje) e manual `"Item <cProd>: <rótulo> <de> -> <para> (manual)"`. Um campo manual cujo valor é igual ao original (MR-RN-07, "segurar" o valor) não entra na lista (não muda nada no XML), mas continua ativo e bloqueia a regra |
| **MR-RN-12 Arquivo e comentário** | Lista não vazia: novo arquivo por `storeRectified` (original intacto, RN-06 da as-built), `setRectifiedFilePath`, comentário `" Retificado por taxify em <data/hora de Recife> - N campo(s) ajustado(s): R conforme regra cadastrada e M manualmente. ATENCAO: a assinatura digital original deste XML pode estar invalida apos esta alteracao. "` (com M = 0 o texto de hoje continua igual). Lista vazia e ponteiro preenchido: ponteiro limpo e `RECTIFICATION_REVERTED`, como a RN-08 de hoje. O XML continua **sem reassinatura** |
| **MR-RN-13 CFOP efetivo** | `refreshEffectiveCfops`: item com CFOP manual ativo → o CFOP manual; senão a regra de hoje (`EffectiveCfops.rectified`). Item com CFOP manual igual ao emitido → o emitido. Daí em diante lista, filtro de CFOP, apuração, Fronteira (o CFOP efetivo decide o tratamento, `CfopSource.RECTIFIED`) e Domínio (espelho a partir do `effective_cfop`, conferência arquivo × banco da XES-RN-10) seguem sem mudança de código, porque leem o `effective_cfop` e o `rectified_file_path` |
| **MR-RN-14 Idempotência** | Nota **sem** campo manual: idêntica à RN-07 de hoje (texto do último `RECTIFIED`). Nota **com** campo manual: compara a **impressão digital** (SHA-256 da lista completa de correções da MR-RN-11, sem corte de 500) com `fiscal_document_manual_rects.fingerprint`; igual e ponteiro preenchido = não grava arquivo nem trilha. Diferente = grava e atualiza a impressão. Assim a rotina das regras não gera um arquivo novo a cada volta numa nota com manual |
| **MR-RN-15 A regra nunca desfaz a manual** | Rotina, listener e botão "Retificar" leem os campos manuais ativos da nota **depois de travar a linha** (MR-RN-30) e aplicam a MR-RN-10. Nenhum desses caminhos apaga, altera ou ignora campo manual. Só as rotas de desfazer e de resolver conflito (seção 6) mexem neles |
| **MR-RN-16 Feature desligada** | Com a feature desligada (seção 8), as rotas de escrita respondem 404 e o front esconde a edição, mas **a montagem continua respeitando os campos manuais já gravados** (desligar não pode desfazer retificação em silêncio). O GET de leitura continua respondendo quando a nota tem campo manual |

### 5.3 Conflito regra × manual

| Regra | Descrição |
|---|---|
| **MR-RN-20 Valor da regra** | Para um campo manual, o "valor da regra" é o que a regra do item (`ProductRules.forItem`: fornecedor, depois geral) diria: CFOP = `OperationCfops.forOperation(correctCfop, idDest)`; NCM = `correctNcm`; demais = o campo do `ProductTaxRule`. Nulo = a regra não fixa o campo |
| **MR-RN-21 Ciência no salvar** | Ao salvar um campo manual, o Taxify grava a ciência: `rule_ack_rule_id` e `rule_ack_modified_at` (o `lastModifiedDate`, ou `createdDate`, da regra de agora; nulos se não há regra). Na tela de edição o analista já vê o "valor da regra" antes de salvar, e o selo "sobrepõe a regra" fica no campo. Por isso salvar contra a regra **não** abre conflito |
| **MR-RN-22 Quando há conflito** | Há conflito num campo manual quando: o valor da regra (MR-RN-20) não é nulo, **é diferente** do valor manual (texto com `strip`) **e** a regra de agora não é a da ciência (outro `id`, ou `lastModifiedDate` posterior a `rule_ack_modified_at`). Regra excluída ou que deixou de fixar o campo: sem conflito; a manual continua. Calculado na leitura, nunca gravado (a regra pode mudar a qualquer hora) |
| **MR-RN-23 Efeito do conflito** | O XML continua com o valor manual (MR-RN-15). A nota mostra o conflito no campo e um aviso no topo: "{n} campo(s) corrigido(s) manualmente divergem da regra do produto alterada depois. Decida se mantém a correção ou usa a regra." A conferência ganha o achado `RULE_MANUAL_CONFLICT` (severidade `ERROR`, P-05), por campo, com a mensagem "{rótulo} corrigido manualmente para {manual}; a regra do produto agora diz {regra}". A lista de notas marca a nota com o selo "conflito" |
| **MR-RN-24 Resolver** | Por campo: `MANTER_MANUAL` regrava a ciência com a regra de agora (o conflito some até a regra mudar de novo), sem mudar o XML; `USAR_REGRA` desativa o campo manual (como o desfazer do campo, MR-RN-27) e remonta a versão (a regra passa a valer no campo). Motivo obrigatório (MR-RN-08). Trilha: `CONFLITO_MANTIDO` ou `CONFLITO_REGRA` |
| **MR-RN-25 Conferência sem achado duplicado** | No `ProductRuleCheck`, para cada campo com manual ativo no item, **não** se compara o emitido com a regra (o analista já decidiu); só o MR-RN-22 pode gerar achado. Os campos sem manual seguem a regra de hoje (inclusive `rectifiedUnder` para CFOP/NCM). Os campos manuais do lote de notas da conferência são lidos numa consulta por lote de `document_id` (sem N+1) |

### 5.4 Desfazer, regra do produto e trilha

| Regra | Descrição |
|---|---|
| **MR-RN-27 Desfazer** | Por campo (na edição, valor `null` = desfazer) ou a nota inteira (rota `desfazer`). O campo deixa de ser manual e a versão é remontada (MR-RN-10): o campo volta ao que a regra fizer ou, sem regra, ao original. Se nada mais muda, o ponteiro é limpo e grava `RECTIFICATION_REVERTED` (MR-RN-12). Motivo obrigatório. A linha do campo é apagada do estado; a trilha fica |
| **MR-RN-28 Aplicar na regra do produto** | Por item, opção `aplicarNaRegra` no salvar, só com `FISCAL_RULES_MANAGE` (sem ela: 403 `error.fiscalXml.manualRectification.rule.forbidden`, nada é gravado). Na mesma transação, chama o serviço de regra existente (mesma validação, `ProductFiscalRuleValidation`) para a regra **do fornecedor da nota** (`company`, `cProd`, `documento_fornecedor` = CNPJ/CPF do emitente, P-03): existe → atualiza **só os campos corrigidos nesta operação** (os outros campos da regra ficam como estão); não existe → cria com os campos corrigidos, `descricao_produto` = `xProd` e `observacoes` = "Criada a partir da retificação manual da NF {nNF}/{serie} em {dd/MM/aaaa}". CFOP da regra = o CFOP manual (a regra adapta o 1º dígito pela operação). **Regra nova exige CFOP** (`cfop_correto` é obrigatório e o CFOP do item pode ser o de saída do fornecedor): se o item não tem CFOP manual ativo (desta ou de operação anterior), 400 `error.fiscalXml.manualRectification.rule.cfop.required` com `numeroItem` (P-04). Regra existente não precisa de CFOP. Erro de validação da regra (duplicidade, cClassTrib × CST): a operação inteira volta, com o code da regra |
| **MR-RN-29 Efeito da regra criada** | A regra salva dispara o fluxo de hoje (`ProductFiscalRuleSavedEvent` → listener → retifica as notas do produto e do fornecedor na janela `lookback-days`; "regra salva retifica na hora"). A confirmação avisa: "A regra também corrige as notas deste produto e fornecedor já recebidas nos últimos {lookbackDays} dias." Nesta nota, o campo manual continua ativo e com a ciência da regra nova (sem conflito) |
| **MR-RN-30 Concorrência** | Toda escrita (salvar, desfazer, resolver) e toda montagem por regra (botão, rotina, listener): (1) trava a linha do documento (`SELECT id FROM fiscal_documents WHERE id = ? FOR UPDATE`, native) no início da transação; (2) nas rotas manuais, confere `versao` (de `fiscal_document_manual_rects.version`; nota sem manual = `0`): diferente da enviada → 409 `error.fiscalXml.manualRectification.version.conflict` com `versaoAtual`; (3) chave única (documento, item, campo) como segunda barreira (violação = o mesmo 409). Toda escrita manual soma 1 na versão. A trava (1) serializa também a montagem por regra numa instância com a edição manual noutra: quem chega depois lê o estado já gravado |
| **MR-RN-31 Trilha por campo** | Cada campo de cada operação grava um evento em `fiscal_document_manual_rect_events`: `acao` (`CORRIGIDO`, `ALTERADO`, `DESFEITO`, `CONFLITO_MANTIDO`, `CONFLITO_REGRA`), item, `cProd`, campo, `valorEmitido`, `valorAntes` (efetivo antes da operação), `valorDepois` (efetivo depois; no `DESFEITO` e no `CONFLITO_REGRA`, o que a regra ou o original deixou), `valorRegra` no momento, motivo, `regraAtualizada` (se `aplicarNaRegra`), usuário (id e nome na hora), instante (UTC no banco, exibido em America/Recife). Só inclusão |
| **MR-RN-32 Trilha da nota (aba Auditoria)** | Além disso, uma linha por operação em `invoice_audit_log` com status novos `MANUALLY_RECTIFIED` ("Nota retificada manualmente") e `MANUAL_RECTIFICATION_REVERTED` ("Retificação manual desfeita"), notas = `"Retificacao manual: " + correções da operação + " Motivo: " + motivo`, cortado em 500. **Não** usa `RECTIFIED` (para não interferir na idempotência da RN-07). O registro manual de auditoria (POST `/invoice-audit-log`) não pode usar esses dois status (400 `error.auditLog.status.system`) |

## 6. Contrato da API

Base `/api/v1/integrations/xmls/{documentId}/retificacao-manual` (classe `FiscalXmlResource` já tem `@RequiresPermission(INVOICES_VIEW)`). Instantes em ISO-8601 com offset de Recife (`2026-12-30T14:05:00-03:00`). Alíquotas como número decimal com 4 casas (como `ProductTaxRule`).

### 6.1 Rotas

| Rota | Quem | Bloqueado | Feature desligada | Resposta |
|---|---|---|---|---|
| `GET /retificacao-manual` | `INVOICES_VIEW` | 200 | 200 (leitura) | `EstadoRetificacao` |
| `PUT /retificacao-manual` | `INVOICES_RECTIFY` (+ `FISCAL_RULES_MANAGE` se houver `aplicarNaRegra`) | 403 `error.firm.access.blocked` | 404 `error.fiscalXml.manualRectification.disabled` | 200 `EstadoRetificacao` |
| `POST /retificacao-manual/desfazer` | `INVOICES_RECTIFY` | 403 | 404 | 200 `EstadoRetificacao` |
| `POST /retificacao-manual/conflitos` | `INVOICES_RECTIFY` | 403 | 404 | 200 `EstadoRetificacao` |
| `GET /retificacao-manual/historico?page=&size=` | `INVOICES_VIEW` | 200 | 200 | página de `EventoRetificacao`, `em` desc e depois `id`; `size` padrão 50, máx. 200 |

As rotas de escrita **não** levam `@ReadOnlyOperation`. Nota de outro escritório, fora da carteira ou inexistente: 404 `error.entity.not.found` em todas.

### 6.2 Corpos

`PUT /retificacao-manual` (aplica só o que vem; campos não enviados ficam como estão):

```json
{ "versao": 0,
  "motivo": "Fornecedor informou CFOP de venda; a operação é compra para industrialização (fictício)",
  "alteracoes": [
    { "numeroItem": 1, "campo": "CFOP", "valor": "2101" },
    { "numeroItem": 1, "campo": "NCM", "valor": "52081100" },
    { "numeroItem": 2, "campo": "CST_PIS", "valor": null } ],
  "aplicarNaRegra": [1] }
```

`valor: null` = desfazer o campo (MR-RN-27). `aplicarNaRegra` = números dos itens cujos campos alterados nesta operação vão para a regra (MR-RN-28). `alteracoes` vazio: 400 `error.generic.bad.request`. Mesmo item+campo repetido: 400 `error.generic.bad.request`. Item inexistente: 404 `error.fiscalXml.manualRectification.item.not.found` com `numeroItem`. A operação é **tudo ou nada**: qualquer erro de campo devolve 400 sem gravar nada.

`POST /retificacao-manual/desfazer`: `{ "versao": 3, "motivo": "..." }` (desfaz todos os campos manuais).

`POST /retificacao-manual/conflitos`: `{ "versao": 3, "motivo": "...", "decisoes": [ { "numeroItem": 1, "campo": "CFOP", "decisao": "MANTER_MANUAL" } ] }`. Campo sem conflito: 409 `error.fiscalXml.manualRectification.no.conflict` com `numeroItem` e `campo`.

### 6.3 `EstadoRetificacao`

| Campo | Tipo | Regra |
|---|---|---|
| `documentId` | uuid | |
| `versao` | long | MR-RN-30 (0 sem manual) |
| `podeEditar` | boolean | permissão + feature + não bloqueado + MR-RN-01 |
| `motivoNaoEditavel` | `CANCELADA` \| `PROPRIA` \| `NAO_NFE` \| `SEM_XML` \| `BLOQUEADO` \| `SEM_PERMISSAO` \| `DESLIGADA` \| null | o front escolhe o texto |
| `podeAplicarNaRegra` | boolean | `FISCAL_RULES_MANAGE` |
| `lookbackDays` | int | texto da MR-RN-29 |
| `retificada` | boolean | `rectified_file_path != null` |
| `retificadaManualmente` | boolean | há campo manual ativo |
| `conflitos` | int | MR-RN-22 |
| `ultimaAlteracao` | `{ usuarioNome, em, motivo }` \| null | |
| `itens[]` | `ItemRetificacao` | ordenado por `numeroItem` |

`ItemRetificacao`: `numeroItem`, `codigo` (`cProd`), `descricao`, `regraId` (uuid \| null), `regraEscopo` (`FORNECEDOR` \| `GERAL` \| null), `campos[]` (`CampoRetificacao`, na ordem da MR-RN-02).

`CampoRetificacao`:

| Campo | Tipo | Regra |
|---|---|---|
| `campo` | enum da MR-RN-02 | |
| `rotulo` | string | "CFOP", "NCM", "Origem", "CST do ICMS", "CSOSN", "Alíquota do ICMS", "CEST", "CST do IPI", "Alíquota do IPI", "CST do PIS", "Alíquota do PIS", "CST do COFINS", "Alíquota do COFINS", "CST do IBS/CBS", "cClassTrib" |
| `emitido` | string \| null | do XML original |
| `regra` | string \| null | MR-RN-20 |
| `manual` | string \| null | |
| `efetivo` | string \| null | o da versão em vigor |
| `origem` | `EMITIDO` \| `REGRA` \| `MANUAL` | de onde vem o `efetivo` |
| `sobrepoeRegra` | boolean | manual e `regra != null` e `regra != manual` |
| `conflito` | `{ valorRegra, regraAtualizadaEm }` \| null | MR-RN-22 |
| `editavel` | boolean | MR-RN-03 a 05 |
| `motivoNaoEditavel` | string \| null | texto pronto (MR-RN-03 a 05; ex.: "O XML não tem a tag CEST neste item.") |
| `opcoes` | string[] | códigos aceitos no grupo; `[]` para campos livres (CFOP, NCM, CEST, cClassTrib) |
| `corrigidoPor`, `corrigidoEm`, `motivo` | string, instante, string \| null | só com manual |

Exemplo (trecho, CT-02):

```json
{ "documentId": "7f1e...", "versao": 1, "podeEditar": true, "retificada": true, "retificadaManualmente": true, "conflitos": 0,
  "itens": [ { "numeroItem": 1, "codigo": "TEC-001", "regraId": "a1b2...", "regraEscopo": "FORNECEDOR",
    "campos": [ { "campo": "CFOP", "rotulo": "CFOP", "emitido": "6101", "regra": "2102", "manual": "2101",
      "efetivo": "2101", "origem": "MANUAL", "sobrepoeRegra": true, "conflito": null, "editavel": true,
      "opcoes": [], "corrigidoPor": "Fiscal Um", "corrigidoEm": "2026-12-30T14:05:00-03:00",
      "motivo": "Compra para industrialização (fictício)" } ] } ] }
```

`EventoRetificacao`: `id`, `acao`, `numeroItem`, `codigo`, `campo`, `rotulo`, `valorEmitido`, `valorAntes`, `valorDepois`, `valorRegra`, `motivo`, `regraAtualizada` (boolean), `usuarioNome`, `em`.

### 6.4 Campos aditivos em rotas existentes

| Rota | Campo novo |
|---|---|
| `GET /integrations/xmls/{id}/produtos` (`FiscalXmlProdutoDTO`) | `retificadoManualmente` (boolean: algum campo do item é manual), `conflitoRetificacao` (boolean) |
| Lista de notas (linha da busca) | `retificadaManualmente` (boolean), `conflitosRetificacao` (int); carregados numa consulta por página (`document_id in (...)` na tabela de estado) |
| Conferência (`/product-fiscal-rules/conferencia`) | achado `RULE_MANUAL_CONFLICT` (MR-RN-23), mesmo formato dos `RULE_*` |
| `POST /integrations/xmls/{id}/retificar` | sem mudança de forma; `correcoesAplicadas` passa a trazer também as manuais com o sufixo " (manual)" |

### 6.5 Erros novos (formato único `{timestamp, status, code, message, details}`, extras no topo)

| Status | Code | Extra | Mensagem (pt) |
|---|---|---|---|
| 400 | `error.fiscalXml.manualRectification.reason.required` | | Informe o motivo da correção (de 10 a 500 caracteres). |
| 400 | `error.fiscalXml.manualRectification.value.invalid` | `numeroItem`, `campo` | Valor inválido para {rótulo} no item {n}. |
| 400 | `error.fiscalXml.manualRectification.field.not.writable` | `numeroItem`, `campo`, `opcoes` | {rótulo} do item {n} não pode receber este valor sem mudar a estrutura do XML. |
| 400 | `error.fiscalXml.manualRectification.same.value` | `numeroItem`, `campo` | {rótulo} do item {n} já está com este valor. |
| 400 | `error.fiscalXml.manualRectification.rule.cfop.required` | `numeroItem` | Para criar a regra do produto do item {n}, corrija também o CFOP de entrada. |
| 400 | `error.auditLog.status.system` | | Este status é registrado só pelo sistema. |
| 403 | `error.fiscalXml.manualRectification.rule.forbidden` | | Você não tem permissão para alterar regras fiscais. Salve sem "aplicar às próximas notas". |
| 404 | `error.fiscalXml.manualRectification.disabled` | | Recurso não encontrado. |
| 404 | `error.fiscalXml.manualRectification.item.not.found` | `numeroItem` | Item não encontrado nesta nota. |
| 409 | `error.fiscalXml.manualRectification.not.allowed` | `motivo` | Esta nota não pode ser corrigida: {cancelada / emitida pela própria empresa (use CC-e) / não é NF-e / XML original indisponível}. |
| 409 | `error.fiscalXml.manualRectification.version.conflict` | `versaoAtual` | Outro usuário alterou esta nota agora há pouco. Recarregue e confira. |
| 409 | `error.fiscalXml.manualRectification.no.conflict` | `numeroItem`, `campo` | Este campo não tem conflito com a regra. |

Falha ao ler/gravar o XML continua com `error.fiscalXml.rectification.failed` (como hoje), e a transação volta.

### 6.6 Front: modelo

`core/models`: `EstadoRetificacao`, `ItemRetificacao`, `CampoRetificacao`, `EventoRetificacao`, `RetificacaoManualInput`. `core/services/fiscal-xml.service.ts`: `estadoRetificacaoManual`, `salvarRetificacaoManual`, `desfazerRetificacaoManual`, `resolverConflitos`, `historicoRetificacaoManual`.

## 7. Modelo de dados (migration única, acima de V91_98)

**`fiscal_document_manual_rects`** (cabeçalho, uma linha por nota que já teve manual):

| Coluna | Tipo | Nota |
|---|---|---|
| `document_id` | BINARY/VARCHAR(36) PK (o mesmo tipo do `fiscal_documents.id`) | FK |
| `company_id` | igual ao `companies.id`, NOT NULL | isolamento |
| `version` | BIGINT NOT NULL DEFAULT 0 | MR-RN-30 |
| `fingerprint` | CHAR(64) NULL | MR-RN-14 |
| `last_modified_by`, `last_modified_date`, `last_modified_by_name` VARCHAR(150) | | |

**`fiscal_document_manual_rect_fields`** (estado atual; uma linha por campo manual ativo): `id`, `document_id`, `company_id`, `item_number` INT NOT NULL, `product_code` VARCHAR(60), `field` VARCHAR(20) NOT NULL, `issued_value` VARCHAR(20), `manual_value` VARCHAR(20) NOT NULL, `reason` VARCHAR(500) NOT NULL, `rule_ack_rule_id` NULL, `rule_ack_modified_at` DATETIME(6) NULL, auditoria (`created_by`, `created_date`, `last_modified_by`, `last_modified_date`) + `modified_by_name` VARCHAR(150). Único `uk_fdmrf_target (document_id, item_number, field)` (serve à leitura por nota e por lote de notas).

**`fiscal_document_manual_rect_events`** (só inclusão): `id`, `document_id`, `company_id`, `item_number`, `product_code`, `field`, `action` VARCHAR(20), `issued_value`, `before_value`, `after_value`, `rule_value`, `reason` VARCHAR(500), `rule_updated` BIT, `user_id`, `user_name` VARCHAR(150), `created_at` DATETIME(6) UTC. Índice `ix_fdmre_doc (document_id, created_at)`.

**Enum** `InvoiceAuditStatus`: `MANUALLY_RECTIFIED`, `MANUAL_RECTIFICATION_REVERTED` (cabem no varchar(30)). **Catálogo de features:** seed de `taxify.invoices.manual-rectification` (estágio inicial desligado), no padrão do `V91_19__FeatureFlagSeed`.

Impacto: **nenhuma coluna nova em `fiscal_documents` nem em `fiscal_document_items`** (tabelas grandes), de propósito. Tabelas novas pequenas (dezenas de linhas por empresa e mês). A leitura acrescenta uma consulta indexada por nota (tela), por página (lista) e por lote (conferência); a montagem por regra acrescenta uma leitura por nota retificada, depois da trava.

## 8. Variáveis de ambiente

| Nome | Padrão | O que faz | Quem liga |
|---|---|---|---|
| `TAXIFY_MANUAL_RECTIFICATION_ENABLED` | `false` | Teto: desligada = rotas de escrita 404 e `podeEditar=false`; a montagem continua respeitando os manuais gravados (MR-RN-16) | Tony, na EC2 |
| chave `taxify.invoices.manual-rectification` | desligada | Liberação por escritório pelo console de rollout (CS Hub primeiro), abaixo do teto. Se o rollout não estiver na master, só a variável vale | Tony (estágio) |

## 9. Logs (sem CNPJ, chave, número da nota, valor de campo nem motivo)

- `manual-rectification action={SAVE|UNDO|CONFLICT} company={id} document={id} fields={n} ruleUpdated={n} version={n}` (INFO).
- `manual-rectification.conflict-check document={id} conflicts={n}` (DEBUG).
- `manual-rectification.version-conflict document={id}` (INFO).
- Rotina de retificação: no resumo que já existe, mais `withManual={n}` (contagem).

## 10. Critérios de aceite

| CA | RN | Dado / Quando / Então |
|---|---|---|
| CA-01 | 01 | Nota cancelada, própria ou CT-e: GET com `podeEditar=false` e o `motivoNaoEditavel`; PUT 409 `not.allowed` com `motivo`. Nota de outro escritório: 404 `error.entity.not.found` em todas as rotas |
| CA-02 | 02, 10, 12, 13 | Dado o item 1 com CFOP 6101 e sem regra, quando o FISCAL corrige para 2101 com motivo, então há um arquivo retificado novo com `prod/CFOP` 2101, o original intacto, `effective_cfop` 2101, a trilha `CORRIGIDO` e a linha `MANUALLY_RECTIFIED` na aba Auditoria |
| CA-03 | 03, 04, 05 | CST do ICMS 00 → 60 (outro grupo): 400 `field.not.writable` com `opcoes`; alíquota e CST de IBS/CBS: `editavel=false` com o texto; nada é gravado |
| CA-04 | 06, 07, 08 | CFOP 1101 numa nota interestadual, NCM com 7 dígitos, valor igual ao efetivo ou motivo com 9 caracteres: 400 com o code da tabela, nada gravado |
| CA-05 | 10, 11, 15 | Dado o item com CFOP manual 2101 e uma regra que manda 2102, quando a rotina ou o listener retificam a nota, então o XML continua com 2101 e os campos sem manual seguem a regra |
| CA-06 | 20 a 24 | Dada a correção manual e depois a regra **editada** para outro valor, quando a nota abre, então o campo mostra o conflito, o aviso aparece, a conferência traz `RULE_MANUAL_CONFLICT`; `MANTER_MANUAL` some com o conflito sem novo arquivo; `USAR_REGRA` remonta com o valor da regra |
| CA-07 | 21 | Salvar um manual contra uma regra que já existe não abre conflito (`sobrepoeRegra=true`, `conflito=null`) |
| CA-08 | 27 | Desfazer o campo volta ao valor da regra ou ao original; desfazer tudo numa nota sem regra limpa o ponteiro e grava `RECTIFICATION_REVERTED` e `MANUAL_RECTIFICATION_REVERTED` |
| CA-09 | 28, 29 | Com `aplicarNaRegra` e `FISCAL_RULES_MANAGE`: a regra do fornecedor é criada ou atualizada só nos campos corrigidos, o listener corrige as outras notas da janela e esta nota fica sem conflito. Sem a permissão: 403 e nada gravado |
| CA-10 | 13 | Fronteira: a nota corrigida manualmente de 6102 para 2551 mostra "CFOP 6102 → 2551 · retificado" e o tratamento usa 2551. Domínio XML: o item sai com o espelho 6551 e a conferência arquivo × banco passa |
| CA-11 | 14 | Duas rodadas da rotina seguidas, sem mudança, numa nota com manual: nenhum arquivo nem trilha novos |
| CA-12 | 30 | Dois usuários salvando a mesma nota com a mesma `versao`: um 200, o outro 409 `version.conflict` com `versaoAtual`; montagem por regra e edição manual simultâneas nunca perdem o campo manual |
| CA-13 | 31, 32 | O histórico lista, por campo, quem, quando (Recife), emitido, antes, depois, regra e motivo; o POST manual de auditoria com `MANUALLY_RECTIFIED` dá 400 |
| CA-14 | 3 (perfis) | Escritório bloqueado: GETs 200, escritas 403 `error.firm.access.blocked`; só `INVOICES_VIEW`: escritas 403 de permissão, botões ocultos |
| CA-15 | 16 | Feature desligada depois de usar: escritas 404, a nota continua retificada com o manual, e a rotina não o desfaz |
| CA-16 | logs | Nenhum log com CNPJ, chave, número, valor de campo ou motivo |

## 11. Casos de teste (dados fictícios)

Empresa fictícia de PE, CNPJ 11.444.777/0001-61. Fornecedor fictício de SP, CNPJ 11.222.333/0001-81. NF-e de entrada 1234, série 1, interestadual (`idDest=2`), emitida em 2026-12-15. Usuários "Fiscal Um" e "Fiscal Dois" (`fiscal1@exemplo.test`, `fiscal2@exemplo.test`). Itens do XML original:

| Item | cProd | CFOP | NCM | ICMS | PIS | vProd |
|---|---|---|---|---|---|---|
| 1 | TEC-001 | 6101 | 52081200 | ICMS00, CST 00, vBC 1.000,00, pICMS 12,00, vICMS 120,00 | PISAliq CST 01 | 1.000,00 |
| 2 | TEC-002 | 6102 | 52082100 | ICMS40, CST 41 | PISNT CST 04 | 500,00 |

Regra do fornecedor para TEC-001: CFOP 1102 (na nota: 2102), sem NCM.

| CT | Cenário | Esperado |
|---|---|---|
| CT-01 | GET antes de tudo | `versao 0`; item 1 CFOP `emitido 6101`, `regra 2102`, `efetivo 2102` se a nota já foi retificada pela regra (`origem REGRA`), `editavel true`, `opcoes []`; CST do ICMS `editavel false`, `opcoes ["00"]`, "O grupo ICMS00 do XML só aceita o CST 00." (grupo que só tem o próprio código); alíquota do ICMS `editavel false`; item 2 CST do ICMS `opcoes ["40","41","50"]`, PIS `opcoes ["04".."09"]` |
| CT-02 | Fiscal Um: item 1 CFOP 2101, NCM 52081100, motivo de 60 caracteres, `versao 0` | 200, `versao 1`. XML: item 1 CFOP 2101 (manual vence a regra 2102), NCM 52081100. Correções: "Item TEC-001: CFOP 6101 -> 2101 (manual)", "Item TEC-001: NCM 52081200 -> 52081100 (manual)". Comentário "2 campo(s) ajustado(s): 0 conforme regra cadastrada e 2 manualmente". `effective_cfop` 2101. `sobrepoeRegra true`, `conflito null` (MR-RN-21). 2 eventos `CORRIGIDO`; 1 linha `MANUALLY_RECTIFIED` |
| CT-03 | Item 2: CST do ICMS 41 → 40 e CST do PIS 04 → 06 | 200; XML com `ICMS40/CST` 40 e `PISNT/CST` 06; `vICMS`, `vPIS`, `vProd` iguais ao original (bytes dos valores intactos) |
| CT-04 | Item 1: CST do ICMS 00 → 60 | 400 `field.not.writable`, `opcoes ["00"]`; nada gravado (`versao` segue 1) |
| CT-05 | Item 1: alíquota do ICMS 12,00 → 18,00 | 400 `field.not.writable`, `opcoes []` (MR-RN-04); `vBC 1.000,00 × 18% = 180,00 ≠ vICMS 120,00` é o motivo |
| CT-06 | Validações | CFOP "1101" (nota interestadual) → 400 `value.invalid`; NCM "5208110" → 400; CEST "12345" → 400; CFOP 2101 de novo no item 1 → 400 `same.value`; motivo "curto" → 400 `reason.required`; item 9 → 404 `item.not.found`; mesma alteração repetida no corpo → 400 |
| CT-07 | "Segurar" o valor emitido: nota sem manual, regra 2102 já aplicada; manual CFOP = 6101 | 200; XML com 6101 (a regra é pulada nesse campo); a correção manual não entra na lista (igual ao original); se nada mais muda, ponteiro limpo e `RECTIFICATION_REVERTED`; `effective_cfop` 6101; a rotina seguinte mantém 6101 |
| CT-08 | **Regra × manual:** depois do CT-02, a regra de TEC-001 é editada para CFOP 1556 (na nota: 2556) | Listener retifica: XML segue 2101; GET: CFOP `regra 2556`, `conflito {valorRegra "2556", regraAtualizadaEm ...}`; `conflitos 1`; conferência com `RULE_MANUAL_CONFLICT` "CFOP corrigido manualmente para 2101; a regra do produto agora diz 2556"; o NCM (a regra não fixa) sem conflito |
| CT-09 | Resolver CT-08 com `MANTER_MANUAL` | 200, `versao +1`, conflito some, **nenhum arquivo novo** (impressão digital igual), evento `CONFLITO_MANTIDO`. Nova edição da regra → conflito volta |
| CT-10 | Resolver CT-08 com `USAR_REGRA` | XML novo com CFOP 2556, NCM 52081100 (manual continua); `effective_cfop` 2556; evento `CONFLITO_REGRA` (antes 2101, depois 2556) |
| CT-11 | Regra excluída depois do CT-02 | Sem conflito; XML segue 2101 e 52081100; nada é apagado |
| CT-12 | **Desfazer** o CFOP do item 1 (CT-02) | CFOP volta a 2102 (regra); NCM manual mantido; evento `DESFEITO` (antes 2101, depois 2102). Desfazer tudo numa nota sem regra: ponteiro nulo, `RECTIFICATION_REVERTED` + `MANUAL_RECTIFICATION_REVERTED`, `effective_cfop` = emitido |
| CT-13 | **Aplicar na regra** (item 2), sem regra para TEC-002 | Só CST do PIS 06: 400 `rule.cfop.required` (`numeroItem 2`), nada gravado. CST do PIS 06 + CFOP 2102: regra criada com empresa, TEC-002, fornecedor 11222333000181, `cfop_correto 2102`, `cst_pis 06`, observação "Criada a partir da retificação manual da NF 1234/1 em 30/12/2026"; listener corrige as outras notas de TEC-002 do fornecedor dentro da janela; esta nota sem conflito |
| CT-14 | Aplicar na regra existente de TEC-001 só com o NCM corrigido | A regra ganha `ncm_correto 52081100`; `cfop_correto 1102` e demais campos intactos |
| CT-15 | Aplicar na regra sem `FISCAL_RULES_MANAGE` | 403 `rule.forbidden`; nem a nota nem a regra mudam |
| CT-16 | **Fronteira** (nota de PE): item 2 corrigido manualmente de 6102 para 2551 | O relatório do mês mostra "CFOP 6102 → 2551 · retificado", `cfopOrigem RECTIFIED`, tratamento pelo 2551 |
| CT-17 | **Domínio XML** com CT-16 | O item 2 sai com CFOP 6551 (espelho de 2551), o arquivo base é o retificado mais recente, a XES-RN-10 passa (CFOP do arquivo = `effective_cfop`), `_memoria-cfop-espelho.csv` com `cfop_retificado 2551` |
| CT-18 | **Apuração** com CT-02 | O total do CFOP 2101 inclui vProd 1.000,00 do item 1 e o de 2102 não o inclui (o mesmo efeito da retificação por regra) |
| CT-19 | **Concorrência**: Fiscal Um e Fiscal Dois enviam PUT com `versao 1` ao mesmo tempo, em instâncias diferentes | Um 200 (`versao 2`); o outro 409 `version.conflict`, `versaoAtual 2`; uma linha por campo em `..._fields` |
| CT-20 | **Concorrência com a rotina**: a rotina retifica a nota numa instância enquanto o Fiscal Um salva o CFOP manual na outra | Com qualquer ordem, o estado final tem o CFOP manual no XML e no `effective_cfop`; nenhuma correção manual perdida |
| CT-21 | **Idempotência**: duas rodadas da rotina depois do CT-02 | Nenhum arquivo nem `RECTIFIED` novo |
| CT-22 | **Isolamento** | Usuário do escritório B em qualquer rota com a nota de A → 404 `error.entity.not.found`, corpo sem dado; FISCAL de A sem a empresa na carteira → 404 |
| CT-23 | Permissão | Só `INVOICES_VIEW`: GETs 200, PUT/POSTs 403 |
| CT-24 | **Escritório bloqueado** | GETs 200 com os manuais; PUT e POSTs 403 `error.firm.access.blocked` |
| CT-25 | **Feature desligada** depois do CT-02 | PUT 404 `disabled`; GET 200 com `podeEditar false`, `motivoNaoEditavel DESLIGADA`; a rotina mantém 2101 |
| CT-26 | **Fuso e virada de mês** | Correção salva em 31/12/2026 23:30 de Recife (01/01/2027 02:30 UTC): `corrigidoEm` "2026-12-31T23:30:00-03:00", histórico "31/12/2026 23:30"; comentário do XML com a hora de Recife; a nota continua na apuração de 2026-12 (pela emissão; a correção não muda o período) |
| CT-27 | Regressão sem nenhum manual | Retificação por regra, rotina, listener, `effective_cfop`, Fronteira e Domínio idênticos aos de antes (suíte existente da retificação passa sem mudança de expectativa) |
| CT-28 | Desempenho | Conferência de um mês da maior empresa da homologação no máximo 5% mais lenta (uma consulta por lote); GET da nota com 100 itens abaixo de 1 s (uma leitura do S3) |

## 12. Tarefas por agente

Contrato fechado na seção 6: **back e front em paralelo.**

| Tarefa | Agente | Entrega |
|---|---|---|
| **B-01** | dev-backend-taxify | Migration (acima de V91_98): três tabelas, enum `InvoiceAuditStatus`, seed da chave; entidades e repositórios; trava native do documento (`FOR UPDATE`) |
| **B-02** | dev-backend-taxify | Montagem única (MR-RN-10 a 15): `FiscalXmlRectificationService` passa a travar a nota, ler os manuais, pular os campos manuais em `applyRules`/`TaxCodeRectifier`, aplicar os manuais (com a mesma checagem de grupo, extraída do `TaxCodeRectifier` para ser usada também na validação), lista com " (manual)", comentário, impressão digital, `refreshEffectiveCfops` com o manual vencendo. Testes CT-02, CT-03, CT-05, CT-07, CT-10 a CT-12, CT-20, CT-21, CT-27 |
| **B-03** | dev-backend-taxify | `ManualRectificationService` + rotas (seção 6): GET com editabilidade por campo (lê o original), PUT tudo ou nada (MR-RN-03 a 08), desfazer, conflitos (MR-RN-20 a 24), histórico, versão, erros e mensagens pt, chave/variável, logs. Testes CT-01, CT-04, CT-06, CT-08, CT-09, CT-19, CT-22 a CT-26 |
| **B-04** | dev-backend-taxify | Aplicar na regra (MR-RN-28/29) pelo serviço de regra existente, na mesma transação. Testes CT-13 a CT-15 |
| **B-05** | dev-backend-taxify | Conferência (`ProductRuleCheck` com MR-RN-25 e o achado `RULE_MANUAL_CONFLICT`, carga por lote), campos aditivos em `/produtos` e na lista (6.4), bloqueio de status de sistema no registro manual de auditoria. Testes CT-08 (conferência), CT-16 a CT-18, CT-28 |
| **F-01** | dev-frontend-taxify | Modelos e serviço (6.6) |
| **F-02** | dev-frontend-taxify | `invoice-detail`: botão "Corrigir itens" (com `podeEditar`); modo de edição na tabela de itens: por item, os campos da MR-RN-02 com emitido, regra, efetivo e editor (texto para CFOP/NCM/CEST/cClassTrib, lista com `opcoes` para CST/CSOSN/origem, campo travado com `motivoNaoEditavel` no tooltip); selos "corrigido manualmente" e "sobrepõe a regra"; motivo obrigatório com contador 10-500; por item, "Aplicar também às próximas notas deste produto" (só com `podeAplicarNaRegra`) com a confirmação da MR-RN-29; "Desfazer" por campo e "Desfazer todas as correções" (com motivo); tratar 409 `version.conflict` (mensagem e recarregar), 400 por campo (marcar o campo) |
| **F-03** | dev-frontend-taxify | Conflitos: aviso no topo da nota, marca no campo ("A regra agora diz 2556"), botões "Manter minha correção" / "Usar a regra" com motivo; selo "corrigida manualmente" e "conflito" na lista de notas; aba Auditoria com o histórico por campo (`/historico`, horário de Recife). Escritório bloqueado e só `INVOICES_VIEW`: tudo visível, sem botões |
| **Q-01** | qa-taxify | CT-01 a CT-28 por HTTP real (CT-19/20 com requisições paralelas e a rotina rodando), XML retificado aberto e comparado com o original (valores intactos), Fronteira e Domínio conferidos, telas no Chrome headless (edição, conflito, somente leitura) |

## 13. Riscos, go-live e fora do escopo

- **R-01 XML sem assinatura válida.** Como na retificação por regra: o arquivo avisa no comentário; a correção perante o fisco continua com o emissor. A exportação para o Domínio já aceita esse risco (decisão de 10/12).
- **R-02 Correção manual esquecida.** Uma nota segurada manualmente (CT-07) não recebe regra nova; mitigação: o conflito aparece quando a regra muda (MR-RN-22) e a lista mostra o selo.
- **R-03 Mexe no núcleo da retificação.** A montagem por regra muda de código (trava e leitura dos manuais). Mitigação: CT-27 (regressão), suíte completa antes da 1ª revisão e do deploy, variável desligada.
- **R-04 Trava do documento.** A rotina passa a travar cada nota que retifica; a espera é curta (uma nota por transação). Se o dev medir contenção na homologação, reduzir a trava à montagem.
- **Go-live:** esteira normal; suíte completa (mudança transversal); backup antes (migration); ligar na EC2 com aprovação do Tony; paralelo de janeiro na CS Hub com o Fiscal conferindo as notas corrigidas contra a planilha.
- **Fora do escopo:** editar valores, bases, alíquotas (P-01) e CST de IBS/CBS (P-02); inserir tag ou trocar grupo do XML; correção em lote de várias notas; NFC-e, CT-e, NFS-e e nota própria (CC-e); validação contra as tabelas oficiais de CFOP/NCM/cClassTrib; reassinar o XML; DANFE com marca por campo (o DANFE segue a regra que a master tem hoje para nota retificada).

## 14. Perguntas em aberto

Nenhuma bloqueia o dev; todas têm padrão seguro. P-01 e P-02 contrariam em parte o pedido e devem ser confirmadas pelo Tony antes de ligar.

| P | Pergunta | Opções | Recomendação | Impacto se for diferente |
|---|---|---|---|---|
| P-01 | Alíquotas (ICMS, IPI, PIS, COFINS) editáveis? O pedido as inclui, mas também proíbe editar valores, e o XML autorizado tem `v = vBC × p` | (a) não editáveis na fase 1; (b) editáveis só no Taxify (conferência e trilha), sem ir para o XML; (c) escrever `p` no XML sem mudar `v` | **(a)**: nunca gera XML incoerente para o Domínio; a divergência de alíquota já se trata na conferência | (b) campo novo "alíquota de escrituração" que não chega ao Domínio e contraria "tudo com a versão nova"; (c) XML com base × alíquota ≠ valor. Em ambos, MR-RN-04, CT-05 e o editor mudam; o modelo de dados já comporta |
| P-02 | CST de IBS/CBS editável? | (a) não na fase 1; (b) sim, depois da tabela oficial de CST × grupos (Portal da NF-e, versionada) | **(a)**, como a retificação por regra; (b) entra com a tabela | (b) é uma tarefa nova com fonte oficial, não muda o resto |
| P-03 | "Aplicar às próximas" cria a regra do fornecedor ou a geral do código? | (a) do fornecedor da nota; (b) a geral; (c) o analista escolhe | **(a)**: o código do produto é do fornecedor; a geral pegaria produtos de outro fornecedor com o mesmo código | (c) um seletor a mais no front e um campo no corpo |
| P-04 | Regra nova sem CFOP corrigido: que CFOP vai na regra (`cfop_correto` é obrigatório)? | (a) exigir que o analista corrija o CFOP de entrada; (b) usar o CFOP efetivo do item; (c) usar o espelho de entrada do CFOP do fornecedor | **(a)**: o efetivo de um item não retificado é o CFOP de saída do fornecedor (6102), que não serve de regra de entrada; o espelho (c) seria o Taxify escolhendo CFOP | (b)/(c) tiram o `rule.cfop.required`; (c) precisa de decisão fiscal sobre o espelho |
| P-05 | Severidade do conflito na conferência | (a) `ERROR` (a nota fica divergente até decidir); (b) aviso | **(a)**: o Tony pediu que o analista decida | (b) muda o contador da conferência |
| P-06 | "Aplicar às próximas" corrige também as notas já recebidas na janela (fluxo de hoje)? | (a) sim, como toda regra salva; (b) só notas novas | **(a)**: decisão "regra salva retifica na hora", com o aviso na confirmação | (b) exige uma exceção no listener e contraria a decisão anterior |
| P-07 | Nota de mês com apuração já fechada pode ser corrigida? | (a) pode, como a retificação por regra hoje; (b) bloquear | **(a)**, com o mesmo comportamento da retificação por regra (o dev confirma na master se o fechamento congela algo) | (b) um 409 novo e um motivo a mais em `motivoNaoEditavel` |
