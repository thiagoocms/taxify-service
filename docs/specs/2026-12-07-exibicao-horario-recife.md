# Exibição de horário em Recife (UTC-3)

Decisão do Tony (07/12/2026): todo horário **exibido** (telas, PDFs, relatórios, e-mails) fica em UTC-3 (America/Recife).
A forma de **gravar** não muda: nada de mudar o fuso da JVM, migrar dados ou trocar relógios.

## Solução (central)

- `StoredIn` (`common/time`) marca o fuso em que cada `LocalDateTime` está gravado: `UTC` (relógio da JVM e auditoria JPA),
  `RECIFE` (o `Clock` do `ClockConfig`) ou `SOURCE` (hora impressa na própria nota/provedor: emissão, eventos, cancelamento).
- `DisplayTimeModule` (módulo Jackson, registrado em `DisplayTimeJacksonConfig`):
  - `OffsetDateTime`: mesmo instante, com o offset de Recife (`-03:00`);
  - `LocalDateTime` `UTC`/`RECIFE`: convertido a partir do fuso gravado e enviado como data-hora com offset `-03:00`;
  - `LocalDateTime` `SOURCE` ou sem marca: sai como antes (`2026-12-07T10:35:00`, sem offset);
  - `createdDate` e `lastModifiedDate` (auditoria JPA) são sempre `UTC`, mesmo sem marca.
- `StoredInGuardTest` falha se algum `LocalDateTime` de DTO (pacote `dto`) não tiver `@StoredIn`: campo novo não escapa.
- `LocalDate` não muda. `AbstractAuditingEntity` leva `@StoredIn(UTC)`.
- PDFs, relatórios e e-mails: `DisplayTime` (`nowRecife()`, `utcToRecife()`).
- Gravação intacta: nenhum `LocalDateTime.now()` foi trocado.

## Inventário (DTOs de API)

| Fuso gravado | Campos (DTO.campo) | Saída |
|---|---|---|
| `UTC` (JVM / auditoria) | audit: `Rule.reviewedAt`, `Finding.firstSeenAt/closedAt`, `Run.ranAt`; `PeriodClosingDTO.closedAt`; billing: `BillingSettingsDTO.lastSyncAt`, `BillingSyncResultDTO.startedAt`, `SubscriptionDTO.lastSyncedAt`; `PeriodRequestDTO.createdAt`; certificado A1: `CompanyCertificateDTO.validFrom/validUntil`, `FirmCertificateDTO.validFrom/validUntil/lastSyncAt`; SEFAZ e ADN: `CompanyCertificateDTO.SefazStatus.lastRunAt/nextQueryAt`, `NfseAdnStatusDTO.lastRunAt/nextQueryAt`; `SefazNotesDTO.Summary.cienciaEm/ultimaBuscaEm/recebidoEm`; `ContaAzulConnectionStatusDTO.connectedAt`; `FirmIntegrationStatusDTO.connectedAt/lastSyncAt`; `SyncJobStatusDTO.startedAt/finishedAt`; `InvoiceAuditLogDTO.createdDate`; pendências: `PendencyDTOs.firstSeenAt/lastSeenAt/closedAt` e `IntegrationHealth.lastRunAt/nextQueryAt`; `FiscalXmlDetailDTO.reviewedAt`; `RetentionDTOs.reviewedAt`; `FronteiraRuleDTOs.reviewedAt/createdDate`; `FronteiraDTOs.Extract/Period.importedAt`; `TaxClearanceDTOs.LastRun.at` e `TaxClearance.importedAt`; `PlatformFirmDTO.createdDate` | `-03:00` (convertido) |
| `RECIFE` (`Clock`) | `CapturePriorityResponseDTO.Side.countedAt`; `NsuDTOs.ComparisonKey.firstSeenAt`, `Credential.validatedAt`; `PeriodRequestDTO.finishedAt`; `PeriodRequestQueuedDTO.estimatedAt`; `FirmEventDTO.createdDate`; `PlatformFirmDTO.reviewedAt`; `FiscalXmlDetailDTO.encontradaSiegEm/encontradaSefazEm`; `FiscalXmlSyncControlDTO.ultimaVerificacaoEm`; `FirmIntegrationStatusDTO.validatedAt`; `TermsAcceptanceDTO.acceptedAt` | `-03:00` (offset acrescentado) |
| `SOURCE` (hora da nota) | `issueDate` (todos os DTOs de nota, CT-e, NFS-e, Fronteira, achados, retenções), `dataEmissao`, `dataSaidaEntrada`, `eventAt`, `canceledAt` (nota e CT-e), `Event.date` (CT-e), `FronteiraDTOs.emitidoEm`, `SefazNotesDTO.dataEmissao`, `NsuDTOs.ComparisonKey.issueDate` | sem mudança, sem offset |
| `OffsetDateTime` (instante) | painel de captura (`CaptureCompanyDTO`, `CapturePanelResponseDTO`, `NsuDTOs`, `SyncNowSourceDTO`), certificados em lote, planos, funcionalidades, reforma (`IbsCbs*`, `StockSurvey*`), fechamento do mês, obrigações, portal estadual, cobrança Taxify, `retryAt` de erros. Vários já saíam em `-03:00`; os do NSU (UTC) e qualquer outro offset passam a `-03:00` | `-03:00` (mesmo instante) |

Pontos mistos (a coluna recebe escritas de fusos diferentes; o inventário usa o fuso da escrita dominante):
- `firstSeenAt` das fontes do documento (`encontradaSiegEm/SefazEm`, `ComparisonKey.firstSeenAt`): a coluna é Recife.
  Duas escritas gravavam UTC nela e foram corrigidas para Recife (só linhas novas): `FiscalXmlIntegrationService`
  (`markSeenIn(SEFAZ_DFE, ...)` com o `createdDate` do resumo, UTC, agora via `DisplayTime.utcToRecife`) e
  `SefazManifestService:111` (`LocalDateTime.now()` agora `DisplayTime.nowRecife()`). Linhas **antigas** gravadas por essas
  duas origens continuam 3 h adiantadas (não migramos dados).
- `PeriodRequestDTO`: `createdAt` é a auditoria (UTC); `finishedAt` (`doneAt`) vem do `Clock` (Recife).
- `PendencyService`/`PendencyFinder`: tudo `LocalDateTime.now()` (UTC). O painel de captura (`CapturePanelQueryService`) já
  converte para `OffsetDateTime` em Recife por conta própria.

Fora do escopo desta spec (continuam como estão): campos gravados pelo front em requisições (entrada), datas puras.

## PDFs, relatórios e e-mails

| Saída | Antes | Agora |
|---|---|---|
| DANFE ("gerado ... em") | `LocalDateTime.now()` (UTC) | `DisplayTime.nowRecife()` |
| Relatório Fronteira PDF ("gerado em") | `LocalDateTime.now()` (UTC) | `DisplayTime.nowRecife()` |
| Relatório mensal PDF ("Gerado em dd/MM/aaaa") | `LocalDate.now()` (UTC: virava o dia às 21h) | data de Recife |
| Resumo da auditoria ("Auditado em") | `ranAt` UTC impresso direto | convertido para Recife |
| Pendência de certificado A1/última tentativa (detalhe) | data UTC | data de Recife |
| E-mail de senha, exportação de XML, CSV de estoque, textos de plano | já em Recife (Clock / OffsetDateTime) | sem mudança |

## Mudança de contrato para o front

- Todo horário de resposta que é instante chega como ISO com offset: `2026-12-07T10:35:00-03:00` (antes, alguns vinham
  `2026-12-07T13:35:00` sem offset, em UTC).
- Campos que mudam de formato (de `LocalDateTime` para ISO com offset): ver as linhas `UTC` e `RECIFE` do inventário.
  `new Date(valor)` passa a dar o instante certo sem nenhum ajuste; **remover** qualquer `+3h`/"adicionar Z" feito no front, e
  formatar sempre no fuso de Recife (ou no fuso do navegador, que é o mesmo para o time).
- Entrada: `LocalDateTime` aceita texto com ou sem offset; com offset converte para o fuso do `@StoredIn` do campo, então o
  front pode devolver o objeto inteiro (ex.: `PUT /subscriptions/{id}`) e o resultado de jobs salvo em JSON é relido.
- `EfiscoMemoryService.MemoryDTO.buscadaEm` (UTC) agora tem marca (`UTC`): sai com `-03:00`.
- Campos `SOURCE` (emissão, eventos, cancelamento) não mudam: continuam sem offset; exibir como vêm.
- Contrato: `api-contract-baseline.json` agora registra esses campos como `OffsetDateTime` (145 linhas).
- **Etiqueta do XML**: o detalhe (`GET /xmls/{id}`) e o resumo da lista já expõem `retificada` (boolean: existe XML retificado,
  `rectifiedFilePath != null`). A aba XML usa esse campo, sem novo nome. Rota do arquivo (na branch
  `fix/retificacao-fuso-horario`, ainda não na master): `GET /xmls/{id}/xml?retificado=true|false`, padrão `true`
  (retificado quando existir; `false` = XML original).

## Testes

- `DisplayTimeModuleTest`: campo UTC 13:35 -> `10:35-03:00`; campo Recife 10:35 -> `10:35-03:00`; virada de dia; `SOURCE`
  inalterado; auditoria JPA sem marca = UTC; `OffsetDateTime`; auditoria da nota (`InvoiceAuditLogDTO.createdDate` 13:35 UTC
  mostra 10:35).
- `DisplayTimeSpringIT`: o `ObjectMapper` da aplicação usa o módulo.
- `StoredInGuardTest`: todo `LocalDateTime` de DTO e de qualquer tipo alcançável pelas respostas dos controllers tem `@StoredIn`.
- `DisplayTimeRoundTripTest`: resultado do job de cobrança, corpo do `PUT /subscriptions` e round-trip genérico de todos os DTOs marcados.
- `FiscalXmlApiMapperRectifiedTest`: `retificada` no detalhe e no resumo.
- `ApiContractSnapshotTest`: passa a descrever `LocalDateTime` marcado `UTC`/`RECIFE` como `OffsetDateTime`.

## Riscos

- Front que hoje corrige o fuso à mão vai mostrar 3 h a menos até remover o ajuste (deploy do front junto).
- O mesmo `ObjectMapper` grava JSON em colunas (`FirmEvent`, planos): `OffsetDateTime` dentro desses JSONs passa a sair com
  `-03:00` (mesmo instante); leitura não é afetada.
- `SOURCE` e as escritas mistas citadas acima não são corrigidas aqui (corrigir seria mudar a gravação).
