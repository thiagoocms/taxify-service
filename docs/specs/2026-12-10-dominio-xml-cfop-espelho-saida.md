# Exportar para o Domínio em XML: nota retificada vai com o CFOP "espelho de saída"

- **Data:** 10/12/2026 (decisão do Tony de 10/12/2026)
- **Prefixo:** `XES` (regras `XES-RN-xx`, critérios `CA-XES-xx`, casos `CT-XES-xx`, tarefas `B-XES-xx`, `F-XES-xx`, `Q-XES-xx`)
- **Chave:** `TAXIFY_DOMINIO_XML_MIRROR_ENABLED` (padrão `false`), sob a chave geral `TAXIFY_DOMINIO_EXPORT_ENABLED`
- **Base:** [Exportação das notas de entrada para o Domínio](2026-12-07-exportacao-dominio-entradas.md) (worktree `C:\workspace\taxify-dominio`, branch `feature/exportacao-dominio`, ainda fora da master), [Retificação e trilha](2026-11-26-retificacao-e-trilha-de-auditoria.md) e [Exportar XML em ZIP](2026-12-02-exportar-xml-zip-todas-as-listas.md)

## 0. Status e decisões

| Item | Situação |
|---|---|
| **Decisão do Tony (10/12/2026)** | No botão "Exportar para o Domínio", as notas **retificadas** saem em XML com o CFOP de cada item retificado trocado pelo **espelho de saída** do CFOP retificado (1xxx→5xxx, 2xxx→6xxx, 3xxx→7xxx). O Domínio converte de volta pela tabela dele (padrão 5→1, 6→2, 7→3) e lança o CFOP certo. Ex.: retificado 2124 → XML com 6124 → Domínio lança 2124. Notas **não retificadas** vão no XML **original** |
| **Riscos aceitos pelo Tony** | Avisado em 10/12 e decidiu seguir: (1) a assinatura digital do XML gerado fica inválida; (2) o XML pode levar um CFOP espelho que o fornecedor não usou (ex.: 6556 numa nota emitida com 6102); (3) o resultado depende da tabela de conversão de CFOP configurada no Domínio |
| **Regra revogada, só nesta saída** | A spec de 07/12 diz que "o XML assinado não é alterado nessa saída" (seção 0), que a exportação "não grava, não altera e não gera XML" (DOM-RN-18) e traz a história "quero que o XML assinado nunca seja a peça que leva o CFOP de entrada ao Domínio". **Por decisão do Tony de 10/12/2026, isso fica revogado só para a saída "XML para o Domínio" desta spec.** O XML gerado continua **nunca** levando CFOP de entrada (1/2/3): leva o espelho de saída (5/6/7). O TXT da spec de 07/12, o "Exportar XML" (EXZ), o "Baixar XML" e o arquivo retificado guardado **não mudam** |
| **Pronto para implementar** | Tudo: B-XES-01 a 06 e F-XES-01 a 04. Nenhuma pergunta bloqueia o dev |
| **Bloqueia ligar a chave na EC2** | Homologação **D-XES-01** no Domínio (Fiscal + QA, empresa de teste) e aprovação do Tony (D-XES-02) |
| **Recomendação aplicada (P-XES-01)** | O diálogo "Exportar para o Domínio" passa a ter **"Formato"**: **XML (Importação Padrão do Domínio)**, padrão; e **TXT (Leiaute com Separador)**, opção, que só aparece com o leiaute configurado (seção 2) |
| Regra fiscal nova | **Nenhuma alíquota, base ou CFOP novo é decidido aqui.** O CFOP retificado é o que a retificação já gravou (regras do Taxify); o espelho é a inversão técnica da conversão padrão do Domínio (Central de Soluções Domínio, código 921). A existência do espelho na tabela oficial de CFOP fica na P-XES-02 |

### 0.1 O que já existe e será reaproveitado (confirmado no código da worktree `taxify-dominio`)

| O quê | Onde |
|---|---|
| Rotas `/dominio-exports` (settings, prévia, exportação, histórico, acumuladores), chave e 404 `error.dominioExport.disabled` | `rest/DominioExportResource.java`, `service/dominioexport/DominioExportGate.java`, `DominioExportProperties.java` |
| Seleção com o predicado da lista de NF-e forçado a ENTRY/NFE, isolamento (`CompanyValidation#checkExist`), período de até 31 dias, limite de 5.000, itens em lotes de 500 | `service/dominioexport/DominioExportSelector.java`, `repository/DominioExportReadRepository`, `NoteRow`, `ItemRow` |
| Motivos de "fica de fora" (`CANCELADA`, `EMISSAO_PROPRIA`, `RESUMO_SEM_XML_COMPLETO`, `SEM_XML`, `XML_ILEGIVEL`, `DIVERGENTE`) | `domain/dominioexport/ExclusionReason`, `NoteEvaluator` |
| ZIP em arquivo temporário apagado sempre, semáforo de exportações, leitura em paralelo (16) com timeout, histórico `dominio_exports` | `DominioExportService`, `PreparedDominioExport`, `DominioExportHistoryService`, V91_85 |
| CSVs UTF-8 com BOM, `;`, datas `dd/MM/aaaa`, hora em Recife | `DominioFiles` |
| CFOP efetivo por item (o da versão retificada, FD-RN-57) | `fiscal_document_items.effective_cfop`, `FiscalDocumentItem#getEffectiveCfop`, `GoodsInvoice#refreshEffectiveCfops` |
| CFOP original do item (do XML do fornecedor) | `fiscal_document_items` via `FiscalDocumentItem#cfop()` (`ItemRow.supplierCfop`) |
| Arquivo retificado: novo a cada retificação, original nunca sobrescrito, ponteiro `rectified_file_path` | RN-06 da spec de retificação, `FiscalXmlFileStorage.storeRectified`, `GoodsInvoice#getRectifiedFilePath` |
| Diálogo de prévia e serviço no front | `taxify-front-dominio/src/app/features/invoices/dominio-export-dialog/`, `core/services/dominio-export.service.ts`, `core/models/dominio-export.model.ts`, `features/companies/company-dominio-history/` |

## 1. Problema e objetivo

**Problema.** A retificação grava o CFOP de **entrada** no `det/prod/CFOP`, que é o campo do emitente. O Domínio, ao importar XML de entrada, converte o CFOP 5/6/7 do emitente para 1/2/3 pela tabela dele; XML que já chega com 1/2/3 é tratado como alterado e cai na exceção (2949) (códigos 921 e 4643 da Central de Soluções Domínio, citados na spec de 07/12). Resultado: a nota retificada, que é justamente a que o Fiscal corrigiu, é a que entra errada. O TXT da spec de 07/12 resolve, mas depende da homologação do leiaute (D-DOM-01) e da tabela de acumuladores preenchida.

**Objetivo.** Um ZIP de XMLs que o Fiscal importa pela Importação Padrão do Domínio, como já faz hoje, em que a nota retificada chega com o CFOP que, depois da conversão do Domínio, vira o CFOP retificado.

**Como medir (no paralelo de 1 mês, 3 a 5 empresas da CS Hub):**
- notas retificadas lançadas no Domínio com CFOP diferente do retificado: meta **0**;
- lançamentos em CFOP de exceção (x949) vindos de nota retificada: meta **0**;
- tempo do Fiscal corrigindo CFOP no Domínio por empresa/mês: antes × depois, meta cair pela metade.

## 2. Usuários e cenário

| Perfil | O que pode | Observação |
|---|---|---|
| ADMIN do escritório | Prévia e exportação de qualquer empresa do escritório | |
| FISCAL | Só das empresas da carteira (`users_companies`) | Fora da carteira = 404 `error.Company.not.found` |
| Usuário de outro escritório | Nada | 404, nunca 403 |
| Plataforma (CS Hub) | Nada pelo console | F1-RN-15 |

- **Permissão:** `INVOICES_VIEW`, como a prévia e o TXT (spec de 07/12).
- **Serviço do plano:** nenhum novo (P-DOM-12). Teste grátis igual.
- **Escritório bloqueado:** prévia e exportação liberadas (leitura; spec SaaS, item 5).
- **Chave desligada:** sem a geral, nada aparece (como hoje). Com a geral ligada e a `TAXIFY_DOMINIO_XML_MIRROR_ENABLED=false`, o formato XML não aparece e as rotas XML respondem 404 `error.dominioExport.xmlMirror.disabled`.
- **Frequência:** fechamento do mês, de 1 a 3 vezes por empresa.

## 3. Histórias
- Como FISCAL, quero exportar as entradas do mês em XML para a Importação Padrão do Domínio e ver as notas retificadas lançadas com o CFOP que eu retifiquei, sem corrigir à mão nem cair no 2949.
- Como FISCAL, quero ver **antes** de exportar, por nota e item, o CFOP do fornecedor, o CFOP retificado e o CFOP que vai no XML, para conferir no paralelo.
- Como FISCAL, quero que a tela e o ZIP deixem claro que esses XMLs foram alterados para o Domínio, para não mandá-los ao cliente nem ao fisco.
- Como Tony, quero que o XML original e o retificado guardados nunca mudem por causa desta exportação.

## 4. Regras de negócio

### 4.1 Quais notas e qual versão

| Regra | Descrição |
|---|---|
| **XES-RN-01 Mesma seleção do TXT** | Empresa única, período obrigatório de até 31 dias pela data de emissão (horário de Recife, `IssuePeriod`), filtros da lista de NF-e (último filtro aplicado) com `direction = ENTRY` e `documentTypes = [NFE]` forçados, limite `TAXIFY_DOMINIO_EXPORT_MAX_DOCUMENTS`. São a DOM-RN-01 a 03 e a DOM-RN-22, reaproveitadas do `DominioExportSelector` sem consulta paralela |
| **XES-RN-02 Versão base** | Por decisão "retificada = tudo com a versão nova": nota com `rectified_file_path` preenchido → a base é o **arquivo retificado mais recente** (o apontado por `rectified_file_path`). Nota sem `rectified_file_path` (nunca retificada ou retificação desfeita, RN-08 da spec de retificação) → a base é o **original** (`xml_file_path`) e ele vai **sem nenhuma alteração** (bytes idênticos) |
| **XES-RN-03 Sem queda silenciosa para o original** | Se a nota tem `rectified_file_path` e o arquivo retificado não pode ser lido, a nota fica de fora com `XML_ILEGIVEL`. **Nunca** se usa o original no lugar, porque ele iria sem a correção |
| **XES-RN-04 Retificada só em NCM ou códigos** | Nota retificada sem nenhum item com CFOP retificado (só NCM, CEST, CST etc., RN-03/04 da retificação) vai com o arquivo retificado **sem alteração** (versão `RETIFICADA`). A assinatura já é inválida nesse arquivo (RN-06 da retificação) |
| **XES-RN-05 Motivos de ficar de fora** | Um motivo por nota, o primeiro desta ordem: `CANCELADA`; `EMISSAO_PROPRIA`; `RESUMO_SEM_XML_COMPLETO`; `SEM_XML` (original expurgado ou sem `xml_file_path`); `DIVERGENTE` (marcada `DIVERGENT`, sem `includeDivergent`, como a DOM-RN-11); `CFOP_RETIFICADO_SAIDA` (XES-RN-08); `CFOP_RETIFICADO_INVALIDO` (XES-RN-08). Descobertos só na geração, porque dependem do arquivo: `XML_ILEGIVEL` (XES-RN-03 ou falha de leitura/timeout); `RETIFICADA_INCONSISTENTE` (XES-RN-10). **Não se aplicam** ao formato XML: `SEM_REGRA`, `REGRA_INVALIDA`, `SEM_IDDEST` e `SEM_ACUMULADOR` (o Domínio aplica a configuração de importação dele) |
| **XES-RN-06 Nota inteira ou nada** | Se qualquer item da nota tem problema (XES-RN-08 ou 10), a nota inteira fica de fora. Nunca sai XML com parte dos itens espelhada |

### 4.2 O espelho

| Regra | Descrição |
|---|---|
| **XES-RN-07 Item com CFOP retificado** | Um item tem CFOP retificado quando, na nota com `rectified_file_path`, o `effective_cfop` do item (FD-RN-57) é **diferente** do CFOP original do item (`ItemRow.supplierCfop`, o do XML do fornecedor), comparados sem espaços. Item com CFOP igual ao original **não muda** (mesmo que comece por 1, 2 ou 3) |
| **XES-RN-08 Validação e cálculo** | Para cada item com CFOP retificado `R` (sem espaços): (a) se `R` casa `^[123]\d{3}$`, o espelho é `E = (1º dígito de R + 4)` seguido dos 3 últimos dígitos de `R`: 1→5, 2→6, 3→7. Ex.: 2124 → **6124**; 1556 → **5556**; 3102 → **7102**. (b) se `R` casa `^[567]\d{3}$` (regra cadastrada com CFOP de saída, aceito pela RN-07 da spec de regras) → a nota fica de fora com `CFOP_RETIFICADO_SAIDA`. (c) qualquer outra coisa (vazio, menos ou mais de 4 dígitos, letra, começa por 0, 4, 8 ou 9) → `CFOP_RETIFICADO_INVALIDO`. Nenhum CFOP é "corrigido" ou inferido |
| **XES-RN-09 Trava final** | Antes de gravar a entrada no ZIP, o gerador confere que todo CFOP escrito casa `^[567]\d{3}$` e que o arquivo gerado difere da base **só** nos dígitos trocados (XES-RN-11). Falhou → erro de programação: a nota sai com `RETIFICADA_INCONSISTENTE`, log `dominio.xmlExport.guard` (ERROR) e a exportação segue com as demais |
| **XES-RN-10 Conferência arquivo × banco** | Na geração, para cada `det` da base retificada: o `nItem` precisa existir entre os itens gravados da nota, e o `prod/CFOP` lido do arquivo precisa ser igual ao `effective_cfop` do item **da seleção** (o mesmo momento da prévia/exportação). Item do banco sem `det` correspondente, `det` sem item no banco, `CFOP` ausente, mais de um `CFOP` no `prod` ou CFOP diferente → `RETIFICADA_INCONSISTENTE`. Corrige-se retificando a nota de novo |
| **XES-RN-11 Só o CFOP muda** | No arquivo gerado, **só** o texto do `det[nItem]/prod/CFOP` dos itens da XES-RN-07 muda, de `R` para `E`. Nada mais: nem declaração XML, codificação, espaços, ordem de atributos, prefixos, comentário da retificação, `Signature`, `protNFe`, outros campos ou outros itens. Como `R` e `E` têm 4 dígitos ASCII, o arquivo gerado tem **o mesmo tamanho em bytes** da base e difere em no máximo 1 byte por item espelhado (o 1º dígito). A troca é feita sobre os bytes da base, localizando cada `CFOP` pela ordem dos `det`, e **não** por reserialização do DOM (que mudaria formatação). Nenhum comentário novo é inserido (P-XES-04) |
| **XES-RN-12 Gerado na hora, nunca gravado** | O XML espelhado existe só dentro do ZIP da resposta. Nunca sobrescreve nem cria arquivo no storage (S3 ou local), nunca muda `rectified_file_path`, `xml_file_path`, `effective_cfop`, `last_rectification_checked_at`, itens, regras ou a trilha da nota. O ZIP é montado em arquivo temporário apagado no fim, no erro e no cancelamento (DOM-RN-24) |
| **XES-RN-13 Momento da seleção** | A exportação refaz a seleção no clique (pode diferir da prévia). Se uma regra for salva durante a exportação e a retificação gerar um arquivo novo, a exportação usa o `rectified_file_path` e o `effective_cfop` lidos na seleção; como o arquivo retificado anterior não é apagado (RN-06), a conferência XES-RN-10 continua válida |
| **XES-RN-14 Sem rateio nem valor** | Nenhum valor, quantidade, base ou alíquota é lido para cálculo nem alterado. A feature não lida com dinheiro |

### 4.3 Avisos da prévia (não tiram a nota)

| Código | Quando | Texto |
|---|---|---|
| `RETIFICACAO_ANTERIOR_A_REGRA` | Nota retificada cujo `last_rectification_checked_at` é anterior à última alteração de alguma regra que se aplica a um item dela (`ProductRuleCheck.rectifiedUnder` falso). Acontece com notas fora do `lookback-days` da rotina | "{n} nota(s) foram retificadas antes da última mudança de regra. O XML vai com o CFOP da retificação guardada. Para usar a regra atual, abra a nota e clique em Retificar." |
| `NAO_RETIFICADA_COM_REGRA` | Nota sem `rectified_file_path` com algum item cujo CFOP esperado pela regra (`OperationCfops.forOperation(regra, idDest)`) difere do original | "{n} nota(s) têm regra de CFOP mas não foram retificadas. Elas vão no XML original e o Domínio usa a conversão dele." |
| `ESPELHO_DIFERENTE_DO_FORNECEDOR` | Item espelhado cujos 3 últimos dígitos de `E` diferem dos do CFOP original do fornecedor (decisão P-XES-02; `sameAsSupplier` continua comparando o CFOP inteiro) | "{n} item(ns) vão com um CFOP que o fornecedor não usou (ex.: 6556 numa nota emitida com 6102). Confira a tabela de conversão do Domínio." |

Os três avisos usam só o banco (regras carregadas uma vez, `ProductRules`).

### 4.4 Conteúdo do ZIP

| Regra | Descrição |
|---|---|
| **XES-RN-15 Nome do ZIP** | `dominio-entradas-xml-{cnpj}-{AAAAMMDD}-a-{AAAAMMDD}.zip`, montado no backend (`Content-Disposition`) |
| **XES-RN-16 XMLs** | Um `{chave}.xml` por nota exportada, na raiz, em ordem de emissão crescente e depois `id`; sem chave ou com nome fora de `[0-9A-Za-z_-]{1,100}` → `{id}.xml`; repetido ganha `-2`, `-3` (EXZ-RN-15). O nome **não** marca a versão (o Domínio lê o conteúdo; a versão está no `_arquivos.csv`, P-XES-04) |
| **XES-RN-17 `_arquivos.csv`** | Uma linha por nota no ZIP: `numero;serie;emissao;chave;arquivo_no_zip;versao;itens_espelhados;sha256`. `versao` = `ORIGINAL`, `RETIFICADA` ou `RETIFICADA_COM_ESPELHO`. `sha256` = SHA-256 (hex minúsculo) dos bytes da entrada no ZIP |
| **XES-RN-18 `_memoria-cfop-espelho.csv`** | Uma linha por item espelhado: `numero;serie;emissao;chave;fornecedor_cnpj;item;codigo_produto;descricao;cfop_fornecedor;cfop_retificado;cfop_espelho;espelho_igual_fornecedor;retificada_em`. `retificada_em` = `last_rectification_checked_at` em Recife, `dd/MM/aaaa HH:mm`. `espelho_igual_fornecedor` = `S`/`N` |
| **XES-RN-19 `_fora-da-exportacao.csv`** | Uma linha por nota fora: `numero;serie;emissao;chave;motivo;itens` (`itens` = `nItem:CFOP` dos itens que causaram `CFOP_RETIFICADO_SAIDA`, `CFOP_RETIFICADO_INVALIDO` ou `RETIFICADA_INCONSISTENTE`, separados por `,`) |
| **XES-RN-20 `_leia-me.txt`** | Empresa, período, filtros em texto, data e hora em Recife, totais por versão e por motivo, e o aviso fixo: "ATENÇÃO: nas notas retificadas, o CFOP de cada item retificado foi trocado pelo espelho de saída (1→5, 2→6, 3→7) para o Domínio converter de volta. Esses XMLs foram alterados pelo Taxify e a assinatura digital deles NÃO é válida. Use estes arquivos só para importar no Domínio (Importação Padrão, NF-e Arquivo XML, Entradas). Não envie ao cliente, ao fisco nem a outro sistema. Não importe também o TXT do Taxify para as mesmas notas, para não duplicar. Confira se a tabela de conversão de CFOP do Domínio usa o padrão 5→1, 6→2, 7→3 para os CFOPs da _memoria-cfop-espelho.csv." |
| **XES-RN-21 Formato dos CSVs** | Os de sempre (DOM-RN-20): UTF-8 com BOM, `;`, CRLF, `dd/MM/aaaa`. Escritos depois dos XMLs, para incluir o que foi descoberto na geração |

### 4.5 Operação, histórico e privacidade

| Regra | Descrição |
|---|---|
| **XES-RN-22 Concorrência** | Mesmo semáforo do TXT (`TAXIFY_DOMINIO_EXPORT_MAX_CONCURRENT`, por instância; com duas instâncias o teto real é 4). A terceira recebe 429 `error.export.busy`. A prévia não usa o semáforo. Sem estado compartilhado entre instâncias: nada a travar |
| **XES-RN-23 Leitura** | Bases lidas em paralelo (até `TAXIFY_DOMINIO_EXPORT_READ_PARALLELISM`, padrão 16), com o timeout de leitura existente (`read-timeout-seconds`); estourou → `XML_ILEGIVEL` |
| **XES-RN-24 Histórico** | Toda exportação concluída grava em `dominio_exports` com `format = XML_ESPELHO`, `mirrored_notes`, `mirrored_items`, contagens por motivo e `file_sha256` = SHA-256 do `_arquivos.csv` (que traz o hash de cada XML). Não grava arquivo, chave nem CNPJ de fornecedor. Falha no histórico não derruba a exportação (como no TXT) |
| **XES-RN-25 Isolamento** | `CompanyValidation#checkExist` antes de tudo: outro escritório ou fora da carteira = 404. Itens, regras e arquivos lidos são só da empresa validada |
| **XES-RN-26 Saídas que não mudam** | O espelho **só** existe nas rotas `/dominio-exports/xml*`. "Exportar XML" (EXZ), "Baixar XML", `GET /{id}/xml?retificado=`, a prévia do TXT, a tela de produtos da nota e a apuração continuam como hoje |
| **XES-RN-27 Sem dado sensível em log nem serviço externo** | Log só com ids, contagens e tempos (seção 9). Nada sai para serviço externo |

## 5. Relação com o TXT (recomendação da P-XES-01, aplicada)

**Recomendação:** um botão só, "Exportar para o Domínio", com **"Formato"** no diálogo:
- **XML (Importação Padrão do Domínio)**: **padrão**. Notas retificadas com o CFOP espelho; as demais no original.
- **TXT (Leiaute com Separador)**: opção, rotulada "em homologação" enquanto a D-DOM-01 não fechar. Só aparece quando o leiaute está configurado (`txtAvailable`, seção 6.1).

**Por quê:**
1. O XML segue o caminho que o Fiscal já usa no Domínio (fornecedores, produtos e acumuladores pela configuração da Importação Padrão); não exige a tabela de acumuladores nem os códigos do leiaute.
2. O TXT continua sendo o caminho sem alterar XML e o único que leva o CFOP da **regra atual** a uma nota **não retificada**. Vale como plano B se a D-XES-01 falhar.
3. Os dois têm critérios diferentes e o diálogo deixa isso explícito: no XML, o CFOP vem da **retificação guardada**; no TXT, da **regra no momento da exportação** (DOM-RN-09). Por isso a prévia é própria de cada formato.

**Alternativas descartadas:** dois botões (confunde e duplica o filtro); só XML (perde o TXT já implementado e o plano B); XML e TXT no mesmo ZIP (convite a importar duas vezes).

## 6. Contrato da API
Todas as rotas ficam sob `/api/v1/dominio-exports`, com `INVOICES_VIEW`. Erros no formato único `{timestamp, status, code, message, details}`, com os campos extras no topo.

### 6.1 `GET /dominio-exports/settings` (alterada, aditiva)
```json
{
  "enabled": true,
  "maxDocuments": 5000,
  "accumulatorRequired": true,
  "formats": ["XML_ESPELHO", "TXT"],
  "defaultFormat": "XML_ESPELHO",
  "txtAvailable": true,
  "xmlMirrorAvailable": true
}
```
- `xmlMirrorAvailable` = chave geral **e** `TAXIFY_DOMINIO_XML_MIRROR_ENABLED`.
- `txtAvailable` = chave geral **e** leiaute com os campos obrigatórios preenchidos (o mesmo teste do 503 `layout.notConfigured`).
- `formats` = os disponíveis, XML primeiro. `defaultFormat` = `XML_ESPELHO` se disponível, senão `TXT`, senão `null`.
- Chave geral desligada: `{ "enabled": false }`, como hoje.

### 6.2 `POST /dominio-exports/xml/preview`
- `@ReadOnlyOperation`. Só lê o banco (nenhum XML).
- **Corpo:** o `Filter` atual (`XmlSearchFilterDTO` + `includeDivergent`) mais `page` (padrão 0) e `size` (padrão 50, máximo 200) da lista de itens. `direction`, `documentTypes` e `pagination` do filtro são ignorados.

Resposta 200:
```json
{
  "companyId": "7d1f3c0e-0000-4000-8000-000000000001",
  "periodStart": "2026-11-01",
  "periodEnd": "2026-11-30",
  "notesInFilter": 120,
  "exportableNotes": 112,
  "byVersion": { "ORIGINAL": 90, "RETIFICADA": 4, "RETIFICADA_COM_ESPELHO": 18 },
  "mirroredItems": 41,
  "excludedByReason": [
    { "reason": "CANCELADA", "notes": 2 },
    { "reason": "DIVERGENTE", "notes": 3 },
    { "reason": "CFOP_RETIFICADO_SAIDA", "notes": 3 }
  ],
  "warnings": [
    { "code": "ESPELHO_DIFERENTE_DO_FORNECEDOR", "notes": 7, "items": 9 },
    { "code": "RETIFICACAO_ANTERIOR_A_REGRA", "notes": 1, "items": 0 }
  ],
  "mirrorSummary": [
    { "supplierCfop": "6102", "rectifiedCfop": "2556", "mirrorCfop": "6556", "sameAsSupplier": false, "operationChanged": true, "notes": 7, "items": 9 },
    { "supplierCfop": "6124", "rectifiedCfop": "2124", "mirrorCfop": "6124", "sameAsSupplier": true, "operationChanged": false, "notes": 11, "items": 32 }
  ],
  "items": {
    "content": [
      {
        "documentId": "a1b2...", "number": "9101", "series": "1", "issueDate": "2026-11-03",
        "accessKey": "26261111444777000161550010000091011000091010",
        "supplierDocument": "11444777000161", "supplierName": "FORNECEDOR EXEMPLO LTDA",
        "itemNumber": 1, "productCode": "KIT-01", "description": "KIT EXEMPLO",
        "supplierCfop": "6124", "rectifiedCfop": "2124", "mirrorCfop": "6124",
        "sameAsSupplier": true, "operationChanged": false, "status": "ESPELHO"
      }
    ],
    "page": 0, "size": 50, "totalElements": 47
  },
  "limit": 5000
}
```
- `operationChanged` (em cada item e em cada linha de `mirrorSummary`): `true` quando os 3 últimos dígitos do CFOP no XML diferem dos do CFOP do fornecedor (decisão P-XES-02). É o flag do selo de alerta da tela; `sameAsSupplier` compara o CFOP inteiro e não serve para isso (ex.: 5102 retificado 2102 vai como 6102: `sameAsSupplier = false`, `operationChanged = false`). Bate com o aviso `ESPELHO_DIFERENTE_DO_FORNECEDOR`.
- `items` lista os itens com CFOP retificado (XES-RN-07) das notas da seleção que não saíram por motivo anterior ao CFOP (`CANCELADA` … `DIVERGENTE`). `status`: `ESPELHO`, `CFOP_RETIFICADO_SAIDA` (`mirrorCfop` = `null`) ou `CFOP_RETIFICADO_INVALIDO` (`mirrorCfop` = `null`).
- **Ordenação:** `items` por emissão crescente, número, série e `itemNumber`; `mirrorSummary` por `rectifiedCfop`, depois `supplierCfop`; `excludedByReason` na ordem da XES-RN-05; `warnings` na ordem da 4.3.
- `byVersion` não conta as notas de fora. `notesInFilter = exportableNotes + Σ excludedByReason.notes`.
- Cada página refaz a seleção (só banco); o QA mede o tempo com 5.000 notas (Q-XES-03).
- `supplierDocument` e `supplierName` vão na resposta porque o usuário já os vê na lista; **nunca em log**.

### 6.3 `POST /dominio-exports/xml`
- `@ReadOnlyOperation` (grava só o histórico técnico, como o TXT).
- **Corpo:** o mesmo da prévia (`page`/`size` ignorados).
- **Resposta 200:** `application/zip` (seção 4.4) com `Content-Disposition`, `Cache-Control: no-store` e os cabeçalhos `X-Export-Id`, `X-Export-Notes` (no ZIP), `X-Export-Mirrored-Notes`, `X-Export-Mirrored-Items` e `X-Export-Excluded` (inclui os descobertos na geração).
- As recusas saem como JSON antes de qualquer byte (o ZIP é montado no temporário antes do envio).

### 6.4 `GET /dominio-exports?companyId=&page=&size=` (alterada, aditiva)
Cada linha ganha `format` (`TXT` ou `XML_ESPELHO`), `mirroredNotes` e `mirroredItems` (`null` no TXT). Linhas antigas: `format = TXT`.

### 6.5 Codes

| Code | Status | Extras | Mensagem (pt) |
|---|---|---|---|
| `error.dominioExport.xmlMirror.disabled` (novo) | 404 | | Exportação em XML para o Domínio não disponível. |
| `error.dominioExport.disabled` | 404 | | (texto atual) |
| `error.dominioExport.filter.invalid` | 400 | `invalidField` | (texto atual); `size` acima de 200 → `invalidField = size` |
| `error.dominioExport.empty` | 422 | | (texto atual) |
| `error.dominioExport.too.many` | 422 | `total`, `limit` | (texto atual) |
| `error.dominioExport.nothing.exportable` | 422 | `total`, `excludedByReason` | (texto atual). Também quando todas as notas caem fora só na geração |
| `error.export.busy` | 429 | | (texto atual) |
| `error.Company.not.found` | 404 | | (texto atual) |

Textos dos motivos novos na tela:

| Motivo | Texto |
|---|---|
| `CFOP_RETIFICADO_SAIDA` | Retificada com CFOP de saída (corrija a regra para um CFOP de entrada) |
| `CFOP_RETIFICADO_INVALIDO` | Retificada com CFOP inválido |
| `RETIFICADA_INCONSISTENTE` | XML retificado diferente do Taxify (retifique a nota de novo) |

## 7. Modelo de dados
- **Nenhuma coluna nova em `fiscal_documents` ou `fiscal_document_items`.** A seleção acrescenta à projeção `NoteRow` o `rectified_file_path` e o `last_rectification_checked_at`, e à `ItemRow` o `effective_cfop` (já coberto por `idx_fdi_document_effective_cfop`, com `document_id` na frente). Itens em lotes de 500, sem N+1.
- **Migration V91_86** (provisória: acima da V91_85 desta branch; renumerar no merge se colidir, como a fila pede para o Asaas), em `dominio_exports`:
  - `format varchar(20) not null default 'TXT'`;
  - `mirrored_notes int null`, `mirrored_items int null`.
  - Tabela pequena (dezenas de linhas por empresa/ano): `ALTER` sem impacto.

## 8. Variáveis de ambiente

| Variável | Padrão | Quem liga |
|---|---|---|
| `TAXIFY_DOMINIO_XML_MIRROR_ENABLED` (`taxify.dominio-export.xml-mirror-enabled`) | `false` | Tony, depois da D-XES-01 |
| `TAXIFY_DOMINIO_EXPORT_ENABLED` (existente) | `false` | Tony (precisa estar ligada também) |
| As demais `TAXIFY_DOMINIO_EXPORT_*` | as atuais | sem mudança |

Ligar só o XML (sem o TXT) funciona: com o leiaute vazio, `txtAvailable = false` e o diálogo mostra só o XML.

## 9. Logs
Nunca: CNPJ, chave, número da nota, nome, código de produto, CFOP por nota, valor, caminho de arquivo ou nome de entrada do ZIP.

| Evento | Nível | Campos |
|---|---|---|
| `dominio.xmlExport.preview` | INFO | `firmId`, `companyId`, `userId`, `notesInFilter`, `exportable`, `mirroredNotes`, `mirroredItems`, contagem por motivo, `ms` |
| `dominio.xmlExport.done` | INFO | `exportId`, `firmId`, `companyId`, `userId`, `notes`, `mirroredNotes`, `mirroredItems`, `excluded`, `bytes`, `ms` |
| `dominio.xmlExport.inconsistent` | WARN | `exportId`, `documentId`, `itemNumber`, `kind` (`MISSING_ITEM`, `EXTRA_DET`, `CFOP_MISMATCH`, `NO_CFOP`, `MULTIPLE_CFOP`) |
| `dominio.xmlExport.guard` | ERROR | `exportId`, `documentId`, `itemNumber` (XES-RN-09) |
| `dominio.xmlExport.failed` | ERROR | `firmId`, `companyId`, classe da exceção, `ms` (sem mensagem crua) |

## 10. Tela (front, `C:\workspace\taxify-front-dominio`)
- **Botão** "Exportar para o Domínio" na lista de NF-e: como hoje (spec de 07/12, seção 11), visível quando `settings.enabled` e `formats` não vazio.
- **Diálogo** "Exportar entradas para o Domínio":
  1. **Formato** (botões segmentados), só quando há dois: "XML (Importação Padrão)" selecionado por padrão e "TXT (Leiaute com Separador, em homologação)". Trocar o formato refaz a prévia do formato. O TXT mostra a prévia atual, sem mudança.
  2. No XML, **aviso fixo** (alerta amarelo, sempre visível, não fechável): "Atenção: nas notas retificadas, o XML foi **alterado para o Domínio**: o CFOP de cada item retificado vai trocado pelo espelho de saída (ex.: 2124 → 6124), para o Domínio converter de volta. A assinatura digital desses XMLs fica inválida. Use estes arquivos só para importar no Domínio; não envie ao cliente nem ao fisco. As notas não retificadas vão no XML original."
  3. Cartões: "No filtro", "Vão para o arquivo" (com "{a} originais · {b} retificadas · {c} com CFOP espelho") e "Ficam de fora".
  4. Caixa "Incluir notas marcadas com divergência" (refaz a prévia).
  5. Avisos da 4.3.
  6. Tabela "CFOPs trocados" (`mirrorSummary`): CFOP do fornecedor, CFOP retificado, CFOP no XML, notas, itens; linha com `operationChanged = true` marcada "diferente do fornecedor".
  7. Tabela paginada "Itens retificados" (`items`, 50 por página): nota (número/série), emissão, fornecedor, item, produto, CFOP do fornecedor, CFOP retificado, **CFOP no XML**; `status` diferente de `ESPELHO` em vermelho com o texto do motivo e link para a nota.
  8. "Ficam de fora" por motivo.
  9. "Cancelar" e "Exportar" (desabilitado com 0 exportáveis).
- **Depois do download:** toast "{n} XML(s) para o Domínio, {c} com CFOP espelho. {m} nota(s) ficaram de fora: veja _fora-da-exportacao.csv no ZIP." (sem a parte de fora quando `m = 0`).
- **Erros:** codes da 6.5 em toast, lidos com `withJsonErrorBody` (download em blob).
- **Histórico** da empresa (`company-dominio-history`): coluna "Formato" (XML/TXT) e "Itens espelhados".

## 11. Critérios de aceite

| CA | Dado / Quando / Então | RN |
|---|---|---|
| CA-XES-01 | Dada uma nota retificada com item de CFOP original 6124 e retificado 2124, quando exporta em XML, então a entrada do ZIP tem `<CFOP>6124</CFOP>` no item e difere do arquivo retificado só nesse dígito | 07, 08, 11 |
| CA-XES-02 | Dada uma nota não retificada, quando exporta, então a entrada do ZIP tem o mesmo SHA-256 do original | 02 |
| CA-XES-03 | Dada uma nota retificada só em NCM, quando exporta, então a entrada tem o mesmo SHA-256 do arquivo retificado e `versao = RETIFICADA` | 04 |
| CA-XES-04 | Dado um item retificado com 6405 (regra de saída), quando a prévia roda, então a nota fica fora com `CFOP_RETIFICADO_SAIDA` e o item aparece com esse `status` | 05, 08 |
| CA-XES-05 | Dado qualquer XML gerado, então todo CFOP trocado casa `^[567]\d{3}$` e nenhum item não retificado muda | 08, 09 |
| CA-XES-06 | Dado o arquivo retificado com CFOP diferente do `effective_cfop`, quando exporta, então a nota sai só no `_fora-da-exportacao.csv` com `RETIFICADA_INCONSISTENTE` e o resto exporta | 10 |
| CA-XES-07 | Dado o arquivo retificado ilegível, quando exporta, então a nota fica fora com `XML_ILEGIVEL` e o original **não** entra no lugar | 03 |
| CA-XES-08 | Dada qualquer exportação, então o original e o retificado guardados mantêm o SHA-256, o storage não ganha arquivo novo e nenhuma coluna da nota ou dos itens muda | 12 |
| CA-XES-09 | Dada a prévia, então cada item retificado mostra CFOP do fornecedor, retificado e espelho, com paginação e ordem da 6.2 | 6.2 |
| CA-XES-10 | Dado o ZIP, então traz `_arquivos.csv`, `_memoria-cfop-espelho.csv`, `_fora-da-exportacao.csv` (quando há) e `_leia-me.txt` com o aviso da XES-RN-20 | 15 a 21 |
| CA-XES-11 | Dado o formato XML, então o aviso fixo de XML alterado aparece no diálogo | 10 (seção) |
| CA-XES-12 | Dado o FISCAL sem a empresa na carteira ou o usuário de outro escritório, quando chama a prévia ou a exportação XML, então 404 | 25 |
| CA-XES-13 | Dado o escritório bloqueado, quando exporta em XML, então recebe o ZIP | 2 (seção) |
| CA-XES-14 | Dada a `TAXIFY_DOMINIO_XML_MIRROR_ENABLED=false`, então `formats` não tem `XML_ESPELHO` e as rotas XML respondem 404 `error.dominioExport.xmlMirror.disabled` | 6.1 |
| CA-XES-15 | Dada uma exportação XML concluída, então `dominio_exports` tem `format = XML_ESPELHO`, as contagens e o SHA-256 do `_arquivos.csv`, e o log não tem CNPJ, chave nem número | 24, 27 |
| CA-XES-16 | Dados os dois formatos disponíveis, quando abre o diálogo, então o XML vem selecionado e o TXT é opção | 5 (seção) |
| CA-XES-17 | Dado "Exportar XML" (EXZ) e "Baixar XML" da mesma nota retificada, então continuam sem espelho | 26 |
| CA-XES-18 | **Homologação (D-XES-01):** dado o ZIP da empresa de teste importado no Domínio, então cada nota retificada é lançada com o CFOP retificado e as não retificadas como hoje | D-XES-01 |

## 12. Casos de teste
Dados fictícios:
- empresa E: CNPJ 11.222.333/0001-81, em PE, escritório A; empresa G no escritório B;
- fornecedor F1: CNPJ 11.444.777/0001-61, no RN; fornecedor F2: CNPJ 12.345.678/0001-95, em PE;
- `fiscal@exemplo.test` (carteira só E) e `admin@exemplo.test`.

| CT | Cenário | Esperado | CA |
|---|---|---|---|
| CT-XES-01 | Nota 9101 de F1, `idDest=2`, item 1 `KIT-01` CFOP 6124; regra 2124; retificada (base com `<CFOP>2124</CFOP>`) | XML com 6124 no item 1; mesmo tamanho do retificado; 1 byte diferente (`2`→`6`); `sameAsSupplier = S`; `versao = RETIFICADA_COM_ESPELHO` | 01 |
| CT-XES-02 | Nota 9102 de F1, `idDest=2`: item 1 `PARAF-8` 6102 retificado 2556; item 2 `CABO-01` 6102 sem regra | Item 1 → 6556 (`sameAsSupplier = N`, aviso `ESPELHO_DIFERENTE_DO_FORNECEDOR` 1 nota/1 item); item 2 continua 6102; 1 byte diferente no arquivo | 01, 05 |
| CT-XES-03 | Nota 9103 de F2, `idDest=1`, `LUVA-01` 5102 retificado 1556 | 5556 | 01 |
| CT-XES-04 | Teste de propriedade: todo `R` de 1000 a 3999 | `E` = `R + 4000` (1º dígito + 4), sempre `^[567]\d{3}$`; 0xxx, 4xxx, 8xxx, 9xxx, `"212"`, `"21A4"`, `""`, `null` → `CFOP_RETIFICADO_INVALIDO`; 5000 a 7999 → `CFOP_RETIFICADO_SAIDA` | 05 |
| CT-XES-05 | Nota 9104 não retificada | SHA-256 da entrada = do original; `versao = ORIGINAL` | 02 |
| CT-XES-06 | Nota 9105 retificada só em NCM (CFOP igual ao original) | SHA-256 = do retificado; `versao = RETIFICADA`; não aparece em `items` | 03 |
| CT-XES-07 | Nota 9106 de F1, `idDest=2`, regra 5405 → retificada com 6405 | Fora `CFOP_RETIFICADO_SAIDA`; `items` com `status = CFOP_RETIFICADO_SAIDA`, `mirrorCfop = null`; CSV com `itens = 1:6405` | 04 |
| CT-XES-08 | Nota 9107 com 2 itens retificados: item 1 2124 (ok) e item 2 `212` (regra mal cadastrada) | Nota inteira fora `CFOP_RETIFICADO_INVALIDO`; item 1 também não sai | 04, 06 |
| CT-XES-09 | Nota 9108: `effective_cfop` do item 1 = 2124, mas o arquivo retificado tem 2102 | Fora só no CSV com `RETIFICADA_INCONSISTENTE`; log `inconsistent` com `kind = CFOP_MISMATCH` e só ids; as demais exportam | 06 |
| CT-XES-10 | Nota 9109: arquivo retificado com um `det` a mais que os itens gravados | `RETIFICADA_INCONSISTENTE`, `kind = EXTRA_DET` | 06 |
| CT-XES-11 | Nota 9110: storage falso falha ao ler o retificado (o original existe) | Fora `XML_ILEGIVEL`; o storage nunca é lido no caminho do original dessa nota | 07 |
| CT-XES-12 | Exportação com as notas 9101 a 9105 | SHA-256 do original e do retificado de cada nota antes = depois; contagem de objetos do storage antes = depois; `effective_cfop`, `rectified_file_path` e `last_rectification_checked_at` iguais | 08 |
| CT-XES-13 | Nota 9101 com `CFOP` precedido de espaços e quebra de linha, declaração `<?xml version="1.0" encoding="UTF-8"?>`, comentário da retificação, `Signature` e `protNFe` | Só o dígito muda; diff byte a byte = 1 posição | 01, 05 |
| CT-XES-14 | Concorrência: regra de `KIT-01` salva durante a exportação (storage falso segura a leitura num latch; o listener grava novo retificado) | A exportação usa o arquivo e o `effective_cfop` da seleção; sai consistente; o arquivo anterior continua no storage | 06 |
| CT-XES-15 | Nota 9111 cancelada, 9112 própria, 9113 `DIVERGENT` (sem e com `includeDivergent`) | `CANCELADA`, `EMISSAO_PROPRIA`; `DIVERGENTE` sem a opção, exportável com ela | 05 |
| CT-XES-16 | Nota 9114 retificada em 01/11 com regra 1102 (→2102); regra muda para 1556 em 05/12; nota fora do `lookback-days`; exporta em 10/12 | Vai com 6102 (espelho da retificação guardada); aviso `RETIFICACAO_ANTERIOR_A_REGRA` = 1 nota | 09 |
| CT-XES-17 | Nota 9115 não retificada, item 6102 com regra 1556 | Original; aviso `NAO_RETIFICADA_COM_REGRA` = 1 | 02 |
| CT-XES-18 | Prévia com 120 itens retificados, `size=50` | 3 páginas (50, 50, 20), ordem emissão/número/série/item; `size=201` → 400 `invalidField = size` | 09 |
| CT-XES-19 | Virada de mês e fuso: `dhEmi` 2026-11-30T23:30-03:00 e 2026-12-01T00:10-03:00; período 01/11 a 30/11 | Só a primeira | 01 (RN) |
| CT-XES-20 | Período de 45 dias; filtro com 5.001 notas; filtro vazio; todas fora | 400 `filter.invalid`; 422 `too.many` (5001/5000); 422 `empty`; 422 `nothing.exportable` | 6.5 |
| CT-XES-21 | 3 exportações simultâneas na instância (limite 2), uma TXT e duas XML | A 3ª recebe 429 (semáforo compartilhado) | 22 |
| CT-XES-22 | ADMIN do escritório B pede a prévia XML de E; FISCAL de A com carteira sem E | 404 nos dois; nenhum log com dado de E | 12 |
| CT-XES-23 | Escritório A bloqueado | Prévia e exportação 200 | 13 |
| CT-XES-24 | `TAXIFY_DOMINIO_XML_MIRROR_ENABLED=false` com a geral ligada e leiaute configurado | `formats = ["TXT"]`, `defaultFormat = TXT`; `POST /xml` → 404 `xmlMirror.disabled` | 14 |
| CT-XES-25 | Leiaute vazio e espelho ligado | `formats = ["XML_ESPELHO"]`, `txtAvailable = false`; exportação XML 200 | 16 |
| CT-XES-26 | Exportação concluída | Linha em `dominio_exports` com `format = XML_ESPELHO`, `mirrored_notes`, `mirrored_items` e SHA-256 do `_arquivos.csv` do ZIP; grep no log sem `11222333000181`, `11444777000161`, chave de 44 dígitos nem `9101` | 15 |
| CT-XES-27 | Depois da exportação, "Exportar XML" (EXZ) e "Baixar XML ?retificado=true" da nota 9101 | Continuam com 2124 | 17 |
| CT-XES-28 | Duas instâncias exportam a mesma empresa ao mesmo tempo | As duas 200, ZIPs com o mesmo `_arquivos.csv` (exceto data/hora do leia-me); duas linhas no histórico | 22 |

## 13. Tarefas por agente
O contrato está fechado: backend e front podem rodar em paralelo (front com mock da 6.1 e 6.2).

### Backend (dev-backend-taxify, worktree `C:\workspace\taxify-dominio`)

| Tarefa | Descrição | Esforço | Depende |
|---|---|---|---|
| B-XES-01 | Propriedade `xml-mirror-enabled` (yaml, `application-default.yaml`, compose sem ligar), `settings` com `formats`/`defaultFormat`/`txtAvailable`/`xmlMirrorAvailable`, code `xmlMirror.disabled` pt/en, motivos novos em `ExclusionReason` | P | — |
| B-XES-02 | `CfopMirror` puro: `mirror(R)` → `E` ou motivo (XES-RN-08), com o teste de propriedade CT-XES-04 | P | — |
| B-XES-03 | Projeções com `rectified_file_path`, `last_rectification_checked_at` e `effective_cfop`; avaliador do formato XML (XES-RN-05 a 08, avisos 4.3, só banco); `POST /xml/preview` com paginação dos itens | M | B-XES-01, 02 |
| B-XES-04 | `CfopMirrorWriter`: lê os bytes da base, localiza o `det[nItem]/prod/CFOP` pela ordem dos `det` (StAX para validar, troca sobre os bytes), confere XES-RN-10 e a trava XES-RN-09 (mesmo tamanho; diferenças só nas posições dos dígitos). Testes CT-XES-01, 02, 09, 10, 13 com XMLs fictícios assinados de teste | M | B-XES-02 |
| B-XES-05 | `POST /dominio-exports/xml`: semáforo comum, leitura paralela com timeout, ZIP temporário (XMLs, `_arquivos.csv`, `_memoria-cfop-espelho.csv`, `_fora-da-exportacao.csv`, `_leia-me.txt`), cabeçalhos, histórico (V91_86, `format`, `mirrored_*`) e rota 6.4. Logs da seção 9 | M | B-XES-03, 04 |
| B-XES-06 | Testes de integração: CT-XES-05 a 08, 11, 12, 14 a 28 (storage falso que conta leituras e gravações) | M | B-XES-05 |

### Frontend (dev-frontend-taxify, `C:\workspace\taxify-front-dominio`)

| Tarefa | Descrição | Esforço | Depende |
|---|---|---|---|
| F-XES-01 | Modelos e serviço: `settings` novo, `xmlPreview(filter, page, size)`, `exportXml(filter)` (blob, nome do `Content-Disposition`, cabeçalhos `X-Export-*`), histórico com `format` | P | contrato |
| F-XES-02 | Diálogo: seletor de formato (XML padrão), aviso fixo, cartões por versão, avisos, "CFOPs trocados", "Itens retificados" paginada, motivos novos, toast | M | F-XES-01 |
| F-XES-03 | Histórico da empresa: colunas "Formato" e "Itens espelhados" | P | F-XES-01 |
| F-XES-04 | Testes (Karma/Jasmine): XML selecionado por padrão, só um formato sem seletor, aviso sempre visível no XML, paginação, troca de formato refaz a prévia, erros 404/422/429 com o `message` | P | F-XES-02, 03 |

### QA (qa-taxify)

| Tarefa | Descrição | Depende |
|---|---|---|
| Q-XES-01 | CT-XES-01 a 28 por HTTP real no `taxify_dev`, com dados fictícios | B-XES-06 |
| Q-XES-02 | Front: estados do diálogo, aviso, paginação, toasts | F-XES-04 |
| Q-XES-03 | Tempo da prévia (por página) e da exportação com 5.000 notas e 500 retificadas, com a memória da EC2 (Xmx640m) | B-XES-05 |
| Q-XES-04 | **D-XES-01** com o Fiscal (seção 14.1) e paralelo de 1 mês (3 a 5 empresas da CS Hub), comparando CFOP lançado × CFOP retificado por nota | ligar para a CS Hub |

## 14. Pré-requisitos de go-live, riscos e fora do escopo

### 14.1 Pré-requisitos
**D-XES-01 Homologação no Domínio** (Fiscal + QA, empresa de teste do Domínio da CS Hub). Importar pela Importação Padrão um ZIP com: uma nota não retificada; uma retificada com espelho igual ao do fornecedor (6124 → 2124); uma com espelho diferente (6102 retificado 2556 → 6556); uma retificada só em NCM. Responder:
1. O Domínio aceita XML com assinatura inválida? (Indício a favor: a NF-e 508 retificada foi importada e lançada em 2949, spec de 07/12, 1.1. A confirmar.)
2. O 6124 virou 2124 e o 6556 virou 2556?
3. A opção "importar conforme o CFOP do cadastro do produto" (código 882) está desligada nas empresas? Se ligada, o CFOP do XML é ignorado.
4. Há exceção por produto ou fornecedor na guia *Entradas > CFOP* (código 921) que mude algum CFOP espelho? Listar.
5. A nota já importada antes é recusada ou duplicada?
6. Comportamento igual no Domínio Local e no Web (P-DOM-13)?

**D-XES-02:** aprovação do Tony para ligar `TAXIFY_DOMINIO_XML_MIRROR_ENABLED` (e a geral) na EC2, primeiro só para a CS Hub.

Sem jurídico, SES ou infra novos.

### 14.2 Riscos
| Risco | Mitigação |
|---|---|
| Tabela de conversão do Domínio diferente do padrão (exceção por produto/fornecedor, relação personalizada) leva o espelho a outro CFOP | D-XES-01 itens 3 e 4; aviso no leia-me; `_memoria-cfop-espelho.csv`; paralelo |
| XML espelhado enviado para fora do Domínio (cliente, fisco) | Aviso fixo na tela e no leia-me; o ZIP só sai desta rota; EXZ e "Baixar XML" não mudam |
| CFOP espelho sem correspondente na tabela oficial (P-XES-02) cai na exceção do Domínio | Aviso `ESPELHO_DIFERENTE_DO_FORNECEDOR`; D-XES-01; P-XES-02 na fase 2 |
| Retificação desatualizada (nota fora do `lookback-days`) | Aviso `RETIFICACAO_ANTERIOR_A_REGRA` com a orientação de retificar de novo |
| Importar o TXT e o XML das mesmas notas duplica | Leia-me; um formato por exportação; histórico com o formato |
| Reserialização mudar o XML além do CFOP | Troca sobre os bytes e trava de tamanho/posições (XES-RN-09, 11) |

### 14.3 Fora do escopo
- Gravar o XML espelhado, reassinar XML ou mudar a retificação.
- Retificar na hora da exportação (o aviso orienta o botão "Retificar" da nota).
- Espelho para nota não retificada a partir da regra (é o TXT).
- CT-e, NFS-e, saídas e notas de emissão própria.
- Marcar a nota como "exportada para o Domínio" (P-DOM-14).
- Validar o espelho contra a tabela oficial de CFOP (P-XES-02, fase 2).
- Exportar a carteira inteira num clique.

## 15. Perguntas em aberto
Nenhuma bloqueia o desenvolvimento. Ligar na EC2 depende da D-XES-01 e da D-XES-02.

### 15.1 Com recomendação aplicada (confirmar com o Tony)

| P | Pergunta | Opções | Recomendação | Impacto se for diferente |
|---|---|---|---|---|
| **P-XES-01** (Tony) | Como o XML convive com o TXT? | (a) um botão com "Formato", XML padrão e TXT opção; (b) dois botões; (c) só XML; (d) XML e TXT no mesmo ZIP | **(a)** (seção 5) | (b) muda só o front; (c) remove a F do TXT e o plano B; (d) risco de duplicar no Domínio |
| **P-XES-02** (DECIDIDA pelo Tony em 10/12/2026: validar só o formato do espelho e avisar quando o espelho não for o direto do CFOP do fornecedor, isto é, quando os três últimos dígitos mudam; tabela oficial na fase 2) (Fiscal, regra fiscal) | O espelho precisa existir na tabela oficial de CFOP? Há CFOPs de entrada cujo número com 5/6/7 na frente pode não existir como CFOP de saída (a confirmar pelo Fiscal na tabela oficial, Anexo do Convênio s/nº de 15/12/1970, com os Ajustes SINIEF vigentes) | (a) fase 1 só valida o formato e mostra o aviso; (b) tabela oficial versionada no Taxify e espelho inexistente → nota fora com motivo `ESPELHO_INEXISTENTE` | **(a) agora, (b) na fase 2 se a D-XES-01 ou o paralelo mostrarem caso real.** O Domínio converte pela tabela dele, e o que importa é a relação existir lá; o Taxify não tem tabela oficial de CFOP hoje | (b) exige carregar a tabela com fonte e vigência (esforço M) e muda a XES-RN-08 |
| **P-XES-03** (Tony) | Retificação desatualizada em relação à regra atual: só avisar ou retificar na hora da exportação? | (a) aviso; (b) retificar antes de exportar | **(a)**: a exportação é leitura e não deve gravar retificação nem trilha; o aviso diz como resolver | (b) muda a XES-RN-12 e faz a exportação gravar arquivo e trilha |
| **P-XES-04** (Tony) | Marcar o XML alterado: comentário novo dentro do XML ou sufixo no nome do arquivo? | (a) nada no XML nem no nome; a versão vai no `_arquivos.csv` e o aviso na tela e no leia-me; (b) comentário "Espelho para o Domínio"; (c) sufixo `-dominio` no nome | **(a)**: o Tony pediu que nada mais mude no XML; o comentário da retificação já avisa da assinatura | (b) quebra a trava de tamanho (ajustar XES-RN-11); (c) só muda o nome da entrada |
| **P-XES-05** (Tony) | Notas retificadas só em NCM/códigos vão com o retificado (assinatura inválida, sem CFOP 1/2/3)? | (a) sim, "retificada = tudo com a versão nova"; (b) vão no original | **(a)**, coerente com a decisão de 10/12 e com a memória "retificada = tudo com a versão nova" | (b) o Domínio lança o NCM/CST do fornecedor; muda a XES-RN-04 |
| **P-XES-06** (Fiscal) | Nota com item retificado para CFOP de saída (regra cadastrada com 5/6/7) | (a) fora com motivo; (b) mandar o próprio CFOP de saída sem espelho | **(a)**, como o Tony pediu; a prévia mostra o item para corrigir a regra | (b) muda a XES-RN-08 |

## 16. Fontes
- Conversão de CFOP na importação de XML de entradas e CFOP de exceção: Central de Soluções Domínio, [código 921](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=921); XML com CFOP 1/2/3 tratado como alterado: [código 4643](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=4643); importar conforme o CFOP do produto: [código 882](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=882). Consultados para a spec de 07/12/2026; o comportamento real é confirmado na D-XES-01.
- Retificação (RN-03, RN-06, RN-08, RN-13): [spec de retificação](2026-11-26-retificacao-e-trilha-de-auditoria.md). CFOP efetivo: FD-RN-57 (`FiscalDocumentItem`, `EffectiveCfops`).
