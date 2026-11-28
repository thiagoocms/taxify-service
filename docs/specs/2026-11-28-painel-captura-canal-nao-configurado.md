# Painel da captura: canal sem certificado é "Não configurado", não erro

> Spec curta, complemento do [Painel de controle da captura de XML](2026-11-27-painel-captura-xml.md) (CP-RN-07 e
> CP-RN-08). Pedido do Tony em 2026-11-28. Prefixo das regras: `CNC-RN`. Nenhuma regra fiscal envolvida.

## 1. Status e decisões

| Item | Situação |
|---|---|
| Regras CNC-RN-01 a 08 | Decididas pelo Tony (2026-11-28). **Pronta para implementar** |
| Banco | **Sem migration.** A regra é só de leitura: `capture_stage_status`, `sefaz_dist_control`, `nfse_adn_control` e as rotinas de captura não mudam |
| Variável de ambiente | Nenhuma. Muda só a classificação de exibição, sem rotina nova e sem chamada externa |
| Contrato | Aditivo: valor novo `NOT_CONFIGURED` na situação, `summary.missingCertificate` e o parâmetro `missingCertificate` |
| Ordem com o NSU | Backend: já, sobre o `master`. Frontend: **logo depois do F-NSU-01** (o front do NSU, em andamento, mexe nos mesmos arquivos do painel). Detalhe na seção 10 |

## 2. Problema e objetivo

Hoje as 306 empresas da carteira da CS Hub aparecem como "Com erro". O SIEG está em dia, mas SEFAZ e ADN dão "Não há
certificado A1 desta empresa ou da matriz". Faltar o certificado é uma **configuração pendente**, não uma falha. Do
jeito que está, o card "Com erro" fica inútil, porque esconde as falhas reais (SIEG recusando a chave, certificado
vencido, SEFAZ fora do ar).

**Objetivo:** "Com erro" passa a mostrar só falha real, e as empresas sem certificado ganham um card próprio com a ação
de enviar o certificado.
**Como medir:** na carteira da CS Hub, "Com erro" cai de 306 para o número de falhas reais, conferido à mão no paralelo
do primeiro dia (Q-03).

### Como é hoje (confirmado no código)
- O "sem certificado" **não sai da etapa gravada**. Ele é calculado na leitura, em
  `service/capture/CaptureSituationRules.direct()`: se `!facts.certificatePresent()`, a saída é `COM_ERRO` com
  `CaptureFailureCode.CERT_MISSING` (mensagem `capture.failure.CERT_MISSING`).
- `certificatePresent` vem de `CapturePanelQueryService.certificateOf()`, que olha o certificado da própria empresa e,
  se ela não tiver, o da mesma raiz de CNPJ no escritório (a matriz), no mesmo critério do
  `CompanyCertificateService#resolve`.
- As rotinas também gravam a falha: `SefazDistService.runBatches` (linha ~172) e `NfseAdnService.runBatches` (linha
  ~134) registram `CERT_MISSING` em `capture_stage_status` (etapas `SEFAZ_DIST` e `NFSE_ADN`), sem nenhuma chamada
  externa. Esse registro aparece hoje em `lastFailure` e na lista de etapas do detalhe.
- A situação da empresa vem de `CaptureSituationRules.company()`: é a pior situação entre os canais, ignorando
  `FORA_DO_PLANO` e `BLOQUEADA`. É por isso que um `CERT_MISSING` derruba a empresa inteira.
- O enum é `enumerated/CaptureSituation` (`EM_DIA`, `PENDENTE`, `ATRASADA`, `NUNCA_TENTADA`, `COM_ERRO`,
  `FORA_DO_PLANO`, `BLOQUEADA`).

Conclusão: dá para resolver **só na leitura**, mudando as regras puras, o resumo e o filtro do painel.

## 3. Usuários e cenário

| Perfil | O que muda |
|---|---|
| ADMIN do escritório | Vê o card "Sem certificado" e o botão "Enviar certificado", que abre o cadastro da empresa |
| FISCAL | Vê o card e o filtro, só da própria carteira. Não tem o botão, porque o upload do certificado é `@AdminOnly(writeOnly = true)` em `CompanyResource`. No lugar, vê o texto "Peça ao administrador do escritório para enviar o certificado A1." |
| Plataforma (`/platform/capture-panel`) | Mesma regra nos contadores e no filtro. Sem botão: a CS Hub não envia certificado de cliente |
| Escritório bloqueado | Continua tudo `BLOQUEADA`, como hoje. O card "Sem certificado" mostra 0 e o botão não aparece (somente leitura) |

Frequência: a tela é consultada todo dia. O card serve de lista de trabalho ("faltam 306 certificados").

## 4. Histórias
- Como ADMIN, quero que "Com erro" mostre só falha de verdade, para atacar primeiro o que está quebrado.
- Como ADMIN, quero ver quantas empresas estão sem certificado e enviar o certificado a partir do painel, para ligar a
  SEFAZ e o ADN da carteira.
- Como FISCAL, quero que uma empresa com o SIEG em dia apareça "Em dia" mesmo sem certificado, para não perder tempo
  conferindo empresa que está bem.

## 5. Regras de negócio

| RN | Regra |
|---|---|
| **CNC-RN-01 Situação nova** | `CaptureSituation.NOT_CONFIGURED` ("Não configurado", cinza). `severity() = -1`, a mesma do `FORA_DO_PLANO`. `needsAttention() = false`, ou seja, não entra no filtro por tipo (CP-RN-13), inclusive no `tipo=NFSE` via ADN |
| **CNC-RN-02 Quando um canal é NOT_CONFIGURED** | Só SEFAZ e ADN. Em `direct()`, a ordem atual se mantém até a checagem de certificado: bloqueado, fora do plano, UF não coberta, sem CNPJ, sem UF. Depois vem a troca: **sem certificado da empresa nem da matriz** (`!certificatePresent`) passa a dar `NOT_CONFIGURED`, com o motivo `capture.reason.certificate.missing`, `failureCode = null` e sem `failureMessage`, em vez de `COM_ERRO`/`CERT_MISSING`. O SIEG nunca fica `NOT_CONFIGURED` |
| **CNC-RN-03 Continuam erro** | Certificado presente mas vencido (`CERT_EXPIRED`, com a data de `company_certificates`, como hoje), arquivo ausente (`CERT_FILE_MISSING`), senha ou arquivo inválido (`CERT_INVALID`), recusa (`SEFAZ_REJECTED`, `ADN_REJECTED`), provedor fora ou timeout (`*_CONNECTION`, `*_TIMEOUT`), `LEGACY_ERROR`, sem CNPJ e sem UF. Todas as falhas do SIEG seguem como estão |
| **CNC-RN-04 Situação da empresa** | `company()` passa a ignorar `NOT_CONFIGURED`, como já ignora `FORA_DO_PLANO` e `BLOQUEADA`. O resto fica igual: a pior situação entre os canais configurados, com a mesma ordem e o mesmo desempate. Se nenhum canal sobrar: com algum canal `NOT_CONFIGURED`, a empresa fica `NOT_CONFIGURED` com o motivo `capture.reason.no.channel.configured`; senão, `FORA_DO_PLANO`, como hoje |
| **CNC-RN-05 Certificado recém-enviado** | Hoje, quando o certificado chega depois de uma falha `CERT_MISSING`, o painel continua "Com erro" até a próxima consulta, porque `last_status = ERRO`. Regra nova: com o certificado presente e não vencido (`validUntil` nulo ou **depois** de hoje em Recife), a etapa aberta com `CERT_MISSING` ou `CERT_EXPIRED` é tratada como antiga. O canal fica `NUNCA_TENTADA`, com o motivo `capture.reason.direct.certificate.received`, até a próxima execução gravar o resultado novo. "Depois de hoje" é estrito para evitar divergência no dia do vencimento: o painel compara data, e a rotina compara data e hora |
| **CNC-RN-06 Última falha** | `lastFailure` e `lastFailure.explainsStatus` não usam a falha aberta de `SEFAZ_DIST`/`NFSE_ADN` quando o canal está `NOT_CONFIGURED` ou no caso da CNC-RN-05. A lista de etapas do detalhe (`stages`) continua mostrando o registro como histórico; o front pinta a etapa `CERT_MISSING` de cinza (F-02) |
| **CNC-RN-07 Contagem "Sem certificado"** | `summary.missingCertificate` traz `companies`, o número de empresas com SEFAZ **ou** ADN `NOT_CONFIGURED`, além de `sefaz` e `adn`, as contagens por canal. A base é a mesma do `byStatus`: o escopo depois de `incluirInativas` e antes dos filtros de situação, tipo e busca. Em `byStatus`, `NOT_CONFIGURED` entra como chave nova; a soma de `byStatus` continua igual ao total do escopo |
| **CNC-RN-08 Filtro "Sem certificado"** | Com `missingCertificate=true`, entram as empresas com SEFAZ ou ADN `NOT_CONFIGURED`. Com `canal=SEFAZ` ou `canal=ADN`, só aquele canal. Com `canal=SIEG`, a resposta é 400. Junto com `situacao`, também 400: os dois filtros são exclusivos. O card de situação e o de certificado se alternam na tela. Combina com `tipo` e `busca` (E lógico). A ordem e a paginação são as de hoje (CP-RN-14) |

Duas instâncias e fuso: nada de novo. É leitura pura, e o "hoje" é o de Recife (`rulesClock`), como no restante do
painel.

## 6. Contrato da API (aditivo)

`GET /api/v1/capture-panel` (ADMIN, ou FISCAL só com a carteira, como hoje) e `GET /api/v1/platform/capture-panel`
(`@PlatformAdminOnly`, 404 com a visão da plataforma desligada, como hoje).

| Parâmetro novo | Tipo | Regra |
|---|---|---|
| `missingCertificate` | boolean, padrão `false` | CNC-RN-08. Com `canal=SIEG` ou com `situacao`, a resposta é 400 `error.generic.bad.request` ("Requisição inválida.", o texto atual) |

`situacao` passa a aceitar `NOT_CONFIGURED`: sem `canal`, filtra a situação da empresa; com `canal=SEFAZ`/`ADN`, a do
canal.

Resposta, só os acréscimos:

```json
{
  "summary": {
    "byStatus": { "EM_DIA": 290, "PENDENTE": 10, "ATRASADA": 0, "COM_ERRO": 6, "NUNCA_TENTADA": 0,
                  "NOT_CONFIGURED": 0, "FORA_DO_PLANO": 0, "BLOQUEADA": 0 },
    "missingCertificate": { "companies": 306, "sefaz": 306, "adn": 306 },
    "lastAttemptAt": "2026-11-28T09:58:12-03:00"
  },
  "page": { "content": [ {
    "status": "EM_DIA",
    "channels": {
      "SEFAZ": { "status": "NOT_CONFIGURED", "reason": "Sem certificado A1 da empresa ou da matriz",
                 "certificate": { "present": false, "fromHeadOffice": false, "validUntil": null,
                                  "expired": false, "expiringSoon": false, "warning": null },
                 "failureCode": null, "failureMessage": null }
    }
  } ] }
}
```

- `GET .../companies/{companyId}` (detalhe), nas duas visões: os mesmos valores de `status` dos canais e da empresa. O
  `lastFailure` segue a CNC-RN-06. Empresa de outro escritório ou fora da carteira continua 404.
- Os campos do NSU (`channels.SIEG.mode` e `nsu`) não são tocados. O canal SIEG não ganha `NOT_CONFIGURED`.
- Nenhum code de erro novo.

Textos novos em `messages_pt.properties`:

| Chave | Texto |
|---|---|
| `capture.reason.certificate.missing` | Sem certificado A1 da empresa ou da matriz |
| `capture.reason.no.channel.configured` | Nenhum canal configurado: envie o certificado A1 |
| `capture.reason.direct.certificate.received` | Certificado recebido; aguardando a próxima consulta |

`capture.failure.CERT_MISSING` continua existindo, porque é usado no histórico das etapas.

## 7. Modelo de dados, variáveis e logs
- **Sem migration e sem índice novo.** Tudo sai das consultas que o painel já faz (`certificates`, `stages`), em
  número fixo (CP-RN-14). As contagens são feitas em memória, no mesmo laço do `byStatus`.
- **Sem variável nova.**
- **Logs:** nenhum novo. O `capture.panel.viewed` da plataforma segue igual, só com ids.

## 8. Critérios de aceite

| CA | Dado / Quando / Então | RN |
|---|---|---|
| CA-01 | Dado uma empresa com o SEFAZ no plano e sem certificado próprio nem da matriz, quando o painel é consultado, então o canal SEFAZ vem `NOT_CONFIGURED`, `failureCode = null` e `reason` "Sem certificado A1 da empresa ou da matriz" | 01, 02 |
| CA-02 | Dado SIEG `EM_DIA`, SEFAZ e ADN `NOT_CONFIGURED`, então a empresa vem `EM_DIA` | 04 |
| CA-03 | Dado SIEG `COM_ERRO` (`SIEG_AUTH`), SEFAZ e ADN `NOT_CONFIGURED`, então a empresa vem `COM_ERRO` com o motivo do SIEG | 04 |
| CA-04 | Dado um certificado da matriz vencido em 10/11/2026 e hoje 28/11/2026, então SEFAZ e ADN vêm `COM_ERRO`/`CERT_EXPIRED` "O certificado A1 venceu em 10/11/2026" | 03 |
| CA-05 | Dado SIEG `FORA_DO_PLANO`, SEFAZ `NOT_CONFIGURED` e ADN `FORA_DO_PLANO`, então a empresa vem `NOT_CONFIGURED`, "Nenhum canal configurado: envie o certificado A1" | 04 |
| CA-06 | Dado a etapa `SEFAZ_DIST` aberta com `CERT_MISSING` e um certificado enviado depois, válido até 2027, então o SEFAZ vem `NUNCA_TENTADA` "Certificado recebido; aguardando a próxima consulta", e `lastFailure` não mostra o `CERT_MISSING` | 05, 06 |
| CA-07 | `summary.missingCertificate` e `byStatus` seguem a CNC-RN-07; a soma de `byStatus` é igual ao total do escopo | 07 |
| CA-08 | `missingCertificate=true` filtra como a CNC-RN-08; com `canal=SIEG` ou com `situacao`, a resposta é 400 `error.generic.bad.request` | 08 |
| CA-09 | Com `tipo=NFSE`, uma empresa cujo único problema é o ADN `NOT_CONFIGURED` não aparece | 01 |
| CA-10 | A visão da plataforma traz as mesmas contagens e o mesmo filtro, por escritório (`firmId`) ou no total | 07, 08 |
| CA-11 | No front, o card "Sem certificado" mostra `missingCertificate.companies` e, ao clicar, filtra. O ADMIN vê "Enviar certificado", que abre `/cadastro/empresas?empresa={id}`; o FISCAL vê o texto de orientação; a plataforma não vê ação nenhuma | 07, 08 |

## 9. Casos de teste (dados fictícios)

| CT | Cenário | Esperado |
|---|---|---|
| CT-01 | Escritório A, 306 empresas, todas com SIEG, SEFAZ e ADN no plano e nenhum certificado. SIEG: 290 `EM_DIA`, 10 `PENDENTE`, 6 `COM_ERRO` | `byStatus`: `EM_DIA` 290, `PENDENTE` 10, `COM_ERRO` 6, `NOT_CONFIGURED` 0 (soma 306). `missingCertificate`: 306 / 306 / 306. Antes da mudança: `COM_ERRO` 306 |
| CT-02 | O mesmo, mais o certificado da matriz 11.222.333/0001-81 (vence em 2027), que cobre 40 filiais da raiz 11222333, todas com SIEG `EM_DIA` | `missingCertificate`: 266 / 266 / 266. As 40, com `CERT_MISSING` gravado nas rodadas anteriores, ficam SEFAZ e ADN `NUNCA_TENTADA` (CNC-RN-05) e a empresa `NUNCA_TENTADA`: `byStatus` `EM_DIA` 250, `NUNCA_TENTADA` 40, `PENDENTE` 10, `COM_ERRO` 6 (soma 306). Depois da próxima rodada, seguem a CP-RN-07 |
| CT-03 | 2 empresas com o certificado próprio vencido em 27/11/2026, hoje 28/11/2026 | `COM_ERRO`/`CERT_EXPIRED` nas duas; elas **não** entram em `missingCertificate` |
| CT-04 | Certificado com `validUntil` = 28/11/2026 (hoje) e etapa aberta `CERT_EXPIRED` | Não é tratada como antiga (CNC-RN-05 exige data depois de hoje); fica `COM_ERRO` como hoje |
| CT-05 | ADN fora do plano, SEFAZ sem certificado | `missingCertificate`: `companies` 1, `sefaz` 1, `adn` 0 |
| CT-06 | `missingCertificate=true&canal=ADN` no CT-05 | 0 empresas |
| CT-07 | `missingCertificate=true&situacao=COM_ERRO` | 400 `error.generic.bad.request` |
| CT-08 | `missingCertificate=true&canal=SIEG` | 400 |
| CT-09 | `situacao=NOT_CONFIGURED` sem canal, no CT-01 | 0 empresas (todas têm SIEG configurado) |
| CT-10 | Isolamento: escritório A (306 sem certificado) e B (5 sem certificado). ADMIN de A | `companies` 306; detalhe de uma empresa de B dá 404 |
| CT-11 | FISCAL de A com 12 empresas na carteira, 9 sem certificado | `companies` 9 |
| CT-12 | Escritório A bloqueado | Todas `BLOQUEADA`; `missingCertificate` 0 / 0 / 0; o front não mostra o botão |
| CT-13 | Plataforma sem `firmId` (A + B) | `companies` 311; com `firmId=B`, 5 |
| CT-14 | Inativas: 4 das 306 inativas, `incluirInativas=false` | `companies` 302; com `true`, 306 |
| CT-15 | Empresa sem CNPJ e sem certificado | Continua `COM_ERRO`/`COMPANY_WITHOUT_CNPJ` (a ordem da CNC-RN-02) |
| CT-16 | Escritório no modo NSU (NSU ligado, paralelo encerrado ontem), empresa com SIEG em dia (40 de 40 recebidas, 12 de 12 emitidas, verificada há 1 h), plano com SIEG, SEFAZ e ADN e sem certificado A1 | Empresa `EM_DIA` na lista e no detalhe; `channels.SIEG.status = EM_DIA` com `mode = NSU` e o bloco `nsu` presente; `channels.SEFAZ` e `channels.ADN` = `NOT_CONFIGURED`. Teste: `CapturePanelNotConfiguredIntegrationTest#aCompanyOfAFirmInTheNsuModeWithSiegUpToDateAndNoCertificate` (branch `feature/sieg-nsu`) |

## 10. Tarefas por agente

| Tarefa | Agente | Entrega | Depende de |
|---|---|---|---|
| B-01 | backend | `CaptureSituation.NOT_CONFIGURED` (severity -1, fora de `needsAttention`). `CaptureSituationRules.direct()` (CNC-RN-02 e 05) e `company()` (CNC-RN-04). As três chaves do i18n. Testes unitários das regras (CA-01 a 06, CT-03, 04, 15) | — |
| B-02 | backend | `CapturePanelQueryService`: chave `NOT_CONFIGURED` no `byStatus`, `Summary.missingCertificate` (record `MissingCertificate(long companies, long sefaz, long adn)`), filtro `missingCertificate` em `matches()`, `lastFailureDto` pela CNC-RN-06. `CapturePanelValidation` e as duas resources com o parâmetro novo (CNC-RN-08). Javadoc do `situacao` atualizado. Testes de integração CT-01, 05 a 14 | B-01 |
| F-01 | frontend | `capture-panel.model.ts`: `NOT_CONFIGURED` em `CaptureStatus`, `missingCertificate` no resumo; ícone (`circle-minus`), rótulo "Não configurado", tom cinza e dica nos mapas de `capture-view.ts`/componente; o card "Não configurado" só aparece com contagem > 0 | B-02 (contrato já fixado aqui, pode começar antes); **depois do F-NSU-01** |
| F-02 | frontend | Card "Sem certificado" (sempre visível, cinza com 0), alternando com os cards de situação. URL `semCertificado=true` em `capture-url.ts`, que vira `missingCertificate=true` na chamada. Botão "Enviar certificado" na linha e no detalhe do canal: só ADMIN e só na visão do escritório, desabilitado com `READ_ONLY_HINT` no somente leitura, levando a `/cadastro/empresas?empresa={id}`. Texto de orientação para o FISCAL. Etapa `CERT_MISSING` cinza no detalhe | F-01 |
| Q-01 | QA | CA-01 a 10 pela API, com o roteiro dos CT | B-02 |
| Q-02 | QA | CA-11 no front: escritório, FISCAL, plataforma e bloqueado, com o print headless do card | F-02 |
| Q-03 | QA | Paralelo de 1 dia na carteira da CS Hub: o "Com erro" do painel bate com a conferência manual das falhas reais | Q-01, Q-02 |

**Ordem com o NSU.** O B-NSU-05 vai mexer no `siegDto` do `CapturePanelQueryService`; este trabalho mexe em
`panel()`, `matches()` e `lastFailureDto()`. O conflito, se houver, é pequeno, e o backend pode ir já. No front, o
F-NSU-01 (em andamento) altera `capture-panel.component.*`, `capture-detail-panel.*` e `capture-panel.model.ts`; por
isso F-01 e F-02 entram **logo depois do merge do F-NSU-01**, na mesma branch ou numa branch criada a partir dele, para
não haver dois PRs concorrentes no mesmo template.

## 11. Riscos e fora do escopo
- **Risco:** o "Em dia" pode esconder que SEFAZ e ADN nunca rodaram. Mitigação: o card "Sem certificado" fica sempre
  visível, e o canal aparece cinza na linha.
- **Risco:** a regra de certificado do painel (`certificateOf`) pode divergir do `CompanyCertificateService#resolve`. Os
  dois já existem e não mudam aqui; o CT-02 cobre a matriz.
- **Fora do escopo:**
  - parar de rodar SEFAZ e ADN para empresa sem certificado. Hoje não há chamada externa, só uma escrita por empresa
    por rodada. Fica como P-01;
  - aviso por e-mail de certificado ausente;
  - qualquer mudança no SIEG ou no NSU.

## 12. Perguntas em aberto (nenhuma bloqueia)

| P | Pergunta | Recomendação | Impacto se for diferente |
|---|---|---|---|
| P-01 | As rotinas de SEFAZ e ADN devem pular a empresa sem certificado, em vez de gravar `CERT_MISSING` a cada rodada? | Não agora. É uma escrita barata e serve de histórico; reavaliar com 5.000 empresas | Uma tarefa de backend pequena nas duas rotinas, sem mudar o painel |
| P-02 | Nome do valor: `NOT_CONFIGURED`, que está em inglês ao lado dos valores em português (`EM_DIA`…) | Manter `NOT_CONFIGURED`, como pedido, porque o contrato novo é em inglês | Trocar para `NAO_CONFIGURADO` é só renomear, antes do merge |
