# Importação de certificados A1 em lote

- **Data:** 2026-12-02
- **Pedido:** Tony, em 2026-12-02. O escritório tem uma pasta no Drive com mais de 200 certificados A1 (.pfx), um por empresa, e hoje cadastra um por um.
- **Autor:** po-taxify
- **Prefixo:** `CI-` (Certificados em lote: Importação)

## 0. Status e decisões

| Item | Situação |
|---|---|
| Backend (B-CI-01 a B-CI-07) | **Pronto para implementar.** Nenhuma pergunta bloqueia o dev |
| Frontend (F-CI-01 a F-CI-03) | **Pronto para implementar** depois do contrato (seção 6), que já está fechado aqui. Pode rodar em paralelo ao backend |
| F-CI-04 (senha tirada do nome do arquivo, opcional) | **Aprovada pelo Tony em 02/12/2026**, junto com as recomendações da P-CI-01 a P-CI-05 (opção desmarcada por padrão, só no navegador) |
| Ligar em produção | Nasce desligada (`TAXIFY_CERTIFICATE_IMPORT_ENABLED=false`). Ligar exige `CERT_ENCRYPTION_KEY` presente na EC2 (CI-RN-14) e aprovação do Tony |
| Regra fiscal | Nenhuma. Não há alíquota, prazo nem tabela oficial envolvida |

Decisões que esta spec **toma como recomendação** (o Tony pode mudar; nenhuma trava o dev):
1. A senha é digitada por arquivo, com o atalho "aplicar a mesma senha a vários". **Por padrão o Taxify não lê a senha do nome do arquivo** (P-CI-01).
2. Substitui o certificado atual **só se o novo vencer depois** (CI-RN-08).
3. CNPJ que não existe no escritório: **só lista**, com exportação CSV para cadastro. Não cria empresa (P-CI-02).
4. Processamento **síncrono em blocos de 25 arquivos**, enviados pelo front em sequência, com barra de progresso. Até 500 arquivos por importação (CI-RN-03).
5. Duas etapas sem estado no servidor: **conferir** (simulação, nada gravado) e **importar** (CI-RN-05).

## 1. O que já existe e será reaproveitado

| O quê | Onde | Uso aqui |
|---|---|---|
| Upload de certificado por empresa (`POST /api/v1/companies/{id}/certificado`, multipart `file` + `password`) | `rest/CompanyResource.java`, `service/CompanyCertificateService.upload` | Mesma validação e mesmo armazenamento. A gravação vira um método interno comum (B-CI-02) |
| Abertura do .pfx só em memória, leitura do CNPJ (CN `RAZAO:14 dígitos`), validade | `integration/sefaz/A1Certificate.java` | Lê CNPJ, validade e titular de cada arquivo |
| Cifra do .pfx (`.pfx.enc`) e da senha (`enc:`) com a `CERT_ENCRYPTION_KEY` | `common/SecretCipher.java`, `CompanyCertificateService` (`ENCRYPTED_FILE_SUFFIX`, `sealPassword`) | Igual. No lote a chave é **obrigatória** (CI-RN-14) |
| Arquivo no S3 em `certificados/<companyId>-<ms>.pfx.enc` | `integration/sieg/FiscalXmlFileStorage.storeCertificate` | Igual |
| Um certificado por empresa (`company_certificates`, único por `company_id`) | `domain/certificate/CompanyCertificate.java` | Igual. Ganha 2 colunas (seção 7) |
| Filial sem certificado próprio usa o da matriz (mesma raiz) | `CompanyCertificateService.resolve` | Não muda. Por isso basta vincular o da matriz à matriz |
| Empresas do escritório com o CNPJ numa só consulta | `CompanyRepository.findByAccountingFirm_IdAndDeletedIsFalseOrderByNameAsc` | Casamento por CNPJ em memória, sem N+1 |
| Só ADMIN grava em empresa | `@AdminOnly(writeOnly = true)` em `CompanyResource` | A rota nova é `@AdminOnly` inteira (inclusive o GET do histórico) |
| Escritório bloqueado: só leitura | `security/FirmAccessInterceptor` (bloqueia POST que não for `@ReadOnlyOperation`) | As rotas POST novas **não** levam `@ReadOnlyOperation`: bloqueado não importa nem confere |
| Aviso de vencimento | `service/pendency/PendencyFinder` (`CERTIFICATE_EXPIRED`, `CERTIFICATE_EXPIRING` com `CERTIFICATE_WARNING_DAYS = 30`); `CapturePanelQueryService` (mesmos 30 dias) | **Só referenciado.** A importação não cria aviso novo; marca `expiringSoon` no resultado com os mesmos 30 dias (CI-RN-11) |
| Tela do certificado da empresa | front `features/companies/company-certificate/company-certificate.component.ts` | Continua para o caso a caso (trocar por um mais antigo, filial com o da matriz) |
| Lista de empresas | front `features/companies/company-list/company-list.component.ts` | Ganha o botão "Importar certificados" (só ADMIN) |

Diferença deliberada em relação ao upload unitário: o unitário aceita certificado da **mesma raiz** de CNPJ e **sempre substitui**. O lote casa pelo **CNPJ completo** (pedido do Tony) e **só substitui por um que vence depois**, porque não há um humano olhando empresa por empresa.

## 2. Problema e objetivo

- **Hoje:** para cada empresa, abrir o cadastro, aba do certificado, escolher o .pfx, digitar a senha, enviar. Com 200+ empresas e renovação anual, são horas por ano por escritório, e erros de "subi o certificado da empresa errada" ou "subi o antigo por cima do novo".
- **Objetivo:** o ADMIN escolhe a pasta inteira de uma vez, informa as senhas, confere o que vai acontecer e importa. O Taxify casa cada arquivo com a empresa pelo CNPJ de dentro do certificado.
- **Como medir:**
  - tempo para cadastrar 200 certificados: meta **menos de 20 minutos** (hoje estimado em 3 a 4 horas; o Fiscal da CS Hub mede no primeiro uso);
  - empresas com SEFAZ no plano e sem certificado (painel da captura, `summary.missingCertificate`) antes e depois;
  - zero certificado substituído por um que vence antes (CI-RN-08).
- **Para o SaaS:** reduz o atrito do onboarding de um escritório novo, que hoje é o passo mais lento depois do cadastro das empresas.

## 3. Usuários e cenário

| Perfil | O que faz |
|---|---|
| ADMIN do escritório | Único que importa e vê o histórico. Vê o escritório inteiro (não só a carteira) |
| FISCAL | Não vê o botão nem as rotas (404 nas rotas, porque `@AdminOnly` responde como as outras rotas de ADMIN hoje; ver CI-RN-02) |
| Plataforma (CS Hub) | Nada. O console não vê certificados de empresa cliente (F1-RN-15) |

- **Frequência:** onboarding (uma vez, 200+ arquivos) e renovação (picos no ano, dezenas de arquivos).
- **Escritório bloqueado:** não importa nem confere (403 `error.firm.access.blocked`, o padrão do interceptor). O histórico (GET) continua visível.
- **Teste grátis:** funciona igual. Não cria empresa, então o limite de empresas do teste (`TAXIFY_TRIAL_MAX_COMPANIES`) não entra.
- **Serviço do plano:** nenhum. Certificado é cadastro da empresa, como o upload unitário, que também não é limitado pelo plano. Quem usa o certificado (SEFAZ_INTEGRATION, SEFAZ_MANIFESTATION, NFSE_NATIONAL_INTEGRATION) continua checando o plano na hora de capturar.

## 4. Histórias

- Como **ADMIN**, quero escolher vários .pfx de uma vez e informar as senhas, para não cadastrar 200 certificados um a um.
- Como **ADMIN**, quero aplicar a mesma senha a vários arquivos, para não redigitar quando o escritório usa senha padrão.
- Como **ADMIN**, quero **conferir antes de gravar** o que vai acontecer com cada arquivo (vincula, substitui, mantém o atual, não acha a empresa, senha errada), para corrigir senhas e não trocar certificado por engano.
- Como **ADMIN**, quero ver o resultado por arquivo e baixar a lista dos CNPJs que não estão cadastrados, para cadastrar as empresas que faltam.
- Como **ADMIN**, quero o histórico das importações (quem, quando, quantos de cada resultado), para responder "quem trocou o certificado desta empresa".
- Como **Fiscal**, quero que a empresa com certificado novo volte à captura pela SEFAZ na próxima rodada, sem fazer nada.

## 5. Regras de negócio

### Acesso, limites e envio

| RN | Regra |
|---|---|
| **CI-RN-01** | Funcionalidade atrás de `TAXIFY_CERTIFICATE_IMPORT_ENABLED` (padrão `false`). Desligada: as rotas respondem **404** `error.not.found` (como rota inexistente) e o front esconde o botão (o front lê o estado em `GET /certificate-imports/settings`, que responde `enabled=false` mesmo desligada). |
| **CI-RN-02** | Só **ADMIN** do escritório (`@AdminOnly` na classe do resource novo). Tudo é filtrado pelo `accounting_firm` do usuário logado. Lote (`batchId`) de outro escritório: **404** `error.certificate.import.batch.not.found`, nunca 403. `targetCompanyId` de outro escritório ou excluída: o item sai `COMPANY_NOT_FOUND`, sem dizer que a empresa existe em outro lugar. |
| **CI-RN-03** | Limites, todos configuráveis com padrão seguro: até **25 arquivos por requisição** (`TAXIFY_CERTIFICATE_IMPORT_MAX_FILES_PER_REQUEST`), até **500 arquivos por lote** (`TAXIFY_CERTIFICATE_IMPORT_MAX_FILES_PER_BATCH`), até **50 KB por arquivo** depois de decodificado (um A1 tem tipicamente de 3 a 10 KB), corpo da requisição até **2 MB**. Acima do limite por requisição ou do corpo: a requisição inteira é recusada (413/400, seção 6.6). Arquivo acima de 50 KB: só aquele item sai `INVALID_FILE`. Acima de 500 no lote: os itens excedentes saem `BATCH_LIMIT` e não são processados. |
| **CI-RN-04** | **Formato do envio: JSON, não multipart.** Cada item leva `ref` (inteiro escolhido pelo front, a posição do arquivo na tela), `contentBase64` e `password`. **O nome do arquivo nunca é enviado ao servidor** (no Drive do escritório ele traz a senha). Motivo do JSON: (a) o multipart do Spring hoje grava a parte em disco temporário sem cifra (`spring.servlet.multipart.file-size-threshold` é 0 por padrão), e o JSON é lido em memória; (b) o multipart manda o nome do arquivo no `Content-Disposition`; (c) o par arquivo/senha fica no mesmo objeto, sem casar listas por posição. |
| **CI-RN-05** | **Duas etapas, nenhuma guarda o .pfx no servidor entre uma e outra.** Conferir (`/preview`) abre os arquivos, casa com as empresas e devolve o que **aconteceria**, sem gravar nada (nem lote, nem arquivo, nem log de auditoria). Importar (`/{batchId}/items`) refaz tudo do zero com os mesmos arquivos (o front reenvia) e grava. O resultado do importar pode diferir do conferir se outro ADMIN mexeu no meio; vale o do importar. Conferir é opcional para a API, mas a tela sempre passa por ele. |
| **CI-RN-06** | Processamento **síncrono por requisição**, um arquivo por vez, cada um na **sua transação**: a falha de um não desfaz os outros. O front manda os blocos em sequência (nunca em paralelo) e mostra "N de M". No máximo **2 requisições de importação/conferência simultâneas por instância** (semáforo); a terceira recebe **429** `error.certificate.import.busy` e o front espera 5 s e tenta de novo (até 3 vezes). Sem fila e sem scheduler: nada roda em segundo plano, então não há disputa entre as duas instâncias além da do CI-RN-12. |

### Abertura e casamento

| RN | Regra |
|---|---|
| **CI-RN-07** | Para cada item, na ordem, o primeiro resultado que couber: |

| Ordem | Condição | Resultado | Grava? |
|---|---|---|---|
| 1 | Item excede os 500 do lote | `BATCH_LIMIT` | Não |
| 2 | `contentBase64` vazio, base64 inválido ou > 50 KB | `INVALID_FILE` | Não |
| 3 | `A1Certificate.open` falha e a causa (em qualquer nível) é `UnrecoverableKeyException` ou a mensagem do JDK indica senha (`password` / `mac`) | `WRONG_PASSWORD` | Não |
| 4 | `A1Certificate.open` falha por outro motivo (não é PKCS#12, sem chave privada) | `INVALID_FILE` | Não |
| 5 | `cnpj()` nulo (e-CPF ou layout fora do e-CNPJ) | `NO_CNPJ` | Não |
| 6 | `notAfter` anterior ao instante atual | `EXPIRED` | Não |
| 7 | Outro item **do mesmo lote** já processado tem o mesmo certificado (mesmo SHA-256 do X.509 em DER) | `DUPLICATE` | Não |
| 8 | Casamento (CI-RN-09) não achou empresa | `COMPANY_NOT_FOUND` | Não |
| 9 | Casamento achou 2 ou mais empresas ativas | `COMPANY_AMBIGUOUS` | Não |
| 10 | A empresa achada está inativa (`active = false`) | `COMPANY_INACTIVE` | Não |
| 11 | A empresa já tem certificado **próprio** igual (mesmo SHA-256; para registro antigo sem SHA, mesmo CNPJ + mesmo `valid_from` + mesmo `valid_until`) | `ALREADY_CURRENT` | Não |
| 12 | A empresa já tem certificado próprio que vence **no mesmo instante ou depois** do novo | `KEPT_CURRENT` | Não |
| 13 | A empresa já tem certificado próprio que vence **antes** do novo (vencido ou não) | `REPLACED` | Sim |
| 14 | A empresa não tem certificado próprio (pode estar usando o da matriz) | `LINKED` | Sim |
| — | Falha de armazenamento (S3) ou de banco depois de validado | `ERROR` | Não (CI-RN-13) |

| RN | Regra |
|---|---|
| **CI-RN-08** | **Substituição só por um que vence depois** (linhas 12 e 13). A comparação é por instante (`notAfter` do X.509 em UTC), nunca por data local, para não depender do fuso do container. Para trocar por um que vence antes (ex.: o atual foi revogado), o ADMIN usa a tela unitária da empresa, que continua sempre substituindo. |
| **CI-RN-09** | **Casamento pelo CNPJ completo** (14 dígitos) entre o CNPJ do certificado e o documento da empresa (`DocumentNumbers.onlyDigits`, só CNPJ de 14 dígitos), entre as empresas **não excluídas** do escritório, carregadas **uma vez por requisição** (consulta única, seção 7.3). Matriz casa com a matriz, filial com a filial. O certificado da matriz não é copiado para as filiais: elas já o usam por `resolve` (mesma raiz). Se o item trouxer `targetCompanyId`, ele só é aceito quando a empresa é do escritório, não excluída e tem a **mesma raiz** (8 primeiros dígitos) do certificado; caso contrário o item sai `COMPANY_NOT_FOUND`. |
| **CI-RN-10** | Para `COMPANY_NOT_FOUND`, a resposta traz `sameRootCompanies`: as empresas do escritório com a mesma raiz (id, nome, CNPJ, no máximo 5, por CNPJ crescente). A tela mostra "A matriz não está cadastrada; há N filial(is) desta raiz" e deixa escolher uma delas como destino; ao importar, o front manda `targetCompanyId`. Sem empresa da mesma raiz: só lista (P-CI-02). |
| **CI-RN-11** | Resultado gravado ou simulado com `notAfter` em até **30 dias** a partir de agora leva `expiringSoon = true` (mesmo prazo do `PendencyFinder.CERTIFICATE_WARNING_DAYS`). A importação não cria pendência; a pendência `CERTIFICATE_EXPIRING`/`CERTIFICATE_EXPIRED` existente é recalculada na próxima varredura de pendências, como hoje no upload unitário. |

### Gravação, concorrência e segurança

| RN | Regra |
|---|---|
| **CI-RN-12** | **Concorrência (duas instâncias, dois ADMINs):** a transação de cada item trava a linha da empresa (`SELECT ... FOR UPDATE` em `companies` pelo id) antes de ler o certificado atual e decidir as linhas 11 a 14. Quem chega depois vê o certificado já gravado e decide de novo. Resultado final: fica o que vence por último, seja qual for a ordem. A unique de `company_id` em `company_certificates` continua sendo a rede de segurança; violação dela vira uma nova tentativa do item (uma vez) e depois `ERROR`. |
| **CI-RN-13** | **Ordem da gravação:** grava o arquivo cifrado no S3, depois o registro no banco. Se o banco falhar, apaga o arquivo novo (silenciosamente, com log do id). O arquivo **antigo** só é apagado **depois do commit** (`TransactionSynchronization.afterCommit`); hoje o upload unitário apaga antes do commit, o que se corrige junto (B-CI-02). |
| **CI-RN-14** | **Cifra obrigatória no lote.** Sem `CERT_ENCRYPTION_KEY` configurada (`SecretCipher.isConfigured() == false`), conferir e importar respondem **409** `error.certificate.import.encryption.key.missing`. O upload unitário continua como hoje. |
| **CI-RN-15** | **O .pfx nunca toca disco sem cifra:** lido do corpo JSON para `byte[]` em memória, aberto por `A1Certificate.open` (já só memória), cifrado por `SecretCipher` e enviado ao storage. Nada de `File.createTempFile`, `MultipartFile.transferTo` ou cache. O `byte[]` do .pfx e o `char[]` da senha são zerados (`Arrays.fill`) no `finally` de cada item, no melhor esforço (a `String` do JSON não tem como ser zerada). O front também não guarda arquivo nem senha em `localStorage`/`sessionStorage`/IndexedDB: tudo fica no estado do componente e é descartado ao sair da tela ou concluir. |
| **CI-RN-16** | **Nada sensível em log nem em URL.** Rotas sem CNPJ, senha ou nome de arquivo no caminho ou na query (só `batchId`, um UUID). Logs só com: `firmId`, `userId`, `batchId`, `ref`, `companyId`, resultado e contagens (seção 9). Nunca: senha, CNPJ, nome do titular, nome do arquivo, base64, mensagem crua da exceção do KeyStore. O `GlobalExceptionHandler`/filtros não podem logar o corpo desta rota (conferir B-CI-05). |
| **CI-RN-17** | **Auditoria:** cada importação (não a conferência) cria um registro em `certificate_import_batches` com escritório, usuário, início, fim e a contagem por resultado. Cada certificado gravado leva `import_batch_id` e `fingerprint_sha256` em `company_certificates`; o `created_by`/`last_modified_by` do `AbstractAuditingEntity` já registra quem. Não se grava o resultado por arquivo nem o CNPJ dos não encontrados no banco: o detalhe fica na tela e no CSV que o ADMIN baixa (P-CI-04). |
| **CI-RN-18** | O lote é aberto por `POST /certificate-imports` e fechado por `POST /certificate-imports/{batchId}/finish`. Itens só entram num lote **aberto**, do mesmo escritório e criado **pelo mesmo usuário** (senão 404). Lote aberto há mais de **2 horas** não aceita itens (409 `error.certificate.import.batch.closed`) e aparece no histórico como `INTERRUPTED` (calculado na leitura: `finished_at` nulo e `started_at` + 2 h no passado; sem scheduler). |
| **CI-RN-19** | Datas da resposta em ISO-8601 com o fuso de Recife (`-03:00`), como o restante do módulo (`ClockConfig.RECIFE`). "Vencido" e "vence em 30 dias" usam o instante atual, não a data local. |

## 6. Contrato da API

Base: `/api/v1/certificate-imports`. Resource novo `CertificateImportResource`, `@AdminOnly`, `@RequiresPermission(COMPANIES_VIEW)`. Corpo e resposta em JSON. Erros no formato único `{timestamp, status, code, message, details}`.

### 6.1 `GET /certificate-imports/settings`
Para o front decidir se mostra o botão. Responde mesmo com a chave desligada.

```json
{ "enabled": true, "encryptionConfigured": true, "maxFilesPerRequest": 25, "maxFilesPerBatch": 500, "maxFileSizeBytes": 51200, "expiringWarningDays": 30 }
```

### 6.2 `POST /certificate-imports/preview` (conferir, nada gravado)

Corpo:
```json
{
  "items": [
    { "ref": 1, "contentBase64": "MIIK...", "password": "********" },
    { "ref": 2, "contentBase64": "MIIK...", "password": "********", "targetCompanyId": null }
  ]
}
```

| Campo | Regra |
|---|---|
| `items` | 1 a 25 (CI-RN-03) |
| `ref` | inteiro ≥ 1, único na requisição (repetido: 400 `error.certificate.import.ref.duplicated`, campo extra `ref`) |
| `contentBase64` | base64 padrão (com ou sem quebra de linha) |
| `password` | string, pode ser vazia (há .pfx sem senha) |
| `targetCompanyId` | opcional (CI-RN-09/10) |

Resposta 200:
```json
{
  "items": [
    {
      "ref": 1,
      "result": "REPLACED",
      "certificate": {
        "cnpj": "11222333000181",
        "holderName": "EMPRESA FICTICIA ALFA LTDA",
        "validFrom": "2026-11-15T10:00:00-03:00",
        "validUntil": "2027-11-15T10:00:00-03:00",
        "expiringSoon": false
      },
      "company": { "id": "6f1c...", "name": "Empresa Fictícia Alfa Ltda", "cnpj": "11222333000181" },
      "current": { "validUntil": "2027-03-10T09:00:00-03:00", "source": "OWN" },
      "sameRootCompanies": [],
      "message": "Substitui o certificado atual, que vence em 10/03/2027."
    },
    {
      "ref": 2,
      "result": "WRONG_PASSWORD",
      "certificate": null,
      "company": null,
      "current": null,
      "sameRootCompanies": [],
      "message": "Senha incorreta."
    }
  ],
  "summary": { "LINKED": 0, "REPLACED": 1, "KEPT_CURRENT": 0, "ALREADY_CURRENT": 0, "DUPLICATE": 0, "COMPANY_NOT_FOUND": 0, "COMPANY_AMBIGUOUS": 0, "COMPANY_INACTIVE": 0, "WRONG_PASSWORD": 1, "INVALID_FILE": 0, "NO_CNPJ": 0, "EXPIRED": 0, "BATCH_LIMIT": 0, "ERROR": 0 }
}
```

- `items` na **mesma ordem** do corpo; `summary` sempre com todas as chaves.
- `certificate` vem preenchido a partir do resultado `NO_CNPJ` (titular e validade; `cnpj` nulo); nulo em `INVALID_FILE`, `WRONG_PASSWORD`, `BATCH_LIMIT`.
- `holderName` é a parte do CN antes de `:` (razão social do e-CNPJ), cortada em 150 caracteres.
- `current.source`: `OWN` (certificado próprio da empresa), `HEAD_OFFICE` (usa o da matriz pela raiz; o resultado é `LINKED`) ou `NONE`.
- `message` em pt, do `errors_pt.properties` (tabela 6.5), nunca texto do JDK.
- `DUPLICATE` dentro da conferência considera só os itens da **mesma requisição** (a conferência não tem lote); o front também marca duplicados entre blocos pelo `cnpj` + `validUntil` iguais, só para exibir.

### 6.3 Importar

| Rota | Corpo | Resposta |
|---|---|---|
| `POST /certificate-imports` | `{ "expectedFiles": 212 }` (1 a 500; só informativo) | 201 `{ "batchId": "uuid", "startedAt": "...-03:00" }` |
| `POST /certificate-imports/{batchId}/items` | igual ao `preview` | 200, mesmo formato do `preview`; os resultados agora são o que **aconteceu**. `DUPLICATE` considera todo o lote (CI-RN-07, linha 7, via `fingerprint_sha256` dos gravados neste `batchId` mais os desta requisição) |
| `POST /certificate-imports/{batchId}/finish` | vazio | 200, o lote como em 6.4. Idempotente: chamar de novo devolve o mesmo |

O lote soma os `summary` de cada requisição de itens na mesma transação que grava os itens (`UPDATE ... SET linked = linked + ?`), sem corrida entre duas instâncias.

### 6.4 `GET /certificate-imports` (histórico)

Parâmetros: `page` (0), `size` (20, máx. 100). Ordenação fixa: `startedAt` decrescente. Só lotes do escritório.

```json
{
  "content": [
    {
      "batchId": "uuid",
      "userName": "Ana Exemplo",
      "startedAt": "2026-12-02T14:10:00-03:00",
      "finishedAt": "2026-12-02T14:16:30-03:00",
      "status": "FINISHED",
      "expectedFiles": 212,
      "processedFiles": 212,
      "summary": { "LINKED": 150, "REPLACED": 30, "KEPT_CURRENT": 5, "...": 0 }
    }
  ],
  "page": 0, "size": 20, "totalElements": 1, "totalPages": 1
}
```

`status`: `OPEN`, `FINISHED`, `INTERRUPTED` (CI-RN-18). Sem detalhe por arquivo (CI-RN-17).

### 6.5 Textos por resultado (`errors_pt.properties`, chave `certificate.import.result.<RESULT>`)

| Resultado | Texto na tela |
|---|---|
| `LINKED` | Vinculado à empresa. |
| `REPLACED` | Substitui o certificado atual, que vence em {0}. |
| `KEPT_CURRENT` | Mantido o certificado atual, que vence em {0} (o enviado vence antes). |
| `ALREADY_CURRENT` | Este certificado já está cadastrado na empresa. |
| `DUPLICATE` | Arquivo repetido nesta importação. |
| `COMPANY_NOT_FOUND` | Nenhuma empresa do escritório com este CNPJ. |
| `COMPANY_AMBIGUOUS` | Há mais de uma empresa com este CNPJ; envie pela tela da empresa. |
| `COMPANY_INACTIVE` | A empresa está inativa; reative-a ou envie pela tela da empresa. |
| `WRONG_PASSWORD` | Senha incorreta. |
| `INVALID_FILE` | Arquivo inválido: não é um certificado A1 (.pfx/.p12) ou tem mais de 50 KB. |
| `NO_CNPJ` | Certificado sem CNPJ (e-CPF ou outro tipo); não é vinculado em lote. |
| `EXPIRED` | Certificado vencido em {0}. |
| `BATCH_LIMIT` | Limite de 500 arquivos por importação atingido. |
| `ERROR` | Não foi possível gravar agora. Tente este arquivo de novo. |

### 6.6 Erros (codes novos)

| Status | code | Quando | Campos extras | Texto pt |
|---|---|---|---|---|
| 404 | `error.not.found` | chave desligada (exceto `/settings`) | — | (o existente) |
| 404 | `error.certificate.import.batch.not.found` | lote inexistente, de outro escritório ou de outro usuário | — | Importação não encontrada. |
| 409 | `error.certificate.import.batch.closed` | lote fechado ou aberto há mais de 2 h | `batchId` | Esta importação já foi encerrada. Comece uma nova. |
| 409 | `error.certificate.import.encryption.key.missing` | sem `CERT_ENCRYPTION_KEY` | — | O servidor está sem a chave de criptografia dos certificados. Fale com o suporte antes de importar em lote. |
| 400 | `error.certificate.import.items.empty` | `items` vazio | — | Selecione ao menos um certificado. |
| 400 | `error.certificate.import.items.too.many` | mais de 25 itens | `max` | Envie no máximo {0} certificados por vez. |
| 400 | `error.certificate.import.ref.duplicated` | `ref` repetido | `ref` | Arquivo repetido na mesma remessa. |
| 413 | `error.certificate.import.too.large` | corpo > 2 MB | `maxBytes` | Remessa grande demais. |
| 429 | `error.certificate.import.busy` | 3ª requisição simultânea na instância | `retryAfterSeconds` (5) | Há outra importação em andamento. Tentando de novo... |
| 403 | `error.firm.access.blocked` | escritório bloqueado | (os do padrão) | (o existente) |

## 7. Modelo de dados

### 7.1 Tabela nova `certificate_import_batches` (migration provisória `V91_40__CertificateImportBatches`)

| Coluna | Tipo | Nota |
|---|---|---|
| `id` | varchar(36) PK | |
| `accounting_firm_id` | varchar(36) not null | FK |
| `user_id` | varchar(36) not null | FK, quem importou |
| `started_at` | datetime(6) not null | UTC |
| `finished_at` | datetime(6) null | |
| `expected_files` | int not null | |
| `processed_files` | int not null default 0 | |
| `linked`, `replaced`, `kept_current`, `already_current`, `duplicate`, `company_not_found`, `company_ambiguous`, `company_inactive`, `wrong_password`, `invalid_file`, `no_cnpj`, `expired`, `batch_limit`, `error` | int not null default 0 | contagem por resultado |
| colunas do `AbstractAuditingEntity` | | como as demais |

Índice: `(accounting_firm_id, started_at)`. Tabela pequena (dezenas de linhas por escritório por ano).

### 7.2 `company_certificates` ganha 2 colunas (migration provisória `V91_41__CompanyCertificateImportColumns`)

| Coluna | Tipo | Nota |
|---|---|---|
| `fingerprint_sha256` | char(64) null | SHA-256 do X.509 em DER (do certificado, não do .pfx), em hexa minúsculo. Preenchido em todo upload novo, unitário ou em lote. Antigos ficam nulos (CI-RN-07, linha 11, tem o critério alternativo). Não é dado sensível: é público como o próprio certificado |
| `import_batch_id` | varchar(36) null | FK para `certificate_import_batches`; nulo no upload unitário |

Índice: `(import_batch_id)`. Tabela com uma linha por empresa (até 5.000 por escritório): `ALTER` com colunas nulas é instantâneo no MySQL 8 (`ALGORITHM=INSTANT`).

### 7.3 Consultas
- Empresas do escritório com documento numa consulta (`findByAccountingFirm_IdAndDeletedIsFalseOrderByNameAsc`, já faz `join fetch` do documento), indexadas em memória por CNPJ e por raiz: 1 consulta por requisição, não por arquivo.
- Certificados próprios das empresas casadas: 1 consulta `findByCompany_IdIn(...)` por requisição para a conferência; na importação, a releitura com trava é por item (CI-RN-12), no máximo 25 por requisição.

## 8. Variáveis de ambiente

| Variável | Padrão | Quem liga | Nota |
|---|---|---|---|
| `TAXIFY_CERTIFICATE_IMPORT_ENABLED` | `false` | Tony aprova; devops liga na EC2 | CI-RN-01 |
| `TAXIFY_CERTIFICATE_IMPORT_MAX_FILES_PER_REQUEST` | `25` | — | |
| `TAXIFY_CERTIFICATE_IMPORT_MAX_FILES_PER_BATCH` | `500` | — | |
| `CERT_ENCRYPTION_KEY` | (já existe) | — | Obrigatória para o lote (CI-RN-14) |

Se o catálogo de funcionalidades (spec 2026-11-29 rollout MVP) estiver ligado, registrar a chave `CERTIFICATE_BULK_IMPORT` no catálogo com a variável acima como teto; não é pré-requisito.

## 9. Logs

| Evento | Nível | Campos |
|---|---|---|
| `certificate.import.batch.started` | INFO | `firmId`, `userId`, `batchId`, `expectedFiles` |
| `certificate.import.items` | INFO | `firmId`, `batchId` (ou `preview=true`), `items`, contagem por resultado, `elapsedMs` |
| `certificate.import.item.stored` | INFO | `batchId`, `ref`, `companyId`, `result` (`LINKED`/`REPLACED`) |
| `certificate.import.item.error` | WARN | `batchId`, `ref`, `companyId`, classe da exceção (sem mensagem) |
| `certificate.import.batch.finished` | INFO | `firmId`, `batchId`, `processedFiles`, contagens |

Proibido em qualquer nível: senha, CNPJ, titular, nome do arquivo, base64, `getMessage()` de exceção de KeyStore/PKCS#12.

## 10. Critérios de aceite

| CA | RN | Dado / Quando / Então |
|---|---|---|
| CA-01 | 01 | Dado `TAXIFY_CERTIFICATE_IMPORT_ENABLED=false`, quando o ADMIN chama `POST /certificate-imports/preview`, então 404 e a tela de empresas não mostra "Importar certificados". |
| CA-02 | 02 | Dado um FISCAL, quando chama qualquer rota de importação, então recebe o mesmo status das outras rotas `@AdminOnly` e não vê o botão. |
| CA-03 | 02 | Dado o lote do escritório A, quando um ADMIN do escritório B chama `/{batchId}/items` ou `/finish`, então 404 `error.certificate.import.batch.not.found`. |
| CA-04 | 03, 06 | Dado 212 arquivos selecionados, quando o ADMIN importa, então o front envia 9 requisições de no máximo 25, em sequência, e mostra "N de 212". |
| CA-05 | 04, 16 | Dado qualquer importação, quando se inspeciona a requisição e os logs, então não há nome de arquivo, senha nem CNPJ em URL, e não há senha, CNPJ nem nome de arquivo nos logs. |
| CA-06 | 05 | Dado uma conferência com resultado `REPLACED`, quando ela termina, então `company_certificates` e o S3 não mudaram e não existe lote novo. |
| CA-07 | 07 | Dado um arquivo com a senha errada, então `WRONG_PASSWORD`; dado um .txt renomeado para .pfx, então `INVALID_FILE`. |
| CA-08 | 07, 08 | Dado a empresa com certificado próprio vencendo em 10/03/2027, quando chega um que vence em 15/11/2027, então `REPLACED`; quando chega um que vence em 05/01/2027, então `KEPT_CURRENT` e nada muda. |
| CA-09 | 07, 09 | Dado um certificado de CNPJ que não existe no escritório, então `COMPANY_NOT_FOUND`, mesmo que o CNPJ exista em outro escritório. |
| CA-10 | 09, 10 | Dado só a filial 0002 cadastrada e o certificado da matriz 0001, então `COMPANY_NOT_FOUND` com a filial em `sameRootCompanies`; quando o ADMIN escolhe a filial e importa, então `LINKED` na filial. |
| CA-11 | 07 | Dado o mesmo .pfx duas vezes no lote, então o primeiro é gravado e o segundo sai `DUPLICATE`. |
| CA-12 | 07 | Dado um certificado vencido ontem, então `EXPIRED` e nada é gravado. |
| CA-13 | 11 | Dado um certificado que vence em 18 dias, então `LINKED` com `expiringSoon=true`. |
| CA-14 | 12 | Dado dois ADMINs importando ao mesmo tempo, em instâncias diferentes, certificados da mesma empresa que vencem em 2027-06 e 2027-11, então ao final a empresa fica com o de 2027-11, em qualquer ordem. |
| CA-15 | 13 | Dado uma falha do banco depois de gravar no S3, então o item sai `ERROR`, o arquivo novo é apagado, o certificado anterior continua e os outros itens da requisição seguem. |
| CA-16 | 14 | Dado o servidor sem `CERT_ENCRYPTION_KEY`, quando o ADMIN confere, então 409 `error.certificate.import.encryption.key.missing`. |
| CA-17 | 15 | Dado uma importação em andamento, quando se lista o diretório temporário do Tomcat e do JVM (`java.io.tmpdir`), então não aparece nenhum arquivo criado pela importação. |
| CA-18 | 17 | Dado uma importação concluída, quando o ADMIN abre o histórico, então vê quem importou, início, fim e as contagens; e os certificados gravados têm `import_batch_id` desse lote. |
| CA-19 | 18 | Dado um lote aberto às 14:00, quando chega um bloco às 16:01, então 409 `error.certificate.import.batch.closed`, e o histórico mostra `INTERRUPTED`. |
| CA-20 | — | Dado o escritório bloqueado, quando o ADMIN confere ou importa, então 403 `error.firm.access.blocked`; o histórico abre normalmente. |
| CA-21 | 07 | Dado um e-CPF, então `NO_CNPJ`. |
| CA-22 | 06 | Dado duas requisições em andamento na instância, quando chega a terceira, então 429 `error.certificate.import.busy` e o front tenta de novo após 5 s. |

## 11. Casos de teste

**Certificados de teste, nunca reais:** gerados no próprio teste por um utilitário `TestPfxFactory` (B-CI-06) com o BouncyCastle (`org.bouncycastle:bcpkix-jdk18on`, escopo `test`), autoassinados, CN no layout ICP-Brasil (`RAZAO:CNPJ`), validade e senha escolhidas. Nenhum .pfx versionado no repositório.

CNPJs fictícios válidos (dígitos conferidos):
- Matriz Alfa `11.222.333/0001-81`; filial Alfa `11.222.333/0002-62`.
- Beta `77.888.999/0001-81`.
- Gama `44.555.666/0001-81` (existe só no escritório B).

"Agora" = 2026-12-02 10:00 de Recife (relógio fixo no teste).

| CT | Cenário | Entrada | Esperado |
|---|---|---|---|
| CT-01 | Vincular sem certificado anterior | Alfa matriz sem certificado; pfx Alfa 0001 até 2027-11-15, senha `teste123` | `LINKED`; `company_certificates` com `fingerprint_sha256` e `import_batch_id`; arquivo `.pfx.enc` no storage |
| CT-02 | Substituir por mais novo | Alfa com próprio até 2027-03-10; novo até 2027-11-15 | `REPLACED`; arquivo antigo apagado **depois** do commit |
| CT-03 | Manter o atual | Alfa com próprio até 2027-03-10; novo até 2027-01-05 | `KEPT_CURRENT`; mensagem com "10/03/2027"; nada muda |
| CT-04 | Mesmo vencimento | atual e novo até 2027-03-10 10:00, certificados diferentes | `KEPT_CURRENT` |
| CT-05 | Já cadastrado | mesmo X.509 do atual | `ALREADY_CURRENT` |
| CT-06 | Registro antigo sem SHA | atual com `fingerprint_sha256` nulo, mesmo CNPJ, `valid_from` e `valid_until` | `ALREADY_CURRENT` |
| CT-07 | Senha errada | senha `errada` | `WRONG_PASSWORD`; log sem a senha |
| CT-08 | Arquivo inválido | 2 KB de bytes aleatórios | `INVALID_FILE` |
| CT-09 | Grande demais | 60 KB | `INVALID_FILE` |
| CT-10 | Base64 inválido | `"%%%"` | `INVALID_FILE` |
| CT-11 | Vencido | até 2026-12-01 23:59 Recife | `EXPIRED` com "01/12/2026" |
| CT-12 | Vence exatamente agora | `notAfter` = 2026-12-02 10:00:00 Recife | não vencido (`notAfter` não é anterior a agora) → segue; `expiringSoon=true` |
| CT-13 | Vence em 30 dias | até 2027-01-01 10:00 Recife | `expiringSoon=true` |
| CT-14 | Vence em 31 dias | até 2027-01-02 10:01 Recife | `expiringSoon=false` |
| CT-15 | Virada de mês/ano no fuso | `notAfter` = 2027-01-01 02:30 UTC (= 2026-12-31 23:30 Recife) | `validUntil` na resposta `2026-12-31T23:30:00-03:00` |
| CT-16 | e-CPF | CN `FULANO EXEMPLO:12345678909` | `NO_CNPJ` |
| CT-17 | Duplicado no lote, blocos diferentes | mesmo pfx no bloco 1 e no bloco 2 | bloco 1 `LINKED`, bloco 2 `DUPLICATE` |
| CT-18 | Dois certificados da mesma empresa no lote | Beta até 2027-05 (bloco 1) e Beta até 2027-10 (bloco 2) | `LINKED` e depois `REPLACED`; ao contrário (2027-10 antes): `LINKED` e `KEPT_CURRENT` |
| CT-19 | Isolamento | escritório A importa pfx da Gama | `COMPANY_NOT_FOUND`, `sameRootCompanies` vazio; nenhuma consulta toca empresa do B fora do filtro |
| CT-20 | Isolamento do lote | ADMIN do B usa `batchId` do A | 404 |
| CT-21 | `targetCompanyId` de outro escritório | ADMIN do A manda id de empresa do B | `COMPANY_NOT_FOUND` |
| CT-22 | `targetCompanyId` de outra raiz | pfx Alfa, target = Beta | `COMPANY_NOT_FOUND` |
| CT-23 | Só filial cadastrada | escritório com Alfa 0002 apenas; pfx Alfa 0001 | conferir: `COMPANY_NOT_FOUND` + `sameRootCompanies=[Alfa 0002]`; importar com target: `LINKED` |
| CT-24 | Matriz e filial | Alfa 0001 e 0002 cadastradas; pfx Alfa 0002 | `LINKED` na 0002 (CNPJ completo), a 0001 não muda |
| CT-25 | Ambíguo | duas empresas ativas com 77888999000181 | `COMPANY_AMBIGUOUS` |
| CT-26 | Inativa | Beta `active=false` | `COMPANY_INACTIVE` |
| CT-27 | Empresa excluída | Beta `deleted=true` | `COMPANY_NOT_FOUND` |
| CT-28 | Concorrência | duas threads, mesma empresa, 2027-06 e 2027-11, iniciadas juntas (latch) | final = 2027-11; um `REPLACED` ou `KEPT_CURRENT` coerente; nenhuma violação de unique sem tratamento |
| CT-29 | Falha no storage | storage lança `IOException` no item 2 de 3 | itens 1 e 3 gravados; item 2 `ERROR`; lote soma 2 gravados e 1 erro |
| CT-30 | Falha no banco | save lança exceção depois do storage | arquivo novo apagado; anterior intacto; `ERROR` |
| CT-31 | Sem chave de cifra | `SecretCipher` não configurado | 409 nas duas rotas |
| CT-32 | Limites | 26 itens | 400 `items.too.many` com `max=25`; corpo de 2,5 MB: 413 |
| CT-33 | Limite do lote | lote com 500 processados, bloco com mais 3 | os 3 `BATCH_LIMIT` |
| CT-34 | Lote expirado | relógio +2 h 01 min | 409 `batch.closed`; histórico `INTERRUPTED` |
| CT-35 | Bloqueado | escritório `BLOCKED` | 403 em preview/items; GET histórico 200 |
| CT-36 | Chave desligada | `enabled=false` | 404 em tudo menos `/settings` |
| CT-37 | Conferência não grava | preview com 3 itens válidos | nenhuma linha nova em `company_certificates` nem `certificate_import_batches`; storage não chamado |
| CT-38 | Logs | captura do appender em CT-01, CT-07 | nenhum dos valores: senha, CNPJ, CN, base64 |
| CT-39 | Sem disco | CT-01 com `java.io.tmpdir` apontado para pasta vazia do teste | pasta continua vazia |
| CT-40 | Contadores do lote em 2 instâncias | dois blocos do mesmo lote em paralelo (simulado) | `processed_files` e contagens somam certo (incremento no SQL) |
| CT-41 | Upload unitário intacto | `POST /companies/{id}/certificado` como hoje | continua aceitando mesma raiz e substituindo sempre; passa a gravar `fingerprint_sha256` e apagar o antigo depois do commit |
| CT-42 | Desempenho | 25 itens válidos, storage em memória | requisição < 3 s |

Front (Q-CI): 212 arquivos de teste gerados por script (fora do repositório, em pasta temporária) com 10 senhas erradas, 5 vencidos, 3 sem empresa e 2 repetidos; conferir que a tela mostra exatamente essas contagens, que "aplicar senha" preenche só os selecionados, e que recarregar a página descarta tudo.

## 12. Tarefas

### Backend (primeiro o B-CI-01 e o B-CI-02; o resto depende deles)

| Tarefa | Entrega |
|---|---|
| **B-CI-01** | Migrations `V91_40` e `V91_41` (renumerar na hora do merge para depois da última existente; hoje a última é `V91_26` e a spec do Asaas reservou `V91_30` a `V91_36`). Entidade `CertificateImportBatch`, repositório, colunas novas em `CompanyCertificate` |
| **B-CI-02** | Refatorar `CompanyCertificateService`: extrair a gravação para um método comum (cifra, storage, registro, `fingerprint_sha256`, apagar o antigo **depois do commit**, apagar o novo se o banco falhar). O upload unitário passa a usá-lo sem mudar o comportamento (CT-41). `A1Certificate` ganha `fingerprintSha256()` e `holderName()`; distinguir senha errada de arquivo inválido (CI-RN-07 linhas 3 e 4) num método estático testável |
| **B-CI-03** | `CertificateImportService`: casamento (CI-RN-09/10), a tabela do CI-RN-07, conferência sem gravar, importação item a item em `REQUIRES_NEW` com `SELECT ... FOR UPDATE` na empresa (CI-RN-12), soma no lote por `UPDATE` incremental, zerar `byte[]`/`char[]` (CI-RN-15), semáforo de 2 por instância (CI-RN-06) |
| **B-CI-04** | `CertificateImportResource` (`@AdminOnly`), rotas da seção 6, `CertificateImportProperties` com as variáveis da seção 8, 404 com a chave desligada, codes e textos da seção 6.5/6.6 em `errors_pt.properties` e `errors_en.properties` |
| **B-CI-05** | Limite de corpo de 2 MB só nestas rotas (filtro que confere `Content-Length` e limita o stream quando ausente, 413); conferir que nenhum filtro, handler de erro ou log de requisição grava o corpo desta rota; logs da seção 9 |
| **B-CI-06** | `TestPfxFactory` (BouncyCastle, escopo `test`) e os testes CT-01 a CT-42 (unitários do casamento e da tabela; integração com MockMvc para contrato, isolamento, bloqueio e concorrência) |
| **B-CI-07** | Atualizar a spec retroativa `2026-11-26-plataforma-acesso-e-empresas.md` (seção de certificados) com o lote e o `fingerprint_sha256` |

### Frontend (pode começar em paralelo, contra o contrato da seção 6)

| Tarefa | Entrega |
|---|---|
| **F-CI-01** | Serviço `CertificateImportService` (front) com as rotas da seção 6, envio em blocos de 25 **em sequência**, nova tentativa no 429 (5 s, 3 vezes), leitura do arquivo por `FileReader` para base64 sem nunca enviar o nome. Nada em storage do navegador |
| **F-CI-02** | Tela `features/companies/certificate-import` (rota `/empresas/importar-certificados`, só ADMIN, só com `enabled=true`), aberta pelo botão "Importar certificados" na lista de empresas. Passos: (1) escolher arquivos `.pfx,.p12` (múltiplos); (2) tabela com nome do arquivo (só local), campo de senha por linha (tipo senha, `autocomplete="new-password"`), seleção e "Aplicar senha aos selecionados" / "aos sem senha"; (3) "Conferir" (preview em blocos, barra "N de M"), resultado por linha com o texto da 6.5, empresa, validade, aviso de vencendo em 30 dias, e para `COMPANY_NOT_FOUND` com `sameRootCompanies` um seletor da filial; filtro por resultado; corrigir senha e conferir só as linhas com erro; (4) "Importar" (abre o lote, envia os blocos, fecha), resumo final; (5) "Baixar CSV" do resultado (colunas: arquivo, resultado, CNPJ, titular, empresa, vence em) gerado no navegador. Aviso fixo quando `encryptionConfigured=false`: botão desabilitado com o texto do 409. Descarta arquivos e senhas ao sair ou concluir |
| **F-CI-03** | Histórico na mesma tela (aba "Importações anteriores"), paginado, com usuário, início, fim, status e contagens |
| **F-CI-04** | **Só com o ok do Tony na P-CI-01.** Opção desmarcada por padrão "Tirar a senha do nome do arquivo", processada só no navegador: o ADMIN informa o separador (ex.: `-` ou `_`) e a posição (texto depois do último separador, antes da extensão); a tabela mostra a senha extraída mascarada com "mostrar" por linha; o nome do arquivo continua sem ir ao servidor. Aviso: "Guardar a senha no nome do arquivo expõe o certificado a quem tem acesso à pasta. Recomendamos renomear os arquivos depois." |

### QA

| Tarefa | Entrega |
|---|---|
| **Q-CI-01** | Rodar CA-01 a CA-22 com os .pfx gerados (B-CI-06 e o script do front), sem certificado real |
| **Q-CI-02** | Isolamento e bloqueio: CT-19 a CT-21, CT-35, com dois escritórios |
| **Q-CI-03** | Inspeção de segurança: DevTools (nenhum nome de arquivo, senha ou CNPJ em URL; nada em storage do navegador), logs do backend (CT-38) e diretório temporário (CT-39) |

## 13. Riscos e pré-requisitos de go-live

| Risco | Mitigação |
|---|---|
| Substituir certificado bom por engano | Só por um que vence depois (CI-RN-08); conferência antes de gravar; histórico com `import_batch_id` |
| Vazamento de senha | Senha só no corpo HTTPS, cifrada no banco, nunca em log (CI-RN-16); nome do arquivo nunca enviado |
| .pfx em disco sem cifra | JSON em memória (CI-RN-04/15); cifra obrigatória (CI-RN-14) |
| Memória da EC2 (t3.small, Xmx640m) | Corpo ≤ 2 MB, 2 requisições simultâneas por instância: pico de ~10 MB por instância |
| Distinguir senha errada de arquivo inválido depende da mensagem do JDK | Método isolado e testado (B-CI-02); na dúvida, `WRONG_PASSWORD` com o texto "Senha incorreta ou arquivo corrompido" é aceitável |
| Certificado bom e revogado | Fora do escopo (não consultamos LCR/OCSP); a SEFAZ recusa e a captura vira erro, como hoje |

Pré-requisitos para ligar:
- `CERT_ENCRYPTION_KEY` presente na EC2 e com cópia segura (o devops confere antes).
- Aprovação do Tony para `TAXIFY_CERTIFICATE_IMPORT_ENABLED=true`.
- Política de privacidade: nada muda (certificado e senha já são guardados hoje pelo upload unitário). Se a P-CI-02 virar "criar empresa", rever.
- Primeiro uso: o Fiscal da CS Hub importa a pasta do Drive em paralelo com a conferência manual de uma amostra (10 empresas abertas na tela unitária para confirmar CNPJ e validade).

## 14. Fora do escopo
- Criar empresa a partir do certificado (P-CI-02).
- Ler a pasta do Google Drive direto pela API do Drive (o usuário baixa e escolhe os arquivos).
- Certificado e-CPF do contador (é o `FirmCertificate`, do e-Fisco; tela própria).
- Consulta de revogação (LCR/OCSP).
- Aviso de vencimento novo por e-mail: já existem a pendência `CERTIFICATE_EXPIRING`/`CERTIFICATE_EXPIRED` (30 dias) e o aviso do painel da captura.
- Exportar os certificados (download do .pfx).
- Certificado A3.

## 15. Perguntas em aberto

Nenhuma bloqueia o desenvolvimento das tarefas B-CI-01 a 07 e F-CI-01 a 03.

| P | Pergunta | Opções | Recomendação | Impacto se for diferente |
|---|---|---|---|---|
| **P-CI-01** | Ler a senha do nome do arquivo? | (a) nunca; (b) opção desmarcada por padrão, só no navegador, com regra visível e aviso; (c) ligada por padrão | **(b)**. Com 200+ arquivos a digitação manual é a maior parte do trabalho, e a senha já está no nome que o usuário tem na mão: tirar no navegador não expõe nada a mais ao servidor (o nome não sai do navegador). Ligada por padrão (c) legitima uma prática insegura e erra senha em nomes fora do padrão. Recomendo também orientar o escritório a renomear os arquivos depois | (a): F-CI-04 não é feita; o uso inicial leva mais tempo. (c): só muda o padrão do checkbox |
| **P-CI-02** | CNPJ que não existe no escritório: criar a empresa? | (a) só listar + CSV; (b) botão "Criar empresa" com CNPJ e razão social do certificado | **(a)** na fase 1. Criar empresa pede regime, UF e outros campos que o certificado não tem, passa pelo limite de empresas do plano/teste e pode duplicar o que vem da integração com o Acessórias. O CSV dá a lista para cadastrar; depois é só reimportar os que faltaram | (b): spec de fase 2 com regra de limite do plano e campos mínimos |
| **P-CI-03** | Trocar por um certificado que vence antes, em lote | (a) nunca em lote (só pela tela da empresa); (b) checkbox "forçar substituição" por linha | **(a)**. O caso (certificado revogado) é raro e merece o olhar caso a caso | (b): mais uma coluna e um resultado `FORCED_REPLACED` |
| **P-CI-04** | Guardar o resultado por arquivo no banco | (a) só contagens + `import_batch_id` no certificado; (b) tabela de itens com CNPJ e resultado | **(a)**. Responde "quem trocou o certificado desta empresa" e "quantos" sem guardar lista de CNPJs que não são clientes do escritório | (b): tabela nova `certificate_import_items` e tela de detalhe no histórico |
| **P-CI-05** | Empresa inativa: vincular? | (a) não (`COMPANY_INACTIVE`); (b) vincular igual | **(a)**. Inativa costuma ser ex-cliente; vincular faria a captura voltar a rodar para ela se a regra de captura não filtrar inativas | (b): tira uma linha da tabela do CI-RN-07 |

## Decisão do Tony 02/12: importar sem chave (temporário)

A EC2 está sem `CERT_ENCRYPTION_KEY` e o Tony decidiu, ciente do risco, permitir o lote sem a chave por enquanto.

- **Flag:** `taxify.certificate.import.allow-without-encryption-key` (env `TAXIFY_CERTIFICATE_IMPORT_ALLOW_WITHOUT_ENCRYPTION_KEY`, padrão `false`).
  Sem chave e flag `true`: `/preview` e a importação funcionam. Sem chave e flag `false`: 409 `error.certificate.import.encryption.key.missing`, como antes. Com chave: sempre criptografa, qualquer que seja a flag.
- **Como grava:** pelo mesmo caminho do cadastro avulso (`CompanyCertificateService.store`), sem formato novo. Sem chave o arquivo vai ao S3 como `.pfx` e a senha vai ao banco com o prefixo `plain:`.
- **Como identificar os registros sem criptografia** (para a rotina futura que os criptografará, ainda não feita):
  `SELECT * FROM company_certificates WHERE password_encrypted LIKE 'plain:%' OR file_path NOT LIKE '%.pfx.enc'`
  (cifrados: senha `enc:...` e arquivo `.pfx.enc`). Os do lote têm também `import_batch_id` preenchido.
- **Rastro:** o início do lote grava log `certificate.import.batch.started ... encrypted=false` e um WARN `certificate.import.batch.without.encryption` (só ids); na subida, um WARN único quando o lote está ligado, a flag `true` e a chave ausente. Nenhum log leva senha, CNPJ ou conteúdo.
- **`/settings`:** novo campo `allowWithoutEncryptionKey` (a flag). `encryptionConfigured` continua. O front bloqueia só quando `!encryptionConfigured && !allowWithoutEncryptionKey` e mostra aviso quando `!encryptionConfigured && allowWithoutEncryptionKey`.
- **Risco:** o `.pfx` e a senha ficam legíveis para quem acessar o banco ou o bucket (dump, backup, snapshot). Protege só a criptografia do lado do servidor do S3.
- **Como reverter:** definir a `CERT_ENCRYPTION_KEY` (com cópia segura) e a flag `false`; depois criptografar os registros acima com a rotina futura. Sem essa rotina, os já gravados continuam legíveis (a leitura entende `plain:` e `.pfx`). Para só voltar ao bloqueio: flag `false` e reiniciar.
