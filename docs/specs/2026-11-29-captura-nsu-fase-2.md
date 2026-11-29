# Captura SIEG por NSU, fase 2: saída do paralelo, rollout, desempenho, erros de leitura e monitoração

> Pedido do Tony de 2026-11-28, depois de ligar o piloto. Escrita pelo po-taxify. Continua a
> [Captura SIEG por NSU](2026-11-27-captura-sieg-nsu.md) (chamada aqui de "spec base"), que segue valendo em tudo que
> não for mudado abaixo. Texto em português; identificadores em inglês. Prefixo desta spec: `N2`.
>
> Migrations: depois da V90_6 (V90_7 em diante). As V91 a V93 estão reservadas pelas specs da Reforma.
>
> **Atualização de 2026-11-29 (eventos da NFS-e nacional):** a raiz `evento` no namespace
> `http://www.sped.fazenda.gov.br/nfse` (evento da NFS-e nacional, leiaute `evento_v1.00.xsd`/`tiposEventos_v1.00.xsd`)
> deixa de ser `NFSE_UNPARSED`: o `FiscalXmlEnvelopeReader` e o `FiscalEventParser` leem `infPedReg/chNFSe`,
> `CNPJAutor`/`CPFAutor`, `dhEvento` e o tipo do grupo `eNNNNNN`, e o evento segue a NSU-RN-03/23/36 e a FD-RN-07 como os
> de NF-e/CT-e (vira `FiscalDocumentEvent`; o cancelamento 101101 e o 105102 cancelam a NFS-e, o mesmo conjunto da RN-16
> do ADN; o que chega antes da nota é ligado quando ela chega). Sem chave = `EVENT_WITHOUT_KEY`. O `VERSION` do leitor
> **não** sobe (subir dispararia o reprocesso automático de todas as falhas abertas); as linhas antigas saem pelo
> reprocesso da plataforma com `ids` (N2-RN-32).

## 0. Status e decisões

| Item | Situação |
|---|---|
| Paralelo que **não termina sozinho** (N2-RN-01 a 03) | **Depende do Tony (P-N2-01, BLOQUEIA a B-N2-01).** É urgente: hoje o código encerra o paralelo do CS Hub sozinho em **29/12/2026** (seção 1.2). Até a B-N2-01 estar em produção, vale o contorno D-N2-01 |
| Critério objetivo de saída (N2-RN-04 a 09) | Pronto para implementar com as recomendações. Os 30 dias do CS Hub já foram decididos (NSU-RN-14). Tolerância (P-N2-13) e dias dos demais escritórios (P-N2-03) com recomendação |
| Credencial do SIEG por escritório (N2-RN-12 a 19) | Pronto para implementar. **A tela e o armazenamento já existem**; faltam a cifra, a validação e a troca de chave segura (seção 1.3). Unicidade da chave (P-N2-05) e volta ao paralelo na troca (P-N2-06) com recomendação |
| Rollout para os outros escritórios (N2-RN-20 a 24) | **Ligar fora do CS Hub depende do Tony (P-N2-03, BLOQUEIA o rollout, não o código)** e dos pré-requisitos da seção 13 |
| Desempenho da primeira carga (N2-RN-25 a 28) | Pronto para implementar: ordem dos escritórios e medição por etapa (P). O pipeline de download (B-N2-10) **só se a medição mostrar ganho** |
| Erros de leitura (N2-RN-29 a 35) | Pronto para implementar |
| Monitoração e alertas (N2-RN-36 a 41) | Pronto, menos a visão **por escritório** no console da plataforma: **P-N2-02 BLOQUEIA a B-N2-04 (parte por escritório) e a F-N2-02**. O e-mail nasce desligado (P-N2-08) |
| Itens que continuam fora (seção 14) | Nada entra agora, salvo dois contadores baratos (N2-RN-42) |
| Regra fiscal | **Nenhuma regra fiscal nova nesta spec.** O critério de saída é de produto e operação |

## 1. Problema, objetivo e o que já existe

### 1.1 Situação do piloto (relato da operação, 29/11/2026 02:18 UTC)

| Medida | Valor |
|---|---|
| Ligado | escritório CS Hub, 28/11/2026 ~23h; orçamento do ciclo 240 s, lote 50, cron 5 min |
| Faixa e progresso | faltavam 323.003 NSUs de 1.220.666; ritmo ~950 NSU/min; fim previsto da primeira carga ~08h UTC de 29/11 |
| Chamadas e documentos | 252 requisições, 12.450 baixados, 9.124 novos, 904 duplicados, 616 sem empresa (descartados em memória), 1.495 anteriores ao mês-limite |
| Gravados via NSU | CT-e 7.960, NF-e 749, NFS-e 417, NFC-e 352 |
| Erros | 25 `parse_errors` (log `capture.nsu.parse.error ... error=UnreadableFiscalXml`), 0 falhas do fluxo, 0 ERROR |
| Limitante | tempo de gravação, não o limite do SIEG (teto 50 lotes/min = 2.500 NSU/min). O relato fala em ~9 lotes/min de gravação; 950 NSU/min dá ~19 lotes/min em média. A medição por etapa (N2-RN-27) tira a dúvida |

### 1.2 O que o código faz hoje (conferido no master em 2026-11-28)

| Ponto | Onde | O que faz | Consequência |
|---|---|---|---|
| Fim do paralelo | `NsuModeService.modeOf` | `parallel_until` no passado = modo `NSU`, **sem aprovação** | Com o paralelo padrão de 30 dias, o CS Hub (ligado em 28/11) passa sozinho a `NSU` em **29/12/2026**, e o modo período deixa de capturar. Contradiz a NSU-RN-14 ("aprovada pelo Tony") |
| Modo `NSU` no agendador de período | `FiscalXmlSyncScheduler.syncAllCompanies` (linha ~244) | Para o escritório em `NSU`, só atende a fila (`recoverBlockedMonths`); não roda `syncCompany` | Param juntos: captura diária de NF-e, varredura de eventos (A2), NFS-e do SIEG e **as contagens `contar-xmls`**. Sem contagem, todo "Sincronizar agora" cai em `COUNT_STALE` |
| Contagem por tipo | `SiegCountXmlsDataDTO` traz `NFe`, `NFCe`, `CTe`, `CFe`, `NFSe`; `SiegDocumentCounts` guarda só `nfe` e `nfse` | As contagens de NFC-e e CT-e já chegam na mesma chamada e são jogadas fora | Oráculo grátis para NFC-e e CT-e no paralelo (N2-RN-06) |
| Comparação do paralelo | `NsuPanelService.comparison` | Tipos `NFE` e `NFCE` | NFS-e fica sem comparação, mas o modo `NSU` desliga a NFS-e do SIEG |
| Eventos | `FiscalDocumentEvent` | Sem coluna de origem | Não dá para comparar eventos por origem; precisa de contador (N2-RN-07) |
| Erro de leitura | `NsuCaptureService.route` + `FiscalXmlEnvelopeReader` | `UNREADABLE` é decidido **antes** da distribuição: o documento pode ser de não cliente. Sete situações diferentes caem no mesmo contador, e o log tem um texto fixo | Não se sabe o tipo dos 25 nem a quem pertencem (seção 7) |
| Agendador do NSU | `NsuCaptureScheduler.runAll` | Escritórios em sequência, cada um com até 240 s | Com dois escritórios em primeira carga, o segundo e os que estão em dia esperam; o tick seguinte é pulado (`capture.nsu.still.running`) |
| Credencial do SIEG | `FirmIntegration.apiKey` (`firm_integrations.api_key`, TEXT), `FirmIntegrationService.saveApiKeyForCurrentFirm`, `PUT /api/v1/integrations/{type}/api-key` (`@AdminOnly(writeOnly)`), tela `taxify-front/.../accounting-firm/firm-integrations` | ADMIN cola a chave e vê só a máscara `••••1234` | **A chave fica em texto puro no banco**, não é validada ao salvar e pode ser trocada com o NSU ligado, o que mistura a sequência de duas contas (N2-RN-17) |
| Cifra | `common/SecretCipher` (AES-GCM, `CERT_ENCRYPTION_KEY`) | Já cifra a senha e o arquivo dos certificados A1 | Reaproveitado para a chave (N2-RN-12) |

### 1.3 Objetivo e medidas

| Objetivo | Medida |
|---|---|
| Desligar o modo período do CS Hub com prova, não por calendário | Relatório diário do critério (N2-RN-04) com 30 dias seguidos aprovados; aprovação gravada com quem e quando |
| Ligar outros escritórios sem atenção manual | Tempo da plataforma por escritório ligado: < 15 min (cadastro da chave validado + um clique); primeira carga sem atrasar os escritórios em dia (`nsuLag` dos em dia < 15 min em 95% dos ticks) |
| Saber de problema antes do Fiscal | Todo fluxo com falha há mais de 30 min aparece no console; nenhum `parse_error` sem motivo classificado |
| Chave de terceiros protegida | Zero chave em texto puro no banco depois do backfill |

## 2. Reaproveitado

- `capture_stream`, `capture_stream_daily_stats`, `firm_capture_providers`, `provider_rate_slots`, `recovery_tasks` (spec base, V90 a V90_6).
- `NsuPanelService.comparison`/`comparisonKeys` e as rotas `/capture-panel/nsu-comparison` (detalhe por chave, só para o escritório).
- `PUT/GET /platform/firms/{id}/capture-providers` e o componente `platform-firms/capture-mode` (F-NSU-02).
- `FirmIntegrationService`, `PUT /integrations/{type}/api-key` e a tela de Integrações.
- `SecretCipher`, `routine_runs` (reserva de rotina entre instâncias), `RoutineGate` (bloqueio), o envio pelo SES.
- `SiegNsuProvider.range` (`consultar-nsu`) para validar a chave sem custo relevante.

## 3. Usuários e cenário

| Perfil | O que muda |
|---|---|
| Plataforma (Tony) | Vê o critério de saída de cada escritório em paralelo, aprova a saída, liga escritórios novos, vê a saúde de cada fluxo (P-N2-02) e os erros de leitura, e manda reprocessar |
| ADMIN do escritório | Cadastra e troca a chave do SIEG com validação na hora; vê no painel a saúde do fluxo, a primeira carga e o relatório do paralelo do próprio escritório, com as chaves |
| FISCAL | Vê a saúde do canal SIEG no painel (como hoje vê o modo e o atraso); não vê o relatório do paralelo do escritório inteiro (é do ADMIN) |
| Escritório bloqueado | Fluxo parado (NSU-RN-18). O dia não conta nem zera a sequência do critério (N2-RN-08). Troca de chave segue a regra de escrita de hoje para escritório bloqueado |
| Teste grátis | Sem trava técnica. Recomendação: no rollout da fase 2, só escritórios pagantes (P-N2-10) |

Frequência: critério uma vez por dia (06:30 Recife); saúde calculada a cada leitura; alerta por e-mail uma vez por dia.

## 4. Histórias

- Como plataforma, quero ver por escritório se o paralelo está pronto para acabar, com os números de cada verificação,
  para aprovar a saída do modo período com prova.
- Como plataforma, quero que o paralelo nunca termine sozinho, para não perder captura por um prazo vencido.
- Como ADMIN, quero colar a chave do SIEG e saber na hora se ela funciona, para não descobrir dias depois que nada chegou.
- Como ADMIN, quero ter certeza de que a chave do SIEG não fica legível no banco do Taxify.
- Como plataforma, quero ligar escritórios novos sem que a primeira carga de um atrase os outros.
- Como plataforma, quero saber de que tipo são os documentos que o Taxify não conseguiu ler e reprocessá-los depois da
  correção, sem guardar o conteúdo deles.
- Como plataforma, quero um alerta quando um fluxo ficar parado, falhar seguido ou parar de ler documentos.

## 5. Regras de negócio

### 5.1 Fim do paralelo e desligamento do modo período

| RN | Regra |
|---|---|
| **N2-RN-01 Paralelo sem fim automático** (P-N2-01) | O modo efetivo passa a ser: `PERIOD` (sem linha, linha desligada ou `TAXIFY_SIEG_NSU_ENABLED=false`); `PARALLEL` (linha ligada e **sem aprovação de saída**); `NSU` (linha ligada **com** `parallel_exit_approved_at`). `parallel_until` deixa de decidir o modo e vira a **data-alvo** mostrada no console. Passar da data-alvo sem aprovação mantém `PARALLEL` e marca `overdue = true` |
| **N2-RN-02 Aprovação** | Só `@PlatformAdminOnly` aprova (o Tony, NSU-RN-14). Tipos: `CRITERIA_MET` (só com `ready = true`, N2-RN-08), `OVERRIDE` (sem `ready`, com motivo da lista fechada `EXPLAINED_READ_FAILURE`, `EXPLAINED_NEW_COMPANY`, `EXPLAINED_PROVIDER_COUNT`, `OTHER`; nunca texto livre, que poderia levar dado de cliente) e `DIRECT` (o `PUT` com `parallel: false` de hoje, que liga sem paralelo e conta como aprovação). Grava `parallel_exit_approved_at` (UTC), `parallel_exit_approved_by` (login), `parallel_exit_kind`, `parallel_exit_reason` e `parallel_exit_snapshot` (o resumo do critério do dia, só contagens). Aprovar duas vezes: a segunda devolve o estado atual sem mudar (idempotente). Duas instâncias: `UPDATE ... WHERE parallel_exit_approved_at IS NULL`; a que afetar 0 linhas relê e devolve o mesmo estado |
| **N2-RN-03 Voltar ao paralelo** | `PUT /capture-providers` com `mode=NSU` e `parallelUntil` ≥ hoje numa linha já aprovada **limpa a aprovação** (volta a `PARALLEL`) e zera a sequência do critério. `mode=PERIOD` desliga como hoje e também limpa a aprovação. Migração das linhas existentes: ligada com `parallel_until` nulo → `DIRECT` com `approved_at` = `valid_from` 00:00 Recife; ligada com `parallel_until` < hoje → `DIRECT` (manter o que já está em produção; no master de hoje nenhuma linha está assim, a migration só cobre o caso); as demais, sem aprovação |
| **N2-RN-10 O que o modo `NSU` desliga, por escritório** | Igual à NSU-RN-15 (já implementado em `FiscalXmlSyncScheduler`): para o escritório em `NSU` o agendador de período não roda a captura diária de NF-e, a varredura de eventos nem a NFS-e do SIEG e **só atende a fila** (`recovery_tasks`: `BLOCKED_RECOVERY`, `NSU_GAP`, `NEW_COMPANY`, `MANUAL_PERIOD`). As contagens `contar-xmls` param junto, salvo a sentinela (N2-RN-11). ADN e SEFAZ DF-e não mudam |
| **N2-RN-10a "Buscar no SIEG" manual** (telas de NF-e e NFS-e) | Continua, para qualquer mês, e no modo `NSU` **sempre vira pedido na fila** (pré-requisito `TAXIFY_CAPTURE_PERIOD_QUEUE_ENABLED=true` e F-NSU-03 em produção antes da primeira saída de paralelo). Para mês dentro do alcance do NSU (NSU-RN-13), a tarefa **conta antes e só baixa se houver falta** (CP-RN-15); a B-N2-11 confere se a tarefa da fila já faz isso e, se não fizer, implementa. A tela mostra, para mês do alcance: "Este mês chega sozinho pelo NSU; o pedido só baixa o que faltar" |
| **N2-RN-10b "Sincronizar agora"** | Sem mudança de contrato (NSU-RN-27). No modo `NSU` sem sentinela, a contagem fica velha e o resultado é `QUEUED`/`COUNT_STALE` depois do ciclo do NSU; a fila conta e só baixa o que faltar. Com a sentinela, volta a dar `RESOLVED_BY_NSU` quando a contagem tem até 60 min |
| **N2-RN-10c Painel no modo `NSU`** | As colunas de contagem do SIEG do painel mostram a idade da última contagem; sem contagem há mais de 48 h, mostram "Sem contagem (captura pelo NSU)" em vez de "falta", e a empresa não vira "Com erro" por isso |
| **N2-RN-11 Sentinela de contagem** (P-N2-07) | Com `TAXIFY_SIEG_NSU_SENTINEL_COUNT_ENABLED=true`, o agendador de período, para o escritório em `NSU`, faz só o `contar-xmls` (faixa `PERIOD_COUNT`, 5/min por chave) da empresa, lado a lado, do mês corrente e, até o dia 10 de Recife, do mês anterior; a empresa mais antiga de contagem primeiro, no máximo uma vez por empresa, lado e mês a cada 24 h. Nunca baixa. Conta: 300 empresas × 2 lados × 2 meses = 1.200 chamadas ÷ 5/min = 4 h por dia de faixa; 5.000 empresas = 20.000 ÷ 5 = 66 h, ou seja, cada empresa é contada a cada ~3 dias (aceitável: a sentinela é sinal, não captura) |

### 5.2 Critério objetivo de saída

Avaliado por escritório em `PARALLEL`, uma vez por dia, pela rotina `nsu-parallel-check` (N2-RN-09). **Janela:** os meses
do alcance do NSU no dia (do mês-limite ao corrente, NSU-RN-13). **Corte:** só documentos vistos pela primeira vez
(`fiscal_document_sources.created_date`) antes de `início da rodada − 24 h`, para dar tempo ao NSU.

| RN | Verificação | Passa quando | Tolerância recomendada (P-N2-13) |
|---|---|---|---|
| **N2-RN-04 C1, só no período** | Documentos (empresa, chave) com origem `SIEG`/`PERIOD` e **sem** `SIEG`/`NSU`, por empresa, tipo (`NFE`, `NFCE`, **`NFSE`**, novo) e lado. Fora da conta: empresa criada depois do `valid_from` do NSU, para documentos emitidos antes da criação (vêm pela tarefa `NEW_COMPANY`, NSU-RN-13) | soma = 0 | 0. Exceção só por `OVERRIDE` |
| **N2-RN-05 C2, contagem do SIEG** | Para cada empresa, lado e mês da janela com contagem de até 24 h (mês fechado: a última contagem feita depois do fim do mês): `falta = provider_total − known_gap − entregues_pelo_NSU`. Tipos: `NFE` sempre; `NFCE` quando houver contagem (N2-RN-06); `CTE` só informativo (P-N2-09) | soma das faltas > 0 = reprova. Linha sem contagem recente = "sem dado", não reprova, mas conta em `countsMissing` | 0 |
| **N2-RN-06 Contagens de NFC-e e CT-e** | O `contar-xmls` já devolve `NFCe` e `CTe` (`SiegCountXmlsDataDTO`). Passam a ser gravados em `capture_period_counts` com `document_type` `NFCE` e `CTE`, na mesma chamada (custo zero no SIEG). As consultas atuais de falta do painel e do "Sincronizar agora" continuam lendo só `NFE`/`NFSE` | — | — |
| **N2-RN-07 C3, eventos** | Contador novo `period_events_found` no `capture_stream_daily_stats` do fluxo do escritório: eventos **novos** gravados pela varredura do modo período (A2) para empresas do escritório, com `dhEvento` mais de 24 h antes da gravação. Se o NSU traz os eventos, a varredura não acha nada novo | soma do dia = 0 | 0 |
| **N2-RN-07a C4, saúde do fluxo** | No dia avaliado: primeira carga terminada (`first_load_done_at` preenchido); nenhum `NSU_GAP` sem tarefa de recuperação concluída; `failure_code` nulo na hora da rodada; no máximo 11 falhas seguidas no dia (1 h); erros de leitura em `PENDING` com mais de 48 h = 0 e em `STILL_FAILING` = 0 (N2-RN-33) | tudo verdadeiro | — |
| **N2-RN-07b C5, em dia** | `ticks_up_to_date ÷ ticks` do dia (contadores novos, N2-RN-42) ≥ 95%, sem contar os dias da primeira carga | ≥ 95% | meta da spec base (< 15 min em 95% dos ticks) |
| **N2-RN-08 Sequência e prontidão** | O dia passa se C1 a C5 passam. `streakDays` = dias seguidos aprovados até o último. Dia com escritório bloqueado ou sem rodada (rotina desligada, falha da rotina) = `SKIPPED`: não soma nem zera. `ready = streakDays ≥ requiredDays` **e** a sequência atravessa pelo menos uma virada de mês (P-N2-11). `requiredDays`: 30 para o CS Hub (NSU-RN-14, decidido); para os demais, `TAXIFY_SIEG_NSU_EXIT_REQUIRED_DAYS` (P-N2-03) | — | — |
| **N2-RN-09 Rotina do critério** | Cron `TAXIFY_SIEG_NSU_PARALLEL_CHECK_CRON` (padrão `0 30 6 * * *`, Recife), chave `TAXIFY_SIEG_NSU_PARALLEL_CHECK_ENABLED` (padrão `true`: só lê dados do Taxify, não chama o SIEG). Reserva em `routine_runs` (`nsu-parallel-check`, por dia), a outra instância não roda. Uma linha por escritório e dia em `nsu_parallel_checks` (upsert pela chave única), então rodar de novo no mesmo dia substitui. Consultas por escritório em lote (empresas do escritório de uma vez), sem N+1; a consulta de C1 usa os índices de `fiscal_document_sources (document_id, source, retrieval_mode)` e `fiscal_documents (company_id, document_type, issue_date)`. Também pode ser disparada pela plataforma para um escritório (`POST .../parallel-check/run`), na fila e não na requisição |

### 5.3 Credencial do SIEG por escritório

| RN | Regra |
|---|---|
| **N2-RN-12 Onde cadastra** | Já existe: Escritório > Integrações, cartão SIEG, só ADMIN (`PUT /api/v1/integrations/SIEG/api-key`); a resposta e o `GET` mostram só `apiKeyHint`. Fica como está, com os acréscimos abaixo. Cada escritório usa a própria conta e chave (P-NSU-01). O JWT do integrador continua um só, da plataforma (NSU-RN-20) |
| **N2-RN-13 Cifra em repouso** | Com `TAXIFY_INTEGRATION_KEY_ENCRYPTION_ENABLED=true`, `firm_integrations.api_key` é gravado como `enc:v1:` + base64 do `SecretCipher.encryptText` (AES-GCM, chave `CERT_ENCRYPTION_KEY`, a mesma dos certificados, P-N2-04). A leitura (`getApiKey`, `findConfigured`, máscara) decifra; valor sem o prefixo é lido como texto (compatível). Vale para `SIEG` e `ACESSORIAS` (mesma coluna). Os tokens da Conta Azul ficam fora (seção 14). Sem `CERT_ENCRYPTION_KEY` com a variável ligada: a aplicação **não sobe** (falha na partida com a mensagem do `SecretCipher`), para nunca gravar texto puro achando que cifrou |
| **N2-RN-14 Backfill** | Na subida e uma vez por dia, reservado em `routine_runs` (`firm-integration-encrypt`): cifra as linhas com chave sem prefixo, em lotes de 100 por id, `UPDATE ... WHERE id = :id AND api_key = :plain` (idempotente e seguro com duas instâncias). Log só `encrypted`, `alreadyEncrypted`, `durationMs`. Perder a `CERT_ENCRYPTION_KEY` = os escritórios colam a chave de novo (o mesmo efeito que já existe para os certificados) |
| **N2-RN-15 Impressão digital** | Ao gravar, `api_key_fingerprint` = HMAC-SHA256 da chave sem espaços nas pontas, com a `CERT_ENCRYPTION_KEY`, em hexadecimal (64). Serve para detectar troca de chave (N2-RN-17) e chave repetida (N2-RN-16) sem decifrar. O backfill preenche as linhas antigas |
| **N2-RN-16 Chave em uso em outro escritório** (P-N2-05) | A mesma chave do SIEG não pode estar em dois escritórios: 409 `error.integration.api.key.in.use`. Motivo: a conta do SIEG traz documentos de todos os CNPJs que ela monitora, e um segundo escritório com a mesma chave receberia documentos das empresas que ele também cadastrou. Índice único `uk_firm_integration_fingerprint (type, api_key_fingerprint)`; a violação na corrida entre duas instâncias vira o mesmo 409 |
| **N2-RN-16a Validação ao salvar** | Com `TAXIFY_INTEGRATION_KEY_VALIDATION_ENABLED=true`, salvar a chave do SIEG chama `consultar-nsu` com a chave nova (fora de transação, timeout de 10 s, faixa `NSU_RANGE` da chave). Resultado: `IsSuccess = true` → grava com `validation = VALID`, `validatedAt` e `providerDocuments = UltimoNsu − PrimeiroNsu + 1` (aproximação dos documentos da conta nos 90 dias); 401/403 → **não grava**, 422 `error.integration.sieg.key.invalid`; 5xx, timeout ou sem vaga na faixa → grava com `validation = UNVERIFIED` e responde 200 com o aviso. O texto do SIEG nunca é gravado nem mostrado (NSU-RN-20). Chave vazia = remover, como hoje (sem validação) |
| **N2-RN-17 Troca de chave com o NSU ligado** (P-N2-06) | Se a impressão digital da chave lida no ciclo for diferente de `capture_stream.credential_fingerprint`, o ciclo **zera o fluxo** antes de qualquer lote: `cursor_value`, a faixa e a busca vão a nulo, grava `warning_code = CREDENTIAL_CHANGED` (código novo da lista do NSU-RN-21) e a nova impressão digital, e a primeira carga roda de novo pela busca binária (NSU-RN-22). Erros de leitura do fluxo antigo vão para `EXPIRED`. Se o escritório estava em `NSU`, **volta a `PARALLEL`** (limpa a aprovação, data-alvo = hoje + `TAXIFY_SIEG_NSU_PARALLEL_DAYS`) e gera alerta. Na tela, trocar a chave com NSU ligado pede confirmação: "A captura vai recomeçar a primeira carga com a conta nova." Primeira gravação da impressão digital num fluxo antigo (sem valor) não zera nada |
| **N2-RN-18 Sem credencial** | (a) Ligar o NSU (`PUT` com `mode=NSU`) num escritório sem chave do SIEG: 409 `error.capture.nsu.credential.missing`; com chave `INVALID` na última validação: 409 `error.capture.nsu.credential.invalid`; `UNVERIFIED` liga, com `credentialWarning: "UNVERIFIED"` na resposta. (b) Chave removida com o NSU ligado: o ciclo registra `CREDENTIAL_MISSING` (já existe), o cursor fica parado, a saúde vai a `CRITICAL` e o painel do escritório diz "Sem chave do SIEG: informe em Escritório > Integrações". O modo período também para (já depende da chave). SEFAZ e ADN seguem pelo certificado. (c) 401/403 no ciclo (`PROVIDER_AUTH_FAILED`) marca `validation = INVALID` na integração e mostra a mesma mensagem no painel |
| **N2-RN-19 Plano** | O NSU só distribui para empresas com `SIEG_INTEGRATION` no plano vigente (já é assim). Escritório sem nenhuma empresa com o serviço: o fluxo roda e descarta tudo como `unmatched`; a plataforma não deve ligar (o console avisa "nenhuma empresa com SIEG no plano") |

### 5.4 Rollout

| RN | Regra |
|---|---|
| **N2-RN-20 Quem liga** | Só a plataforma, escritório a escritório, pelo console (como hoje). Ligar automático para escritório novo fica para a fase 3 (seção 14) |
| **N2-RN-21 Pré-requisitos por escritório** (o console mostra cada um e não deixa ligar sem os marcados com *) | *chave do SIEG `VALID` ou `UNVERIFIED` (N2-RN-18); *escritório não bloqueado; *aceite da versão nova dos termos (NSU-RN-38) pelo ADMIN; pelo menos uma empresa ativa com `SIEG_INTEGRATION`; estimativa da primeira carga (`providerDocuments`, N2-RN-16a) |
| **N2-RN-22 Ordem recomendada** (P-N2-03) | (1) CS Hub com 14 dias seguidos aprovados no critério (sem esperar os 30); (2) escritórios pagantes com chave validada, do **menor** `providerDocuments` para o maior, um por vez até o primeiro terminar a primeira carga sem alerta; (3) depois, até 3 por semana. Todos começam em `PARALLEL` |
| **N2-RN-23 Limite por escritório** | O SIEG limita por chave (NSU-RN-11 e 29), e cada escritório tem a própria: um não consome a vazão do outro. Os tetos do Taxify continuam por chave (`TAXIFY_SIEG_NSU_BATCH_PER_MINUTE` etc.). O que é compartilhado é o servidor; por isso a primeira carga é limitada por instância (N2-RN-25). **Pré-requisito global:** `TAXIFY_SIEG_PERIOD_CREDENTIAL_LIMITER_ENABLED=true` antes do segundo escritório com chave própria (senão o limitador em memória de 2/min do modo período é dividido entre todos) |
| **N2-RN-24 Paralelo dos demais** | Mesmo critério da seção 5.2, com `requiredDays` = `TAXIFY_SIEG_NSU_EXIT_REQUIRED_DAYS` (recomendação: 15, com virada de mês) |

### 5.5 Desempenho da primeira carga

**Conta:** o volume diário de uma conta como a do CS Hub (~7,2 mil NSUs/dia) é processado em ~8 min por dia ao ritmo
medido (7.200 ÷ 950). O tempo só pesa na **primeira carga** (o CS Hub levou ~9 h para ~1,2 milhão de NSUs da faixa,
uma vez só) e quando várias primeiras cargas coincidem no rollout. Por isso a fase 2 resolve primeiro a convivência
entre escritórios e mede antes de mexer na gravação. **Lote maior não existe:** o SIEG aceita no máximo 50 NSUs por lote.

| RN | Regra |
|---|---|
| **N2-RN-25 Ordem do tick e uma primeira carga por instância** | `runAll` ordena os escritórios: primeiro os **em dia** (`lagNsu` ≤ `densidade × 1 dia`), por `lagNsu` crescente; depois os em primeira carga ou atrasados. No máximo `TAXIFY_SIEG_NSU_FIRST_LOADS_PER_INSTANCE` (padrão 1) escritório atrasado por tick por instância; os demais ficam `FIRST_LOAD_WAITING` (saúde, N2-RN-37). Com duas instâncias, cada uma pega um escritório atrasado diferente (a reserva do fluxo, NSU-RN-08, já impede os dois no mesmo). Escritório em dia nunca espera um em primeira carga |
| **N2-RN-26 Prazo duro do tick** | O ciclo de cada escritório termina no que vier antes: o orçamento (`TAXIFY_SIEG_NSU_TICK_BUDGET_SECONDS`) ou `início do tick + TAXIFY_SIEG_NSU_TICK_HARD_DEADLINE_SECONDS` (padrão 270, abaixo dos 300 do cron). Se `runAll` passar dos 300 s, loga `capture.nsu.tick.overrun` com `firms` e `ms`: é o sinal para a variante com escritórios em paralelo (seção 14) |
| **N2-RN-27 Medição por etapa** | A linha `capture.nsu.tick` ganha `downloadMs`, `readMs` (envelope e distribuição), `storeMs` (transação do lote) e `lots`. O fluxo grava `last_cycle_nsus` e `last_cycle_ms` para a estimativa do fim da primeira carga: `fim = agora + lagNsu ÷ (last_cycle_nsus ÷ last_cycle_ms)`, arredondado ao minuto; sem ciclo medido, nulo |
| **N2-RN-28 Pipeline de download** (condicional, B-N2-10) | **Só se** a medição de uma primeira carga mostrar `downloadMs ≥ 25%` do tempo do lote. Com `TAXIFY_SIEG_NSU_PIPELINE_ENABLED=true`, enquanto o lote N grava, uma única tarefa virtual baixa o lote N+1 (fora de transação, mesma faixa de limite). O cursor continua avançando **em ordem e um lote por transação** (NSU-RN-08): se o lote N der conflito, falha ou perder a reserva, o N+1 baixado é descartado sem gravar. Nunca dois lotes do mesmo fluxo gravando ao mesmo tempo. Ganho máximo esperado: a fração do download (~0,9 s por lote no teste real) |

### 5.6 Erros de leitura

| RN | Regra |
|---|---|
| **N2-RN-29 Motivo** | O `FiscalXmlEnvelopeReader` passa a dizer **por que** não leu (lista fechada `ReadFailureReason`): `EMPTY_FILE` (sem bytes), `NOT_XML` (o parser falhou), `UNKNOWN_ROOT` (XML válido de tipo que o leitor não conhece), `EVENT_WITHOUT_KEY` (evento sem `chNFe`/`chCTe`), `EVENT_WITHOUT_DATE`, `DOCUMENT_WITHOUT_DATE` (NF-e, NFC-e, CT-e ou NFS-e sem nenhuma data de referência, NSU-RN-25), `NFSE_UNPARSED` (parece NFS-e, `NfseXml.parse` vazio). Na gravação: `INGESTION_REJECTED` (o documento casou com empresa e a ingestão recusou; vem com o motivo da ingestão, da lista que ela já usa, ou `OTHER`) e `STORE_SKIPPED` (pulado no isolamento do lote, NSU-RN-08/ajustes da revisão). No lote: `NOT_DELIVERED` (NSU que o SIEG não entregou nem pela chamada unitária; pulado na hora, com `nsu` e sem nada do documento, e reconsultado sozinho pelo N2-RN-32; regra no NSU-RN-10 da spec base, revisto em 2026-11-29) |
| **N2-RN-30 O que se guarda** | Uma linha em `capture_read_failures` por documento não lido: `stream_id`, `lot_from`, `lot_to`, `nsu` (quando conhecido: chamada unitária ou nome do arquivo, P-NSU-11), `reason`, `root_element` e `reader_version`. `root_element` é o **nome local do elemento raiz** (ex.: `mdfeProc`, `resNFe`), que é nome de esquema e não dado de cliente; só é gravado se casar com `^[A-Za-z][A-Za-z0-9]{0,39}$`, senão nulo. **Nunca:** conteúdo, trecho, nome do arquivo dentro do ZIP (pode conter a chave), chave de acesso, CNPJ, CPF, valor, mensagem da exceção. Como o erro de leitura acontece antes da distribuição, o documento pode ser de quem não é cliente (P-NSU-09): por isso não se guarda nada dele além disso |
| **N2-RN-31 Na mesma transação** | As linhas de erro do lote entram na transação do `NsuLotWriter.store` (ou do `advanceOnly` no isolamento). Lote desfeito (conflito de cursor, reserva perdida) = linhas desfeitas, sem duplicar quando o lote for refeito |
| **N2-RN-32 Reprocessar** | Gatilhos: (a) a plataforma pede (`POST .../read-failures/reprocess`); (b) automático, com `TAXIFY_SIEG_NSU_READ_FAILURE_AUTO_REPROCESS=true`, para linhas `PENDING`/`STILL_FAILING` com `reader_version` menor que a versão atual do leitor (sobe a cada correção). O pedido só marca `reprocess_requested_at`; quem reprocessa é o ciclo do NSU do escritório, depois dos lotes normais, até `TAXIFY_SIEG_NSU_READ_FAILURE_REPROCESS_PER_TICK` (padrão 5) lotes por tick, com o mesmo fluxo reservado (sem disputa entre instâncias). Para cada linha: sem `nsu`, pede **todos** os NSUs de `lot_from` a `lot_to` pelo endpoint unitário (faixa `NSU_SINGLE`, 300/min; 50 chamadas por lote); com `nsu`, só ele. Cada XML passa de novo pela distribuição e pela gravação normais (idempotente: o que já existe conta `duplicated`, o de não cliente é descartado e contado). Resultado: leu e gravou ou descartou → `RESOLVED`; continua sem ler → `STILL_FAILING` com o `nsu` agora conhecido (uma linha por NSU; a linha do lote fecha); motivo `UNKNOWN_ROOT` com raiz da lista de tipos sem suporte (N2-RN-34) → `IGNORED_TYPE`; `lot_to < provider_first_cursor` → `EXPIRED` (o SIEG guarda 90 dias). Linha `NOT_DELIVERED` (NSU-RN-10 revisto): entra já com `reprocess_requested_at` = pulo + 5 min, sem pedido da plataforma e fora do gatilho (b); só é pega quando `reprocess_requested_at <= agora`; não encontrou → `STILL_FAILING` com a próxima tentativa no dobro da espera, e `EXPIRED` depois de `TAXIFY_SIEG_NSU_MAX_RETRIES` tentativas. Nada disso move o cursor do fluxo |
| **N2-RN-33 Estados** | `PENDING` → `RESOLVED` \| `STILL_FAILING` \| `IGNORED_TYPE` \| `EXPIRED`. `STILL_FAILING` pede análise do dev (com o motivo e a raiz, sem conteúdo) e bloqueia a C4 até ser resolvida ou ignorada por `OVERRIDE`. Retenção: linhas fechadas há mais de 180 dias são apagadas pela limpeza diária do NSU |
| **N2-RN-34 Tipos sem suporte conhecidos** | Lista de raízes que passam a contar `unsupported_other` em vez de erro de leitura (sem reprocessar), mantida no código e aprovada pelo PO quando a classificação dos 25 mostrar o que são (D-N2-02). Hipóteses pela leitura do `FiscalXmlEnvelopeReader`, **a confirmar**: MDF-e (`mdfeProc`), resumos (`resNFe`, `resEvento`) e eventos de NFS-e ou de MDF-e (sem `chNFe`/`chCTe`). Nenhum desses vira documento nesta fase |
| **N2-RN-35 Log** | `capture.nsu.parse.error streamId={} reason={} rootElement={}` no lugar do texto fixo de hoje. `capture.nsu.read.reprocess streamId={} lots={} resolved={} stillFailing={} ignored={} expired={} ms={}` |

### 5.7 Monitoração e alertas

| RN | Regra |
|---|---|
| **N2-RN-36 Campos novos do fluxo** | `consecutive_failures` (soma 1 a cada ciclo com falha, zera no ciclo `DONE`), `last_up_to_date_at` (UTC, cada ciclo que termina com `cursor ≥ provider_last_cursor`), `first_load_done_at` (primeira vez que fica em dia depois de nascer ou ser zerado), `last_cycle_nsus`, `last_cycle_ms`, `credential_fingerprint`. Gravados no mesmo `UPDATE` que já registra sucesso ou falha, com a condição de dono da reserva |
| **N2-RN-37 Saúde** (calculada na leitura, sem rotina nova) | Por fluxo, a pior que se aplicar. **`CRITICAL`:** `failure_code` ∈ {`CREDENTIAL_MISSING`, `PROVIDER_AUTH_FAILED`}; `consecutive_failures` ≥ `TAXIFY_SIEG_NSU_HEALTH_CRITICAL_FAILURES` (6 = 30 min); fora da primeira carga e `agora − last_up_to_date_at` > `TAXIFY_SIEG_NSU_HEALTH_CRITICAL_STALE_MINUTES` (120); `NSU_GAP` sem tarefa de recuperação concluída há mais de 24 h. **`ATTENTION`:** `consecutive_failures` ≥ 2; fora da primeira carga e sem ficar em dia há mais de `TAXIFY_SIEG_NSU_HEALTH_ATTENTION_STALE_MINUTES` (30); erros de leitura `PENDING` há mais de 48 h ou `STILL_FAILING` > 0; `skipped_nsu` do dia > 0; paralelo com `overdue = true` (N2-RN-01); `CREDENTIAL_CHANGED` nas últimas 24 h. **`FIRST_LOAD`:** primeira carga em andamento (informativo, com estimativa); **`FIRST_LOAD_WAITING`:** esperando a vez (N2-RN-25). **`OK`:** o resto. `reasons` lista os códigos que se aplicaram |
| **N2-RN-38 Painel do escritório** | O canal SIEG do `GET /capture-panel` ganha, dentro de `nsu`, `health`, `reasons`, `firstLoad {remainingNsu, estimatedEndAt}` e `readFailuresPending` (só a contagem). ADMIN e FISCAL (dado do fluxo do escritório, igual ao `lagNsu` de hoje). Mensagens em pt para `CREDENTIAL_MISSING`, `PROVIDER_AUTH_FAILED` e `CREDENTIAL_CHANGED` |
| **N2-RN-39 Console da plataforma, por escritório** (P-N2-02) | Lista de fluxos por escritório com nome do escritório, modo, saúde, motivos, atraso, falhas seguidas, contadores do dia, primeira carga, erros de leitura e o critério do paralelo. **Sem empresa, CNPJ de cliente, chave de acesso nem chave do SIEG.** É dado operacional do escritório, que o console já mostra em `GET /platform/firms` (F1-RN-15); a spec base decidiu "só agregados", e o motivo novo para mudar é o rollout: com mais de um escritório, só o agregado não diz qual está com problema |
| **N2-RN-40 Agregado da plataforma** | `GET /platform/capture-panel/nsu` ganha `firmsCritical`, `firmsAttention`, `firmsFirstLoad`, `readFailuresPending` (aditivo) |
| **N2-RN-41 E-mail** (P-N2-08) | Com `TAXIFY_SIEG_NSU_ALERTS_EMAIL_ENABLED=true` e `TAXIFY_PLATFORM_ALERT_EMAILS` preenchido: (a) resumo diário (`TAXIFY_SIEG_NSU_ALERTS_DIGEST_CRON`, padrão `0 30 7 * * *` Recife) só se houver fluxo `CRITICAL` ou `ATTENTION`; (b) aviso imediato na passagem para `CRITICAL`, no máximo um por fluxo, motivo e dia (`capture_stream_alerts`, chave única; insere antes de enviar, e a instância que perder a corrida não envia). Conteúdo: nome do escritório, saúde, códigos e contagens, e o link do console. **Nunca** CNPJ, chave de acesso, valor ou chave do SIEG. Respeita a allowlist e o teto diário do SES (sandbox). Falha de envio: log `capture.nsu.alert.mail.failed` com o código, sem reenvio no mesmo dia |
| **N2-RN-42 Contadores novos** (`capture_stream_daily_stats`) | `ticks`, `ticks_up_to_date` (C5), `period_events_found` (C3), `unsupported_cte_os` (modelo 67, separado de `unsupported_other`, para medir a seção 14), `read_failures_resolved`. Upsert atômico, como os de hoje |

## 6. Contrato da API

Todas as rotas da plataforma: `@PlatformAdminOnly` (403 para os demais, como hoje); escritório inexistente: 404
`error.generic.not.found`. Rotas do escritório: escritório do usuário (`CurrentFirmService`), nunca recebem `firmId`.
Formato de erro único `{timestamp, status, code, message, details}`, campos extras no topo.

### 6.1 Paralelo e saída

| Rota | Quem | Parâmetros | Resposta |
|---|---|---|---|
| `GET /api/v1/platform/firms/{firmId}/capture-providers` (existente) | plataforma | — | `CaptureProvider` com os aditivos abaixo |
| `PUT /api/v1/platform/firms/{firmId}/capture-providers` (existente) | plataforma | como hoje | Como hoje, mais N2-RN-03 (limpa a aprovação) e N2-RN-18 (409 sem chave ou chave inválida). `parallel: false` grava aprovação `DIRECT` |
| `POST /api/v1/platform/firms/{firmId}/capture-providers/parallel-exit` | plataforma | corpo `{kind: "CRITERIA_MET" \| "OVERRIDE", reason?}`; `reason` obrigatório com `OVERRIDE` (lista de N2-RN-02) | 200 `CaptureProvider` (`effectiveMode: "NSU"`). 409 `error.capture.nsu.parallel.not.ready` (`streakDays`, `requiredDays`, `failingChecks`) para `CRITERIA_MET` sem `ready`; 409 `error.capture.nsu.parallel.not.active` (`effectiveMode`) se não está em `PARALLEL` (já aprovado devolve 200 com o estado, idempotente); 400 `error.capture.filter.invalid` (`invalidField` ∈ `kind`, `reason`) |
| `GET /api/v1/platform/firms/{firmId}/capture-providers/parallel-report` | plataforma | `days` (padrão 60, máx. 120) | 200 `ParallelReport` (abaixo). Só contagens |
| `POST /api/v1/platform/firms/{firmId}/capture-providers/parallel-check/run` | plataforma | — | 202 `{queued: true}`; a rodada sai no próximo minuto, reservada como a do cron |
| `GET /api/v1/capture-panel/nsu-parallel` | ADMIN do escritório (FISCAL: 403 `error.access.denied`, o code atual de permissão) | `days` (60, máx. 120) | 200 `ParallelReport` do próprio escritório. O detalhe por empresa e chave continua em `/capture-panel/nsu-comparison` e `/keys` (spec base), que passam a aceitar `documentType=NFSE` |

**Aditivos do `CaptureProvider`:** `parallelExit {approvedAt, approvedBy, kind, reason} | null`, `overdue` (boolean),
`ready` (boolean), `streakDays`, `requiredDays`, `credential {configured, validation, validatedAt, providerDocuments} |
null` (sem a chave nem a máscara), `preconditions [{code, ok}]` com `code` ∈ `CREDENTIAL_OK`, `NOT_BLOCKED`,
`TERMS_ACCEPTED`, `HAS_SIEG_COMPANIES`.

**Implementado na B-N2-01 (onda 1):** `parallelExit {approvedAt (UTC, ISO com offset), approvedBy, kind, reason}`,
`overdue`, `ready`, `streakDays`, `requiredDays` no `CaptureProvider` (GET, PUT e a resposta do `parallel-exit`);
`credential` e `preconditions` ficam para a B-N2-07. Até a B-N2-02, `streakDays = 0` e `ready = false` (só `OVERRIDE`
encerra). `kind = "DIRECT"` no `POST` = 400 (`invalidField = kind`). A sequência recomeça no dia em que a aprovação é
limpa (coluna `parallel_streak_from`, V90_7).

**Implementado na B-N2-02 (onda 1):** `parallel-report` (plataforma) e `/capture-panel/nsu-parallel` (`@AdminOnly`)
como abaixo; `days` fora de 1..120 = 400 `error.capture.filter.invalid` (`invalidField = days`). `onlyPeriodByType` traz
`NFE`, `NFCE`, `NFSE`; `countShortfallByType` só `NFE`, `NFCE`. Os dias pedidos e ainda não rodados (`parallel-check/run`)
não aparecem em `days`. `ready`, `streakDays` e `requiredDays` do `CaptureProvider` vêm da mesma conta. Até a B-N2-03,
`pendingReadFailures = 0`. `countsMissing` conta **empresas** sem contagem de NF-e recente em algum lado e mês. C4 usa o
maior número de falhas seguidas do dia (`capture_stream_daily_stats.max_consecutive_failures`). Os contadores do dia
(C3, C4, C5) são os do **dia anterior** à rodada; `checkDate` é o dia da rodada.

**`ParallelReport`:** `{firmId, effectiveMode, parallelUntil, overdue, ready, streakDays, requiredDays,
crossesMonthTurn, days: [{checkDate, result: "PASSED" | "FAILED" | "SKIPPED", checks: {onlyPeriod, onlyPeriodByType:
{NFE, NFCE, NFSE}, countShortfall, countShortfallByType: {NFE, NFCE}, countsMissing, cteCountDiff, periodEventsFound,
streamHealthy, upToDateRatio, pendingReadFailures}, failingChecks: ["C1" ...]}]}`, `days` ordenado por `checkDate`
decrescente. `upToDateRatio` em `BigDecimal` com 4 casas, arredondamento `HALF_UP`.

### 6.2 Credencial

| Rota | Quem | Mudança |
|---|---|---|
| `PUT /api/v1/integrations/SIEG/api-key` (existente) | ADMIN | Validação (N2-RN-16a), unicidade (N2-RN-16), cifra (N2-RN-13). Resposta `FirmIntegrationStatusDTO` com os aditivos `validation` (`VALID`, `INVALID`, `UNVERIFIED` ou nulo), `validatedAt`, `providerDocuments`. Erros novos: 422 `error.integration.sieg.key.invalid`; 409 `error.integration.api.key.in.use` |
| `GET /api/v1/integrations` (existente) | usuários do escritório | Mesmos aditivos |

### 6.3 Saúde e erros de leitura

| Rota | Quem | Parâmetros | Resposta |
|---|---|---|---|
| `GET /api/v1/platform/capture-panel/nsu/firms` (P-N2-02) | plataforma | `health` (lista), `mode`, `page` (0), `size` (50, máx. 200), `sort` (`health,desc` padrão, com a ordem `CRITICAL` > `ATTENTION` > `FIRST_LOAD_WAITING` > `FIRST_LOAD` > `OK`; também `lagNsu`, `firmName`; desempate `firmName`, depois `firmId`) | Página de `{firmId, firmName, effectiveMode, health, reasons, lagNsu, lastUpToDateAt, lastSuccessAt, consecutiveFailures, failureCode, warningCode, firstLoad {remainingNsu, estimatedEndAt} \| null, today {requests, fetched, storedNew, unmatched, parseErrors, skippedNsu, discardedTooOld}, readFailuresPending, parallel {streakDays, requiredDays, ready, overdue} \| null}`. 400 `error.capture.filter.invalid` |
| `GET /api/v1/platform/capture-panel/nsu/read-failures` | plataforma | `firmId`, `status` (lista), `reason`, `page`, `size` (50, máx. 200); ordem `detectedAt,desc`, desempate `id` | Página de `{id, firmId, firmName, lotFrom, lotTo, nsu, reason, rootElement, status, attempts, detectedAt, lastAttemptAt, readerVersion}` |
| `GET /api/v1/platform/capture-panel/nsu/read-failures/summary` | plataforma | `firmId` (opcional) | `[{reason, rootElement, status, count}]` ordenado por `count` decrescente |
| `POST /api/v1/platform/capture-panel/nsu/read-failures/reprocess` | plataforma | corpo `{firmId, ids?}` (sem `ids` = todas as `PENDING` e `STILL_FAILING` do escritório) | 202 `{queued}`; 404 escritório inexistente |
| `GET /api/v1/capture-panel` (existente) | como hoje | — | Aditivos da N2-RN-38. **Já na B-N2-09:** `nsu.firstLoad {remainingNsu, estimatedEndAt}` (nulo depois que o fluxo ficou em dia pela primeira vez; `estimatedEndAt` nulo sem ciclo medido) |

### 6.4 Codes novos (pt)

| Code | Status | Texto |
|---|---|---|
| `error.capture.nsu.parallel.not.ready` | 409 | "O paralelo ainda não cumpriu o critério de saída ({streakDays} de {requiredDays} dias)." |
| `error.capture.nsu.parallel.not.active` | 409 | "Este escritório não está em paralelo." |
| `error.capture.nsu.credential.missing` | 409 | "O escritório não tem a chave do SIEG cadastrada." |
| `error.capture.nsu.credential.invalid` | 409 | "A chave do SIEG do escritório foi recusada pelo SIEG." |
| `error.integration.sieg.key.invalid` | 422 | "O SIEG recusou esta chave. Confira a X-API-Key e tente de novo." |
| `error.integration.api.key.in.use` | 409 | "Esta chave já está em uso em outro escritório do Taxify. Fale com o suporte." |

Os textos em inglês vão em `errors_en` com o mesmo sentido.

## 7. Modelo de dados

Migrations em Java, `V90_7` em diante (ou o próximo número livre depois da V90_6). Nenhuma mexe em `fiscal_documents`.

| Migration | Tabela | Mudança |
|---|---|---|
| V90_7 | `firm_capture_providers` | `parallel_exit_approved_at datetime(6) null`, `parallel_exit_approved_by varchar(100) null`, `parallel_exit_kind varchar(20) null`, `parallel_exit_reason varchar(40) null`, `parallel_exit_snapshot text null` (JSON só de contagens). Preenche as linhas existentes pela N2-RN-03 |
| V90_8 | `capture_stream` | `consecutive_failures int not null default 0`, `last_up_to_date_at datetime(6)`, `first_load_done_at datetime(6)`, `last_cycle_nsus int`, `last_cycle_ms int`, `credential_fingerprint char(64)`. Tabela pequena (uma linha por escritório) |
| V90_8 | `capture_stream_daily_stats` | `ticks`, `ticks_up_to_date`, `period_events_found`, `unsupported_cte_os`, `read_failures_resolved` (int not null default 0). Pequena (escritórios × 400 dias) |
| V90_9 | `nsu_parallel_checks` (nova) | `id` varchar(36) PK, `firm_id` varchar(36) not null, `check_date` date not null (Recife), `result` varchar(10), `only_period` int, `only_period_nfe`, `only_period_nfce`, `only_period_nfse`, `count_shortfall`, `count_shortfall_nfe`, `count_shortfall_nfce`, `counts_missing`, `cte_count_diff`, `period_events_found` int, `stream_healthy` boolean, `up_to_date_ratio` decimal(5,4), `pending_read_failures` int, `failing_checks` varchar(40), auditoria. Único `uk_nsu_parallel_checks (firm_id, check_date)`. Retenção 400 dias |
| V90_10 | `capture_read_failures` (nova) | `id` varchar(36) PK, `stream_id` varchar(36) not null FK, `lot_from` bigint not null, `lot_to` bigint not null, `nsu` bigint null, `reason` varchar(30) not null, `root_element` varchar(40) null, `ingestion_reason` varchar(40) null, `status` varchar(15) not null, `attempts` int not null default 0, `reader_version` int not null, `detected_at`, `last_attempt_at`, `reprocess_requested_at`, `closed_at` datetime(6), auditoria. Índices `idx_crf_stream_status (stream_id, status)`, `idx_crf_status_detected (status, detected_at)`. Volume: dezenas por dia por escritório (25 em ~1,2 milhão no piloto) |
| V90_10 | `capture_stream_alerts` (nova) | `id`, `stream_id`, `reason` varchar(40), `alert_date` date (Recife), `sent_at` datetime(6). Único `(stream_id, reason, alert_date)` |
| V90_11 | `firm_integrations` | `api_key_fingerprint char(64) null`, `api_key_validation varchar(15) null`, `api_key_validated_at datetime(6) null`, `provider_documents bigint null`. Único `uk_firm_integration_fingerprint (type, api_key_fingerprint)` (nulos não conflitam no MySQL). **Antes de criar o índice**, a migration conta chaves repetidas entre escritórios (pela comparação do texto, sem logar a chave); se houver, não cria o índice, loga só a quantidade e o deploy para para decisão (CT-N2-11) |
| *Implementado (onda 1)* | — | Numeração real, uma tabela por migration (`TableMigration`): **V90_7** `firm_capture_providers` (aprovação + `parallel_streak_from`); **V90_8** `capture_stream` só com `last_cycle_nsus`, `last_cycle_ms`, `first_load_done_at` (B-N2-09); **V90_9** `nsu_parallel_checks`; **V90_10** `capture_stream_daily_stats` + `ticks`, `ticks_up_to_date`, `period_events_found`, `max_consecutive_failures`; **V90_11** `capture_stream` + `consecutive_failures` (B-N2-02). As demais (erros de leitura, alertas, `firm_integrations`, o resto da saúde) seguem do V91_8 em diante (V90_12..15 foram renumeradas depois da vitrine): **V91_8** `capture_read_failures`; **V91_9** `capture_stream.last_up_to_date_at`; **V91_10** `capture_stream_alerts`; **V91_11** `capture_stream_daily_stats` + `unsupported_cte_os`, `read_failures_resolved` |
| — | `capture_period_counts` | Sem coluna nova: linhas novas com `document_type` `NFCE` e `CTE` (N2-RN-06). Conferir se a chave única já inclui `document_type` (a spec da remodelagem diz que sim) |

## 8. Variáveis de ambiente

| Variável | Padrão | Quem liga |
|---|---|---|
| `TAXIFY_SIEG_NSU_PARALLEL_CHECK_ENABLED` | `true` (só lê o Taxify) | dev |
| `TAXIFY_SIEG_NSU_PARALLEL_CHECK_CRON` | `0 30 6 * * *` (Recife) | dev |
| `TAXIFY_SIEG_NSU_EXIT_REQUIRED_DAYS` | `30` (o CS Hub usa 30 de qualquer forma; P-N2-03 recomenda 15 para os demais) | Tony |
| `TAXIFY_SIEG_NSU_SENTINEL_COUNT_ENABLED` | `false` | Tony (P-N2-07) |
| `TAXIFY_INTEGRATION_KEY_ENCRYPTION_ENABLED` | `false` | Tony, depois de conferir que a `CERT_ENCRYPTION_KEY` existe na EC2 e tem cópia segura |
| `TAXIFY_INTEGRATION_KEY_VALIDATION_ENABLED` | `false` | Tony |
| `TAXIFY_SIEG_NSU_FIRST_LOADS_PER_INSTANCE` | `1` | dev |
| `TAXIFY_SIEG_NSU_TICK_HARD_DEADLINE_SECONDS` | `270` | dev |
| `TAXIFY_SIEG_NSU_PIPELINE_ENABLED` | `false` | Tony, só se a B-N2-10 for feita |
| `TAXIFY_SIEG_NSU_READ_FAILURE_AUTO_REPROCESS` | `true` (só pede de novo ao SIEG o que já foi pedido) | dev |
| `TAXIFY_SIEG_NSU_READ_FAILURE_REPROCESS_PER_TICK` | `5` lotes | dev |
| `TAXIFY_SIEG_NSU_HEALTH_ATTENTION_STALE_MINUTES` / `_CRITICAL_STALE_MINUTES` | `30` / `120` | dev |
| `TAXIFY_SIEG_NSU_HEALTH_CRITICAL_FAILURES` | `6` | dev |
| `TAXIFY_SIEG_NSU_ALERTS_EMAIL_ENABLED` | `false` | Tony (P-N2-08) |
| `TAXIFY_PLATFORM_ALERT_EMAILS` | vazio | Tony |
| `TAXIFY_SIEG_NSU_ALERTS_DIGEST_CRON` | `0 30 7 * * *` (Recife) | dev |

Já existentes que entram no go-live do rollout: `TAXIFY_CAPTURE_PERIOD_QUEUE_ENABLED=true`,
`TAXIFY_SIEG_PERIOD_CREDENTIAL_LIMITER_ENABLED=true`, `TAXIFY_TERMS_REACCEPT_ENABLED=true` (com a versão nova publicada).

## 9. Logs

Só ids, códigos, números de sequência e contagens.
- `capture.nsu.tick`: os campos de hoje mais `downloadMs`, `readMs`, `storeMs`, `lots`.
- `capture.nsu.tick.overrun firms={} ms={}`; `capture.nsu.first.load.waiting streamId={}`.
- `capture.nsu.parse.error streamId={} reason={} rootElement={}`; `capture.nsu.read.reprocess ...` (N2-RN-35).
- `capture.nsu.credential.changed streamId={}` (sem a impressão digital).
- `capture.nsu.parallel.check firmId={} result={} failing={} streak={} ms={}`.
- `capture.nsu.parallel.exit firmId={} kind={} reason={} actor={}` (o login de quem aprovou é dado da plataforma).
- `integration.key.encrypt encrypted={} alreadyEncrypted={} ms={}`; `integration.key.validation firmId={} result={}`.
- `capture.nsu.alert.sent streamId={} reason={}`; `capture.nsu.alert.mail.failed code={}`.
- Nunca: a chave do SIEG (nem parte), a impressão digital, CNPJ, chave de acesso, nome de empresa, valor, texto do
  SIEG, trecho do XML ou nome de arquivo de dentro do ZIP.

## 10. Critérios de aceite

| CA | Dado / Quando / Então | RN |
|---|---|---|
| CA-N2-01 | Dado F1 em paralelo com `parallelUntil` 28/12/2026 e sem aprovação, quando chega 29/12, então o modo segue `PARALLEL`, `overdue = true` e o modo período continua a captura diária de F1 | 01 |
| CA-N2-02 | Dado F1 com `ready = false`, quando a plataforma pede `CRITERIA_MET`, então 409 `error.capture.nsu.parallel.not.ready` com `streakDays` e `requiredDays`; com `OVERRIDE` e motivo da lista, 200 e modo `NSU` | 02 |
| CA-N2-03 | Dado F1 aprovado, quando a plataforma manda `PUT` com `mode=NSU` e `parallelUntil` futuro, então a aprovação some, o modo volta a `PARALLEL` e a sequência zera | 03 |
| CA-N2-04 | Dado um documento de E1 só com origem `SIEG`/`PERIOD` visto há 30 h, então a rodada do dia reprova em C1, e a sequência zera | 04, 08 |
| CA-N2-05 | Dada NFS-e de E2 só no período há 30 h, então C1 reprova por `NFSE` | 04 |
| CA-N2-06 | Dada a contagem de NF-e recebidas de E1 em nov/2026 de 40 com `known_gap` 2 e 37 entregues pelo NSU, então C2 reprova com falta 1 | 05 |
| CA-N2-07 | Dado o `contar-xmls` com `NFCe = 12`, então nasce a linha `NFCE` em `capture_period_counts`, sem chamada extra ao SIEG, e a falta do painel continua só de NF-e | 06 |
| CA-N2-08 | Dada a varredura do modo período gravando um cancelamento novo com `dhEvento` de 3 dias antes, então `period_events_found` soma 1 e C3 reprova | 07 |
| CA-N2-09 | Dado F1 bloqueado num dia, então a rodada grava `SKIPPED`, e a sequência nem soma nem zera | 08 |
| CA-N2-10 | Dadas duas instâncias às 06:30, então só uma faz a rodada do dia | 09 |
| CA-N2-11 | Dado F1 em `NSU`, quando o usuário pede "Buscar no SIEG" de um mês do alcance, então vira tarefa na fila que conta antes e só baixa se faltar, e nenhuma chamada ao SIEG sai na requisição | 10a |
| CA-N2-12 | Dada a variável de cifra ligada, quando o ADMIN salva a chave, então o banco guarda `enc:v1:...`, o `GET` mostra só a máscara e o ciclo do NSU usa a chave decifrada | 13 |
| CA-N2-13 | Dada a variável ligada sem `CERT_ENCRYPTION_KEY`, então a aplicação não sobe | 13 |
| CA-N2-14 | Dado o backfill rodando nas duas instâncias, então cada chave é cifrada uma vez | 14 |
| CA-N2-15 | Dada uma chave que o SIEG recusa (401), quando o ADMIN salva, então 422 `error.integration.sieg.key.invalid` e a chave antiga continua; com SIEG fora do ar, grava `UNVERIFIED` | 16a |
| CA-N2-16 | Dada a chave de F1 colada em F2, então 409 `error.integration.api.key.in.use` | 16 |
| CA-N2-17 | Dado F1 em `NSU` com cursor 1.200.000, quando o ADMIN troca a chave, então o próximo ciclo zera o fluxo, grava `CREDENTIAL_CHANGED`, refaz a busca, e F1 volta a `PARALLEL` com alerta | 17 |
| CA-N2-18 | Dado F3 sem chave do SIEG, quando a plataforma liga o NSU, então 409 `error.capture.nsu.credential.missing` | 18 |
| CA-N2-19 | Dados F1 em dia e F2 e F3 em primeira carga numa instância, então F1 roda primeiro, só um entre F2 e F3 roda no tick, e o outro fica `FIRST_LOAD_WAITING` | 25 |
| CA-N2-20 | Dado um tick que passaria de 270 s, então o ciclo para no prazo duro, e o próximo cron não é pulado | 26 |
| CA-N2-21 | Dado um lote com um XML que é `procEvento` sem `chNFe`/`chCTe`, então nasce uma linha `EVENT_WITHOUT_KEY` com a raiz e sem nenhum outro dado, e o log tem o motivo | 29, 30, 35 |
| CA-N2-22 | Dado um lote desfeito por conflito de cursor, então nenhuma linha de erro de leitura fica gravada | 31 |
| CA-N2-23 | Dado o reprocessamento de uma linha sem `nsu`, então os 50 NSUs do lote são pedidos um a um, o que já existia conta `duplicated`, o de não cliente é descartado, e o que continua sem ler vira `STILL_FAILING` com o `nsu` | 32, 33 |
| CA-N2-24 | Dadas 6 falhas seguidas do fluxo de F1, então a saúde é `CRITICAL`; um ciclo `DONE` depois volta a `OK` | 36, 37 |
| CA-N2-25 | Dado um ADMIN comum, quando chama qualquer rota `/platform/...` nova, então 403; dado um FISCAL, quando chama `/capture-panel/nsu-parallel`, então 403 | 39, 6.1 |
| CA-N2-26 | Dado o e-mail ligado e F1 passando a `CRITICAL` com duas instâncias, então sai um e-mail só, sem CNPJ, chave de acesso nem chave do SIEG | 41 |
| CA-N2-27 | Dada a lista de saúde do console, então nenhum campo traz empresa, CNPJ de cliente ou chave | 39 |

## 11. Casos de teste

Dados fictícios. F1 (escritório CS Hub de teste) com E1 (CNPJ 11.222.333/0001-81) e E2 (12.345.678/0001-95). F2 e F3 são
outros escritórios. Chaves do SIEG fictícias: `chave-ficticia-0001-abcdef` e `chave-ficticia-0002-123456`. E-mails
`plataforma@exemplo.test`. Horário em Recife (UTC−3) salvo indicação.

| CT | Cenário | Esperado | CA |
|---|---|---|---|
| CT-N2-01 | F1: `valid_from` 28/11/2026, `parallel_until` 28/12/2026, sem aprovação; relógio em 29/12/2026 10:00 | `effectiveMode = PARALLEL`, `overdue = true`; o agendador de período roda `syncCompany` para E1 | 01 |
| CT-N2-02 | Rodadas de 01/12 a 30/12 aprovadas, menos 15/12 (C1 = 1); depois aprovadas até 14/01/2027 | Em 30/12, `streakDays = 15`; em 14/01/2027, `streakDays = 30` (16/12 a 31/12 = 16 dias + 01/01 a 14/01 = 14 dias), atravessa a virada de mês, `ready = true` | 04, 08 |
| CT-N2-03 | `CRITERIA_MET` em 30/12 (`streakDays` 15, `requiredDays` 30) | 409 `error.capture.nsu.parallel.not.ready`, `streakDays` 15, `requiredDays` 30, `failingChecks` [] | 02 |
| CT-N2-04 | `OVERRIDE` com `reason = EXPLAINED_NEW_COMPANY` | 200, `effectiveMode = NSU`, `parallelExit.kind = OVERRIDE`; no tick seguinte, o período só atende a fila de F1 | 02, 10 |
| CT-N2-05 | `OVERRIDE` com `reason = "nota 123 do cliente X"` | 400 `error.capture.filter.invalid`, `invalidField = reason` | 02 |
| CT-N2-06 | Duas instâncias aprovando ao mesmo tempo | Uma grava; a outra afeta 0 linhas e devolve 200 com o mesmo `approvedAt` | 02 |
| CT-N2-07 | E1, nov/2026, RECEIVED, NFE: `provider_total` 40, `known_gap` 2, NSU entregou 37; ISSUED: 12, 0, 12 | `countShortfall = 1` (40 − 2 − 37), dia `FAILED`, `failingChecks = ["C2"]`. Com 38 entregues, falta 0 e passa | 06 |
| CT-N2-08 | E2 sem contagem há 3 dias (sentinela desligada, F1 em paralelo com contagem atrasada) | `countsMissing = 1`, C2 não reprova por isso | 05 |
| CT-N2-09 | E3 criada em 10/12/2026 (depois do `valid_from` 28/11); NF-e de E3 emitida em 05/12 veio só pela tarefa `NEW_COMPANY` | Fora de C1 (`onlyPeriod = 0`) | 04 |
| CT-N2-10 | Varredura de eventos grava em 01/12 um cancelamento de K1 de E1 com `dhEvento` 28/11 14:00 | `period_events_found = 1`, C3 reprova | 08 |
| CT-N2-11 | Migration V90_11 com a mesma chave em F1 e F2 | Índice não criado; log `duplicates=1`; deploy para (sem expor a chave) | 16 |
| CT-N2-12 | Cifra ligada; ADMIN de F1 salva `chave-ficticia-0001-abcdef` | Banco: `enc:v1:` + base64; `apiKeyHint = "••••cdef"`; impressão digital de 64 hexadecimais; o ciclo do NSU manda a chave original no `X-API-Key` | 12 |
| CT-N2-13 | Backfill com 3 linhas em texto e 1 já cifrada, rodando duas vezes e nas duas instâncias | `encrypted = 3`, `alreadyEncrypted = 1` na primeira; na segunda, `encrypted = 0` | 14 |
| CT-N2-14 | Validação ligada: SIEG falso responde 401 | 422; a chave anterior de F1 continua; `validation` anterior mantida | 15 |
| CT-N2-15 | SIEG falso responde 200 com `PrimeiroNsu 563888`, `UltimoNsu 1214885` | `VALID`, `providerDocuments = 650998` (1.214.885 − 563.888 + 1) | 15 |
| CT-N2-16 | SIEG falso com timeout | Grava `UNVERIFIED`, 200 | 15 |
| CT-N2-17 | ADMIN de F2 salva `chave-ficticia-0001-abcdef` (já em F1) | 409 `error.integration.api.key.in.use`; em F2 nada muda | 16 |
| CT-N2-18 | F1 em `NSU`, cursor 1.200.000; ADMIN troca para `chave-ficticia-0002-123456` | Próximo ciclo: cursor nulo, `CREDENTIAL_CHANGED`, busca binária com a conta nova; F1 em `PARALLEL` com data-alvo hoje + 30; erros de leitura antigos em `EXPIRED`; alerta `ATTENTION` | 17 |
| CT-N2-19 | Fluxo antigo sem `credential_fingerprint` | Primeiro ciclo grava a impressão digital sem zerar | 17 |
| CT-N2-20 | `PUT mode=NSU` em F3 sem chave; F4 com chave `INVALID`; F5 com `UNVERIFIED` | 409 `credential.missing`; 409 `credential.invalid`; 200 com `credentialWarning = "UNVERIFIED"` | 18 |
| CT-N2-21 | F1 (`lagNsu` 120), F2 (primeira carga, 400.000), F3 (primeira carga, 300.000), uma instância | Ordem F1, depois F2 ou F3 (o de menor `lagNsu`: F3); o outro `FIRST_LOAD_WAITING`. Com duas instâncias: A pega F3, B pega F2 | 19 |
| CT-N2-22 | Tick começa 10:00:00; F1 leva 40 s; F3 em primeira carga com orçamento 240 s | F3 para em 10:04:30 (270 s), não em 10:04:40; o cron de 10:05 roda | 20 |
| CT-N2-23 | Ciclo de F3: 3.800 NSUs em 240.000 ms, `lagNsu` 323.003 | `estimatedEndAt` = agora + 323.003 ÷ (3.800 ÷ 4 min) = agora + 340 min (arredondado ao minuto) | 23 |
| CT-N2-24 | Lote 1.000.001 a 1.000.050 com um `procEvento` sem `chNFe`/`chCTe`, raiz `procEventoNFSe` (fictício) | Uma linha `EVENT_WITHOUT_KEY`, `root_element = procEventoNFSe`, `nsu` nulo, `PENDING`; log com `reason` e `rootElement`; `parse_errors` 1 | 21 |
| CT-N2-25 | XML cuja raiz é `<a-b:c>` (não casa com o padrão) | `root_element` nulo | 21 |
| CT-N2-26 | O mesmo lote desfeito por conflito de cursor e refeito no tick seguinte | Uma linha só | 22 |
| CT-N2-27 | Reprocesso da linha de CT-N2-24, `TAXIFY_SIEG_NSU_SINGLE_PER_MINUTE` 300 | 50 chamadas unitárias; 46 `duplicated`, 3 `unmatched`, NSU 1.000.037 continua sem ler → linha nova `STILL_FAILING` com `nsu = 1000037`; a linha do lote fecha | 23 |
| CT-N2-28 | Depois de colocar `procEventoNFSe` na lista de N2-RN-34 e subir `reader_version` | Reprocesso automático: a linha vira `IGNORED_TYPE`, e os próximos contam `unsupported_other` | 23 |
| CT-N2-29 | Linha com `lot_to` 600.000 e `provider_first_cursor` 610.000 | `EXPIRED`, sem chamada ao SIEG | 23 |
| CT-N2-30 | 6 ciclos seguidos com `PROVIDER_UNAVAILABLE`, depois um `DONE` | `consecutive_failures` 6, `CRITICAL`; depois 0, `OK` | 24 |
| CT-N2-31 | Fora da primeira carga, `last_up_to_date_at` há 40 min; depois há 130 min | `ATTENTION`; `CRITICAL` | 24 |
| CT-N2-32 | E-mail ligado, F1 vira `CRITICAL` às 10:00 e de novo às 15:00 no mesmo dia, duas instâncias | Um e-mail para `plataforma@exemplo.test` às 10:00; nenhum às 15:00; o corpo não tem CNPJ, chave de acesso nem chave do SIEG | 26 |
| CT-N2-33 | ADMIN de F2 chama `GET /platform/capture-panel/nsu/firms`; FISCAL de F1 chama `/capture-panel/nsu-parallel` | 403; 403 | 25 |
| CT-N2-34 | `GET /capture-panel/nsu-comparison` de um FISCAL de F1 sem E2 na carteira, `documentType=NFSE`, `companyId=E2` | 404 (spec base) | 25 |
| CT-N2-35 | Virada: rodada de 01/12/2026 06:30 | Janela nov e dez; outubro sai; C2 de nov usa a contagem feita depois de 30/11 23:59 | 04, 05 |
| CT-N2-36 | Fuso: rodada às 06:30 Recife = 09:30 UTC; corte de 24 h | Documento visto em 30/11 09:31 UTC não entra em C1 da rodada de 01/12 (visto há menos de 24 h); visto em 30/11 09:29 UTC entra | 04 |
| CT-N2-37 | `contar-xmls` de E2 em nov/2026 com `CTe = 30`; o NSU entregou 28 CT-e de E2 no mês | `cteCountDiff = 2`, informativo, o dia não reprova por isso | 05 |

## 12. Tarefas

Tamanho: P (até 1 dia), M (2 a 4 dias), G (mais). Ordem pela urgência: a B-N2-01 precisa estar em produção antes de
**20/12/2026** (margem até 29/12).

| Tarefa | Agente | Entrega | Tamanho | Depende de |
|---|---|---|---|---|
| D-N2-01 | Tony (plataforma) | Contorno sem código, se a B-N2-01 não estiver em produção até 20/12: `PUT /platform/firms/{CS Hub}/capture-providers` com `parallelUntil` 2027-03-31 | — | — |
| B-N2-01 | backend | N2-RN-01 a 03: colunas da V90_7, `modeOf` pela aprovação, `overdue`, `POST .../parallel-exit`, `PUT` limpando a aprovação, migração das linhas, codes | P | P-N2-01 |
| Q-N2-01 | QA | CT-N2-01 a 06 com duas instâncias | P | B-N2-01 |
| B-N2-02 | backend | Critério: `nsu_parallel_checks` (V90_9), rotina reservada, C1 com `NFSE`, C2 com NFC-e, contagens de NFC-e e CT-e gravadas (N2-RN-06), `period_events_found` na varredura, `ticks`/`ticks_up_to_date`, `ready`/`streakDays`, `parallel-report` (plataforma e escritório), `parallel-check/run`, `documentType=NFSE` na comparação | M | B-N2-01, B-N2-04 (só os campos do fluxo) |
| B-N2-03 | backend | Erros de leitura: `ReadFailureReason` no leitor, `capture_read_failures` (V90_10) na transação do lote, reprocesso no ciclo, estados, lista de tipos sem suporte, rotas da 6.3, logs, limpeza | M | — |
| B-N2-04 | backend | Saúde: colunas da V90_8, atualização no ciclo, cálculo da saúde, aditivos do painel do escritório e do agregado; **a rota por escritório só depois da P-N2-02** | M | P-N2-02 (só a rota por escritório) |
| B-N2-05 | backend | E-mail de alerta (resumo e passagem a `CRITICAL`), `capture_stream_alerts`, desligado | P | B-N2-04 |
| B-N2-06 | backend | Cifra da chave, impressão digital, backfill reservado, unicidade (V90_11 com a checagem de repetidas), falha na partida sem a chave do cofre | M | — |
| B-N2-07 | backend | Validação ao salvar, `credential_fingerprint` no fluxo, zerar na troca e voltar a `PARALLEL`, `PUT` do NSU recusando sem chave, `INVALID` no 401 do ciclo, `preconditions` no `CaptureProvider` | M | B-N2-06, B-N2-01 |
| B-N2-08 | backend | Ordem do tick, uma primeira carga por instância, prazo duro, `FIRST_LOAD_WAITING`, `overrun` | P | B-N2-04 (campos do fluxo) |
| B-N2-09 | backend | Medição por etapa no log e `last_cycle_*`, estimativa do fim da primeira carga | P | — |
| B-N2-10 | backend | **Condicional:** pipeline de download (N2-RN-28), desligado. Só abre se a B-N2-09 mostrar `downloadMs ≥ 25%` | M | B-N2-09 |
| B-N2-11 | backend | Sentinela de contagem no modo `NSU` (desligada); conferir e, se preciso, implementar "contar antes e baixar só a falta" nas tarefas da fila em mês do alcance; N2-RN-10c no painel | P | — |
| B-N2-12 | backend | `unsupported_cte_os` e `read_failures_resolved` | P | B-N2-03 |
| F-N2-01 | frontend | Console, modo de captura do escritório: data-alvo e `overdue`, sequência, verificações do dia, tabela do relatório, "Encerrar paralelo" (habilitado com `ready`) e "Encerrar mesmo assim" (motivo da lista, com confirmação), pré-requisitos com ✓/✗ | M | B-N2-01, B-N2-02 |
| F-N2-02 | frontend | Console, saúde por escritório (lista com filtro e ordenação) e erros de leitura (lista, resumo por motivo, reprocessar) | M | B-N2-03, B-N2-04, P-N2-02 |
| F-N2-03 | frontend | Integrações, cartão SIEG: situação da validação, mensagens dos codes novos, estimativa de documentos da conta, confirmação ao trocar a chave com NSU ligado | P | B-N2-06, B-N2-07 |
| F-N2-04 | frontend | Painel da captura: saúde, motivos e primeira carga no canal SIEG; relatório do paralelo para o ADMIN com link para a comparação (com NFS-e); dica do "Buscar no SIEG" em mês do alcance; "Sem contagem (captura pelo NSU)" | M | B-N2-02, B-N2-04, B-N2-11 |
| Q-N2-02 | QA | CT-N2-07 a 10, 35, 36, 37 (critério) com MySQL local e duas instâncias | M | B-N2-02 |
| Q-N2-03 | QA | CT-N2-11 a 20 (credencial) com SIEG falso (WireMock), conferindo o banco e os logs | M | B-N2-06, B-N2-07 |
| Q-N2-04 | QA | CT-N2-21 a 33 (rollout, erros de leitura, saúde, alertas) e telas F-N2-01 a 04 com Chrome headless | M | B-N2-03 a 05, B-N2-08, F-N2-01 a 04 |
| D-N2-02 | dev + PO | Depois da B-N2-03 em produção: reprocessar os 25 do piloto, ler o resumo por motivo e raiz e propor a lista de N2-RN-34 (ou a correção do leitor) | P | B-N2-03 |
| D-N2-03 | dev | P-NSU-11: num lote real, contar quantos nomes de arquivo do ZIP são só o número do NSU, **sem logar nem guardar os nomes** | P | — |
| Q-N2-05 | QA + Tony | Relatório semanal do paralelo do CS Hub (pelo `parallel-report`) até a saída | — | B-N2-02 |

**Ordem:** B-N2-01 → Q-N2-01 (deploy rápido, antes de 20/12) ∥ B-N2-03 e B-N2-09 (independentes) → B-N2-04 → B-N2-02,
B-N2-08, B-N2-12 → B-N2-06 → B-N2-07 → B-N2-05, B-N2-11 → front (F-N2-01 a 04; contrato fechado na seção 6, podem
começar junto com o backend) → QA. B-N2-10 só depois da medição.

## 13. Riscos e pré-requisitos de go-live

**Riscos**
- **Paralelo encerrando sozinho em 29/12/2026** se nada for feito (seção 1.2). Mitigação: B-N2-01 ou D-N2-01.
- **Critério estrito demais** (C1 e C2 com tolerância zero) pode nunca ficar verde por diferença de contagem do próprio
  SIEG. Mitigação: `OVERRIDE` com motivo, relatório com o detalhe por chave para o ADMIN, P-N2-13.
- **Cifra:** perder a `CERT_ENCRYPTION_KEY` obriga os escritórios a colar a chave de novo. Mitigação: cópia segura da
  chave antes de ligar, como já é preciso para os certificados.
- **Chave trocada por engano** recomeça a primeira carga. Mitigação: confirmação na tela e volta ao paralelo.
- **Primeiras cargas simultâneas no rollout:** com uma por instância, um escritório grande (milhões de NSUs) segura a
  fila de primeiras cargas por horas. Mitigação: ordem do menor para o maior e a estimativa no console.
- **Reprocesso pede de novo documentos de não clientes** (o lote inteiro). Eles passam pela memória e são descartados
  como na captura (NSU-RN-36), o que já está coberto pelo texto da política (seção 5B da spec base).
- **Visão por escritório no console** muda uma decisão da spec base (P-N2-02).
- **Limite do integrador no SIEG:** a documentação fala em limite por chave; não sabemos se há teto por integrador
  (JWT) somando todos os escritórios (P-N2-12). Mitigação: monitorar `RATE_LIMITED` por fluxo.

**Pré-requisitos do go-live do rollout (fora do CS Hub)**
- D-NSU-02 publicado (política e termos) e `TAXIFY_TERMS_REACCEPT_ENABLED=true` (spec base).
- `CERT_ENCRYPTION_KEY` conferida na EC2 (**não conferi**: o `docker-compose.aws.yml` do repositório não tem a variável,
  e o ambiente da EC2 é inline) e `TAXIFY_INTEGRATION_KEY_ENCRYPTION_ENABLED=true` com o backfill feito.
- `TAXIFY_SIEG_PERIOD_CREDENTIAL_LIMITER_ENABLED=true` e `TAXIFY_CAPTURE_PERIOD_QUEUE_ENABLED=true` com o F-NSU-03 em
  produção.
- B-N2-01, B-N2-07 e B-N2-08 em produção.
- SES: para o e-mail de alerta, os endereços da plataforma na allowlist do sandbox.

**Rollback da cifra da chave (N2-RN-13, implementado na onda 3)**

Uma imagem anterior à onda 3 lê `enc:v1:...` como se fosse a chave e o SIEG recusa tudo. Antes de voltar a ela:
1. Com a imagem atual e a `CERT_ENCRYPTION_KEY` presente, ligar `TAXIFY_INTEGRATION_KEY_DECRYPT_ON_STARTUP=true` (pode
   manter `TAXIFY_INTEGRATION_KEY_ENCRYPTION_ENABLED`: com o decrypt ligado nada é cifrado) e subir.
2. A subida decifra todas as chaves `enc:v1:` de volta para texto (rotina `firm-integration-decrypt`, uma instância por
   dia; log `integration.key.decrypt decrypted=N unreadable=M`).
3. Conferir: `SELECT COUNT(*) FROM firm_integrations WHERE api_key LIKE 'enc:v1:%'` = 0 e `unreadable=0` no log.
4. Só então voltar a imagem antiga (a coluna `api_key_fingerprint` fica; a imagem antiga não a lê).
Se a rotina do dia já tiver rodado antes da subida com o decrypt, apagar a linha do dia de `routine_runs`
(`firm-integration-decrypt`) e subir de novo.

## 14. Fora do escopo

| Item | Situação | Recomendação |
|---|---|---|
| Uso fiscal do CT-e (P-CX-10 a 13) | Continua fora: o CT-e é capturado e mostrado, sem entrar em total, apuração ou relatório (CX-RN-40) | **Não entra agora.** São perguntas de regra fiscal que dependem do Tony e do Fiscal, com fonte. O dado já está chegando (7.960 CT-e no piloto, o maior volume), então a spec do uso fiscal pode partir dele quando as perguntas forem respondidas |
| CT-e OS (modelo 67) e CT-e simplificado | Continua `unsupported` | **Não entra agora.** A N2-RN-42 separa o contador `unsupported_cte_os`; com 30 dias de piloto dá para saber se há volume que justifique uma spec |
| NFC-e anterior ao mês-limite (P-NSU-13) | Fechada com o alerta `RBT12_MISSING_NFCE` | **Não entra agora.** Se o Fiscal disser que o alerta aparece em muitas empresas, a próxima fase pode buscar NFC-e antiga pelo modo período (`baixar-xmls` por tipo), com a conta de custo de 2 req/min por chave |
| CF-e | Só contado | Sem mudança |
| Escritórios em paralelo no tick (variante concorrente do `runAll`) | Não nesta fase | Só se aparecer `capture.nsu.tick.overrun` com frequência |
| Ligar o NSU sozinho para escritório novo (autoatendimento) | Fase 3 | Depois de 3 escritórios fora do CS Hub saírem do paralelo |
| Cifra dos tokens da Conta Azul | Fora | Próxima spec de integrações, reaproveitando a N2-RN-13 |
| Validação da chave do Acessórias | Fora | — |

## 15. Perguntas em aberto

### Bloqueiam

| P | Pergunta | Opções | Recomendação | Impacto |
|---|---|---|---|---|
| **P-N2-01 (BLOQUEIA B-N2-01)** | O paralelo pode terminar sozinho na data (como o código faz hoje) ou só com a sua aprovação? | (a) só com aprovação, a data vira alvo; (b) sozinho na data, como hoje | **(a)**: é o que a NSU-RN-14 já diz ("aprovada pelo Tony"); o código hoje faz (b) | Com (b), o CS Hub sai do paralelo em 29/12/2026 sem prova, e a B-N2-01 não é feita (só o relatório) |
| **P-N2-02 (BLOQUEIA a rota por escritório da B-N2-04 e a F-N2-02)** | O console da plataforma pode mostrar a saúde do NSU **por escritório** (nome do escritório, contagens, códigos; nunca empresa, CNPJ de cliente ou chave)? A spec base decidiu "só agregados" | (a) sim, por escritório; (b) só agregados | **(a)**: com mais de um escritório, o agregado não diz qual tem problema; o console já mostra dados do escritório (F1-RN-15) | Com (b), a saúde fica só no painel de cada escritório e o alerta por e-mail diz apenas "há N escritórios com problema" |
| **P-N2-03 (BLOQUEIA ligar outros escritórios, não o código)** | Quando começa o rollout e quanto dura o paralelo dos demais? | Início: (a) depois de 14 dias aprovados do CS Hub; (b) depois da saída do CS Hub (~30 dias). Paralelo dos demais: (x) 15 dias com virada de mês; (y) 30 dias; (z) NSU direto | **(a) + (x)**: o mecanismo de comparação já terá sido provado no CS Hub; 15 dias com uma virada pegam o fechamento | (b) adia o rollout para o fim de janeiro de 2027; (y) dobra o tempo do modo período por escritório; (z) tira a rede de segurança |

### Têm recomendação aceitável (não bloqueiam)

| P | Pergunta | Recomendação | Se for diferente |
|---|---|---|---|
| P-N2-04 | Cifrar a chave do SIEG com a mesma `CERT_ENCRYPTION_KEY` dos certificados? | Sim: uma chave só para guardar e copiar | Outra variável (`TAXIFY_INTEGRATION_SECRETS_KEY`), com o dobro do cuidado de cópia |
| P-N2-05 | A mesma chave do SIEG pode estar em dois escritórios? | Não (N2-RN-16): um escritório receberia documentos da conta do outro | Sem o índice único; o risco fica com o termo de uso |
| P-N2-06 | Trocar a chave com o NSU ligado volta ao paralelo? | Sim: conta nova pode não monitorar os mesmos CNPJs | Só zera o fluxo e segue em `NSU` |
| P-N2-07 | Manter a sentinela de contagem depois da saída? | Sim, ligada no primeiro escritório que sair: mantém o "Sincronizar agora" resolvendo pelo NSU e mostra diferença com o SIEG; custa só a faixa de 5/min da chave | Sem sentinela: o "Sincronizar agora" vira fila (`COUNT_STALE`) e não há oráculo depois da saída |
| P-N2-08 | Alerta por e-mail? | Resumo diário e aviso na passagem a `CRITICAL` para uma lista fixa da plataforma, desligado até a allowlist do SES | Só no console |
| P-N2-09 | A contagem de CT-e do `contar-xmls` por CNPJ e lado bate com os papéis do CT-e (emitente, tomador, remetente...)? | Usar só como informação (`cteCountDiff`) até alguém conferir na documentação do SIEG ou num teste | Se bater, C2 passa a cobrir o CT-e |
| P-N2-10 | Escritório em teste grátis entra no rollout da fase 2? | Não: só pagantes nesta fase (a P-NSU-08 continua valendo para depois) | Liberar: mais primeiras cargas na fila |
| P-N2-11 | A sequência de dias precisa atravessar uma virada de mês? | Sim: a virada muda o mês-limite e o descarte por idade (NSU-RN-23), e é onde um erro apareceria | Sem a exigência, um paralelo de 15 dias pode não passar por nenhuma virada |
| P-N2-12 | O SIEG tem teto por integrador (JWT) somando os escritórios? | Perguntar ao suporte do SIEG; enquanto isso, monitorar `RATE_LIMITED` | Se houver, entra um limitador global por integrador |
| P-N2-13 | Tolerância de C1 e C2 | Zero, com `OVERRIDE` por motivo da lista | Uma tolerância percentual (ex.: 0,1% das entregues), com o risco de deixar passar nota perdida |

## Pendências da onda 2 (ficam para a onda 3)

- `CREDENTIAL_CHANGED` (N2-RN-37): a saúde mostra o motivo enquanto o `warning_code` estiver ativo, **sem a janela de 24 h**,
  porque o fluxo ainda não guarda a hora do aviso; a janela chega com a troca de chave (N2-RN-17, B-N2-07).
- `FIRST_LOAD_WAITING` (N2-RN-25): existe no enum e na ordenação, mas a onda 2 não o produz; quem o gera é a ordem do tick e
  a primeira carga por instância (B-N2-08).
- `INGESTION_REJECTED` grava o motivo `OTHER`: a ingestão ainda não expõe o motivo por documento nas capturas.

## Decisões do Tony (2026-11-29)
- **P-N2-01:** o paralelo termina só com aprovação; a data vira meta (recomendação aceita). B-N2-01 liberada.
- **P-N2-02:** o console da plataforma mostra a saúde do NSU por escritório, sem dado de empresa (recomendação aceita).
- **P-N2-03:** rollout dos outros escritórios depois de 14 dias aprovados do CS Hub, com paralelo de 15 dias para os demais (recomendação aceita).
- P-N2-04 a P-N2-13: seguem a recomendação.
- **Decisões de 2026-11-29 (2):** troca da chave do SIEG com NSU ligado → zera o fluxo e volta ao paralelo, com confirmação na tela (recomendação). Alertas por e-mail da B-N2-05 nascem **ligados só para CRITICAL** (mais resumo diário só quando houver problema), enviados ao e-mail do admin da plataforma configurado por variável no servidor.
