# Fronteira PE: "Ajustar ICMS" da nota (ou do item) na conferência

Spec do po-taxify, 2026-12-30. Decisões do Tony de 30/12, listadas abaixo como regra. Continua as specs [2026-12-28 (CFOP na regra)](2026-12-28-fronteira-regra-por-cfop.md), [2026-12-30 (CFOP retificado visível)](2026-12-30-fronteira-cfop-retificado-visivel.md) e [2026-12-30 (filtro por UF)](2026-12-30-fronteira-filtro-uf.md).

## Status e decisões

| Parte | Situação |
|---|---|
| Escopo | **Pronta para implementar.** O Fiscal troca o ICMS que o Taxify calculou numa nota ou num item, com motivo obrigatório. O Taxify **não cria regra fiscal**: o valor e o motivo são do Fiscal e aparecem como tal em todo lugar |
| Decidido pelo Tony (30/12) | Zerar ou informar outro valor (≥ 0); vale só para aquela nota/item do período; não cria regra; motivo obrigatório em texto livre; sem etapa de conferência depois, mas com trilha completa; selo em todo lugar; PDF, CSV e resumo refletem o ajuste; "Desfazer ajuste"; o que o e-Fisco cobra não muda e o pedido de revisão leva o motivo; o recálculo não apaga o ajuste e avisa quando o cálculo muda; quem edita regra da Fronteira ajusta |
| Contrato da API | **Fechado na seção 5.** Back e front em paralelo |
| Migration | Duas tabelas novas, pequenas. **Número a conferir pelo dev:** o próximo livre acima de V91_96 (a V91_96 é do filtro UF e ainda não está na master). Provisório: V91_97 |
| Variável de ambiente | Nenhuma (P-04): nada muda enquanto ninguém ajusta, e todo ajuste se desfaz |
| Perguntas | P-01 a P-06 com recomendação, decididas aqui (o Tony pode reverter). **Nenhuma é regra fiscal e nenhuma bloqueia** |

**Atenção para o dev:** partir da master (memória "deploy a partir da master"). As linhas citadas são aproximadas.

## 1. O que existe e é reaproveitado

| O quê | Onde |
|---|---|
| Cálculo da nota, refeito a cada abertura do relatório (não há resultado gravado) | `FronteiraService.report(Company, YearMonth)` (~:329): `FronteiraCalculator.calculate` → `toDto` → mapa `calcs` por documento |
| Resultado (CONFERE, COBROU_A_MAIS...) pela faixa `minimo`/`maximo` ± `CALC_TOLERANCE` (R$ 0,03) | `FronteiraService.resultado` (~:437) |
| Resumo e guia: `icmsCalculado`, `cobradoAMais`, `cobradoAMenos`, `valorGuia = icmsDevido − cobradoAMais` | `FronteiraService.Tally` (~:462), `FronteiraDTOs.Summary` |
| Item e nota do cálculo no JSON | `FronteiraRuleDTOs.ItemCalc`, `FronteiraRuleDTOs.NoteCalc` |
| PDF e CSV do relatório | `FronteiraReportPdf.pdf` / `.csv` (CSV só tem linha por nota) |
| Pedido de revisão (PDF e TXT): notas `COBROU_A_MAIS` com `diferenca > 0`; colunas Cenário e Fundamento vêm **só das regras** (`scenario`, `basis`); memória por item (`memory`); aviso de "regra a conferir" | `FronteiraRevisionRequestPdf.draft`, `pdf`, `text` |
| Permissão de escrita da Fronteira para regra da empresa: `INVOICES_AUDIT`; leitura: `INVOICES_VIEW` | `FronteiraResource` (classe e `POST /regras`); front `canWriteRules = auth.can('INVOICES_AUDIT')` (`fronteira.component.ts` ~:133) |
| Escritório bloqueado: GET e POST `@ReadOnlyOperation` liberados; o resto 403 `error.firm.access.blocked` | `security/FirmAccessInterceptor` |
| Empresa de outro escritório ou fora da carteira: 404 | `FronteiraService.company()` → `companyValidation.checkExist` |
| Auditoria de entidade (`createdBy`, `lastModifiedBy`...) | `AbstractAuditingEntity` (usada por `FronteiraRule`) |

## 2. Problema, objetivo e medida

**Problema.** Há notas em que o Fiscal sabe que o ICMS antecipado é outro (ex.: benefício fiscal, crédito presumido, um regime especial do fornecedor) e não vale a pena, ou não é certo, criar uma regra que pegaria outras notas. Hoje ele só tem duas saídas: criar uma regra estreita demais (que polui a tabela) ou voltar para a planilha, e aí o PDF, a guia ajustada e o pedido de revisão do Taxify ficam errados para aquela nota.

**Objetivo.** Ajustar o ICMS de uma nota ou de um item com um clique, com motivo, sem mexer em nenhuma outra nota, e com o ajuste visível e conferível em todas as saídas.

**Medida.** No paralelo de janeiro: zero regras criadas "só para uma nota" (contagem de regras com CNPJ + NCM + uma única nota pega no mês); o relatório do mês com ajustes bate com a planilha do Fiscal (mesma guia ajustada); nenhum pedido de revisão refeito à mão por causa de nota de exceção.

## 3. Usuários e cenário

| Perfil | O que faz |
|---|---|
| FISCAL com `INVOICES_AUDIT` (carteira, `users_companies`) | Ajusta, edita, desfaz e vê o histórico nas empresas da carteira |
| ADMIN | O mesmo, no escritório inteiro |
| Usuário só com `INVOICES_VIEW` | Vê selos, memória, aviso, histórico, PDF, CSV e pedido; não vê os botões |
| Plataforma (CS Hub) | Nada (F1-RN-15 não muda). Nenhuma rota no console |
| Escritório bloqueado | Somente leitura: tudo aparece; ajustar, editar e desfazer dão 403 `error.firm.access.blocked` e os botões ficam ocultos, como "Importar" e "Nova regra" hoje |

Plano: mesmo serviço do plano da Fronteira de hoje, sem serviço novo; no teste grátis funciona igual. Frequência: algumas notas por empresa e mês.

## 4. Histórias

- Como FISCAL, quero zerar o ICMS de uma nota com o motivo, para que o relatório, a guia e o pedido de revisão reflitam um benefício que a tabela não cobre.
- Como FISCAL, quero informar outro valor para um item só, para corrigir aquele produto sem criar regra.
- Como FISCAL, quero ver o cálculo original e o ajuste lado a lado, para conferir antes de mandar o pedido.
- Como FISCAL, quero ser avisado quando o cálculo mudou depois do meu ajuste, para decidir se ele ainda vale.
- Como ADMIN, quero saber quem ajustou, quando, de quanto para quanto e por quê, para responder ao cliente e à fiscalização.

## 5. Regras de negócio

### 5.1 O ajuste

| Regra | Descrição |
|---|---|
| **AJ-RN-01 Alvo** | Um ajuste vale para **(empresa, período `AAAA-MM`, documento, nível)**. Nível **NOTA** (`numeroItem = null`) ou **ITEM** (`numeroItem` = `FiscalDocumentItem.itemNumber`). O documento tem de estar no relatório do período: nota de uma linha do extrato do período (mesmo casamento CNPJ do emitente + número de `documentsOf`) **ou** entrada interestadual sem cobrança emitida no mês (mesma condição de `interstateEntries`). Fora disso: 404 `error.fronteira.adjustment.note.not.found`. Item que a nota não tem: 404 `error.fronteira.adjustment.item.not.found` |
| **AJ-RN-02 Modo e valor** | `ZERAR` (o valor é R$ 0,00; `valor` vem nulo ou 0) ou `VALOR` (`valor` obrigatório, `BigDecimal` ≥ 0, no máximo **2 casas decimais**, até 999.999.999,99). Mais casas, negativo, ausente no `VALOR` ou diferente de 0 no `ZERAR`: 400 `error.fronteira.adjustment.value.invalid`. **Sem arredondamento**: o valor gravado é o informado, escala 2 |
| **AJ-RN-03 Motivo** | Obrigatório, texto livre. Tira espaços das pontas e caracteres de controle (mantém quebra de linha). De **10 a 500** caracteres depois disso; fora: 400 `error.fronteira.adjustment.reason.required`. Placeholder: "Ex.: Benefício fiscal: crédito presumido conforme Decreto nº 00.000/0000, art. 0º". Nunca vai para log |
| **AJ-RN-04 Quando pode** | Só sobre nota/item **com cálculo**: nota cancelada (`motivo = NOTA_CANCELADA`), nota sem itens/sem XML completo (`SEM_CALCULO`), nota com `semRegra` no nível NOTA ou item `SEM_REGRA` no nível ITEM (`SEM_REGRA`, ver P-01): 409 `error.fronteira.adjustment.not.allowed` com o campo `motivo`. O valor de referência é o cálculo de agora: o service calcula **só aquele documento** com o mesmo `Context` do relatório do período (extrair de `report` um método `calcOf(company, month, document)`; nada de montar o relatório inteiro) |
| **AJ-RN-05 Valor igual ao calculado** | `valor` igual ao cálculo atual do Taxify (comparação em escala 2) na criação: 400 `error.fronteira.adjustment.same.value` (P-05). Na edição de um ajuste existente o mesmo valor é aceito (serve para "confirmar" depois do aviso, AJ-RN-12) |
| **AJ-RN-06 Um nível por nota** | Uma nota tem ajuste no nível NOTA **ou** ajustes em itens, nunca os dois (P-03). Pedir o outro nível: 409 `error.fronteira.adjustment.level.conflict` com `nivelExistente` (`NOTA` ou `ITEM`). Itens diferentes da mesma nota podem ter ajustes próprios |
| **AJ-RN-07 Não cria regra** | O ajuste não grava nada em `fronteira_rules`, não entra em `regras` (`ItemCalc.regras`), não muda o cálculo de nenhum outro documento, item ou período |
| **AJ-RN-08 Permissão e isolamento** | Escrever: `INVOICES_AUDIT` (o mesmo de "Nova regra" da empresa). Ler: `INVOICES_VIEW`. Empresa de outro escritório ou fora da carteira do FISCAL: 404 de hoje (`checkExist`). Ajuste (`id`) que não é da empresa informada: 404 `error.fronteira.adjustment.not.found`, sem revelar que existe. Escritório bloqueado: PUT e DELETE com 403 `error.firm.access.blocked` (sem `@ReadOnlyOperation`); GETs 200 |
| **AJ-RN-09 Concorrência (dois usuários, duas instâncias)** | Toda escrita: (1) trava a linha do documento (`SELECT ... FOR UPDATE` no documento fiscal) na transação; (2) confere `versao`: criação exige `versao = null` e não existir ajuste ativo no mesmo alvo; edição e desfazer exigem `versao` igual à gravada. Diferente: 409 `error.fronteira.adjustment.version.conflict` com `versaoAtual` (número, ou `null` se o ajuste foi desfeito). (3) Chave única no banco (AJ-DM) como segunda barreira: violação vira o mesmo 409. A trava (1) também impede que A crie no nível NOTA enquanto B cria no nível ITEM |

### 5.2 Efeito no cálculo e no resultado

| Regra | Descrição |
|---|---|
| **AJ-RN-10 Nível NOTA** | `NoteCalc.valor = minimo = maximo = valorAjustado`; `conferido = true` (o valor não depende de regra a conferir); `semRegra = false`. Os itens continuam com o cálculo original (memória intacta) |
| **AJ-RN-11 Nível ITEM** | No item ajustado: `valor = minimo = maximo = valorAjustado`, `conferido = true`, nunca `SEM_REGRA`. A nota soma como hoje (`calculate`): `valor = Σ valor`, `minimo = Σ minimo`, `maximo = Σ maximo`, `conferido = E` dos itens |
| **AJ-RN-12 Resultado e guia** | O `resultado`, a `diferenca` (= `icmsDevido − valor ajustado`), o `Tally`, o resumo (`icmsCalculado`, `cobradoAMais`, `cobradoAMenos`, `valorGuia`), o recorte do topo (`cfopFilter.totals`) e a `previaIcms` usam o valor **ajustado**, com as regras de hoje (`resultado`, tolerância R$ 0,03), sem caso especial. `icmsDevido` (o que o e-Fisco cobra) **nunca muda**. Ex.: extrato cobra 550,00, ajuste zera → `COBROU_A_MAIS`, diferença 550,00, vai para o pedido de revisão. Ajuste acima do cobrado → `COBROU_A_MENOS` |
| **AJ-RN-13 Aplicação no relatório** | Uma consulta por relatório: todos os ajustes ativos de (empresa, período), aplicados ao mapa `calcs` **antes** de montar linhas, entradas sem cobrança e o `Tally`. Ajuste de documento que já não está no relatório (extrato reimportado sem a nota) ou que ficou cancelado fica **inerte**: não aparece, não soma, não é apagado; volta se a nota voltar. Retificação da nota: o cálculo usa a versão nova (memória "retificada = tudo com a versão nova") e cai no AJ-RN-14 |
| **AJ-RN-14 Cálculo mudou** | O ajuste grava `valor_calculado` = o cálculo do Taxify do alvo no momento do salvar (criação e edição). No relatório, `valorCalculadoAtual` = o cálculo de agora do alvo (nota: `valor` antes do ajuste; item: `valor` do item; `null` se ficou sem regra). `calculoMudou = true` quando `valorCalculadoAtual` (escala 2) ≠ `valor_calculado`, ou ficou `null`. A tela mostra: "O cálculo mudou desde o ajuste: era R$ 550,00, agora R$ 560,00." (sem regra: "agora sem regra"). O ajuste continua aplicado; o aviso some quando alguém edita ou confirma (PUT com o mesmo valor e motivo, que regrava `valor_calculado`) ou desfaz |
| **Decisão (reviewer, 30/12) sobre AJ-RN-04/14** | A regra "não ajustar sem regra" vale só para **criar** ajuste. Um ajuste já existente cujo alvo ficou sem regra pode ser editado e confirmado (PUT com a `versao`): `valorCalculadoNoAjuste` passa a `null` e a tela segue com o aviso "agora sem regra" |
| **AJ-RN-15 Recalcular não apaga** | Regra criada, editada, conferida ou excluída, reimportação do extrato, sincronização com o e-Fisco, retificação: nada disso apaga ou altera ajuste. Só o PUT/DELETE desta spec mexe neles |
| **AJ-RN-16 Desfazer** | DELETE remove o ajuste ativo (com `versao`): o alvo volta ao cálculo normal na próxima abertura do relatório. A trilha fica (AJ-RN-17). Ajustar de novo depois cria um ajuste novo (id novo) |
| **AJ-RN-17 Trilha** | Toda escrita grava um evento: `CRIADO`, `ALTERADO`, `DESFEITO`, com quem (id e nome do usuário no momento), quando (UTC no banco, exibido em America/Recife), nível, item, modo, `valorCalculado`, `valorAjustado`, `valorAjustadoAnterior` (na alteração e no desfazer), motivo (o novo; no desfazer, o que estava). Eventos nunca são alterados nem apagados |

### 5.3 Exibição (tela, PDF, CSV, pedido)

| Regra | Descrição |
|---|---|
| **AJ-RN-20 Selo** | Nível NOTA: na linha da nota (e na entrada sem cobrança) o selo **"Zerado manualmente"** se `valorAjustado = 0`, senão **"Ajustado manualmente"**. Nível ITEM: no cabeçalho do item, o mesmo critério pelo valor do item; na linha da nota, "Ajustado manualmente · {n} item(ns)". Tooltip do selo: "Cálculo do Taxify R$ X → ajustado R$ Y. Motivo: ...". Com `calculoMudou`, o selo ganha o ícone de alerta |
| **AJ-RN-21 Memória** | Na tela a memória original do item (`memoria`) continua igual e, depois dela, um bloco "Ajuste manual": "Cálculo do Taxify: R$ X · Ajustado para: R$ Y · Motivo: ... · Por {nome} em {dd/MM/aaaa HH:mm} (Recife)"; no nível NOTA, o bloco fica no topo da memória da nota ("Cálculo do Taxify da nota: R$ X (soma dos itens abaixo) · Ajustado para R$ Y"). Mais o aviso do AJ-RN-14 quando houver. O backend **não** acrescenta linhas em `memoria` no JSON (evita duplicar no front); quem escreve o texto do PDF/TXT é o backend (AJ-RN-23 a 25) |
| **AJ-RN-22 Resumo do mês** | Bloco à parte `ajustes` no relatório (seção 6.3): notas ajustadas, itens ajustados, `icmsCalculadoOriginal` (Σ `valorCalculadoAtual` das notas com ajuste; item sem regra conta 0), `icmsAjustado` (Σ `valor` ajustado dessas notas), `diferenca = icmsAjustado − icmsCalculadoOriginal`, `calculoMudou` (quantos). Separado para as linhas do extrato e para as entradas sem cobrança. Na tela: card "Ajustes manuais": "{n} nota(s) · cálculo R$ 850,00 → ajustado R$ 240,00 (−R$ 610,00)". O `icmsCalculado` e a `valorGuia` do resumo já são com o ajuste (AJ-RN-12); o card mostra a diferença para o Fiscal conferir |
| **AJ-RN-23 PDF do relatório** | Resumo: depois dos cards, a linha "• Ajustes manuais: {n} nota(s), cálculo do Taxify R$ X → ajustado R$ Y (diferença R$ Z)." e, com `calculoMudou > 0`, "• {k} ajuste(s) com cálculo alterado depois do ajuste - confira.". Tabelas "Notas para pedir revisão" e "Todas as notas": a coluna Taxify mostra o valor ajustado com " (ajustado)"; "Cálculo usado" começa por "Ajustado manualmente: {motivo}" (nível NOTA) ou "Item {n} ajustado: {motivo}" (ITEM), seguido do cálculo de hoje. Seção nova "Ajustes manuais ({n})" antes de "Regras e fórmulas usadas": Registro, NF, Item ("nota" ou nº), Cálculo do Taxify, Ajustado, Motivo, Por, Em (Recife), e "cálculo mudou: era X, agora Y" quando houver. Nada aparece sem ajuste no mês |
| **AJ-RN-24 CSV** | Colunas acrescentadas **no fim**, sem renomear nem mover as existentes: `Cálculo original do Taxify;Ajuste manual;Motivo do ajuste;Ajustado por;Ajustado em;Cálculo mudou desde o ajuste`. `Cálculo do Taxify` passa a ser o valor ajustado. `Ajuste manual` = `nota`, `itens 1, 3` ou vazio. Motivo de itens: `Item 1: ... | Item 3: ...`. `Ajustado em` em America/Recife `dd/MM/aaaa HH:mm`. `Cálculo mudou...` = `sim`/`não`/vazio. **Proteção de fórmula**: célula de texto livre (motivo) que comece com `=`, `+`, `-`, `@`, tab ou CR leva `'` na frente |
| **AJ-RN-25 Pedido de revisão (PDF e TXT)** | A nota entra pelas regras de hoje (`COBROU_A_MAIS` e `diferenca > 0`), já com o valor ajustado em Calculado, Diferença e nos totais (`dueOnInvoices`, `contestado`, `extractAfterRevision`). Para a nota com ajuste: **Cenário** = "Ajuste manual do ICMS" (NOTA) ou o cenário de hoje + " · item(ns) {n} com ajuste manual" (ITEM). **Fundamento** = "Motivo do ajuste: {motivo}" (NOTA) ou "Item {n} - motivo do ajuste: {motivo}" por item ajustado, **antes** dos fundamentos das regras (NOTA: só o motivo, porque o valor não vem mais das regras). Com motivo, o `NO_BASIS` não aparece. **Memória**: a de hoje, mais "Ajuste manual: cálculo R$ X → R$ Y. Motivo: ...". Aviso novo no topo (como o de "a conferir"): "Há {n} nota(s) com ICMS ajustado manualmente (marcadas abaixo) - confira o motivo antes de protocolar."; a nota leva a marca "AJUSTE MANUAL". **Sem nome de usuário nem data do ajuste** no pedido (P-02): é documento para a SEFAZ |

## 6. Contrato da API

Base `/api/v1/fronteira` (classe já tem `@RequiresPermission(INVOICES_VIEW)`). Valores em JSON como número decimal com 2 casas (como hoje). Instantes novos em ISO-8601 com offset de Recife (`2026-12-30T14:05:00-03:00`).

### 6.1 Rotas novas

| Rota | Quem | Escritório bloqueado | Resposta |
|---|---|---|---|
| `PUT /ajustes` | `INVOICES_AUDIT` | 403 `error.firm.access.blocked` | 200 `Ajuste` (cria ou edita) |
| `DELETE /ajustes/{id}?companyId=&versao=` | `INVOICES_AUDIT` | 403 | 204 |
| `GET /ajustes/historico?companyId=&periodo=&documentId=` | `INVOICES_VIEW` | 200 | 200 `AjusteEvento[]`, mais recente primeiro (`em` desc, depois `id`), até 200 eventos, sem paginação (é por nota) |

Corpo do `PUT /ajustes`:

```json
{ "companyId": "0b6c...uuid", "periodo": "2026-12", "documentId": "7f1e...uuid",
  "numeroItem": null, "modo": "ZERAR", "valor": null,
  "motivo": "Benefício fiscal: crédito presumido conforme Decreto nº 00.000/0000, art. 0º (fictício)",
  "versao": null }
```

`numeroItem` nulo = nível NOTA. `versao` nulo = criar; número = editar o ajuste ativo do mesmo alvo.

`Ajuste` (resposta do PUT e campo `ajuste` no relatório):

| Campo | Tipo | Regra |
|---|---|---|
| `id` | uuid | |
| `versao` | long | Começa em 0, +1 a cada edição |
| `nivel` | `"NOTA"` \| `"ITEM"` | AJ-RN-01 |
| `numeroItem` | int \| null | |
| `modo` | `"ZERAR"` \| `"VALOR"` | AJ-RN-02 |
| `valorAjustado` | decimal | |
| `valorCalculadoNoAjuste` | decimal | AJ-RN-14 (gravado) |
| `valorCalculadoAtual` | decimal \| null | AJ-RN-14 (no relatório; no PUT = o de agora) |
| `calculoMudou` | boolean | AJ-RN-14 |
| `selo` | `"Ajustado manualmente"` \| `"Zerado manualmente"` | AJ-RN-20 |
| `motivo` | string | AJ-RN-03 |
| `criadoPor`, `criadoEm` | string, instante | Nome do usuário |
| `ajustadoPor`, `ajustadoEm` | string, instante | Última escrita |

`AjusteEvento`: `id`, `ajusteId`, `acao` (`CRIADO` \| `ALTERADO` \| `DESFEITO`), `nivel`, `numeroItem`, `modo`, `valorCalculado`, `valorAjustado`, `valorAjustadoAnterior` (null no CRIADO), `motivo`, `usuarioNome`, `em`.

### 6.2 Erros novos (formato único `{timestamp, status, code, message, details}`, extras no topo)

| Status | Code | Extra | Mensagem (pt) |
|---|---|---|---|
| 400 | `error.fronteira.adjustment.value.invalid` | | Informe um valor maior ou igual a zero, com até duas casas decimais. |
| 400 | `error.fronteira.adjustment.reason.required` | | Informe o motivo do ajuste (de 10 a 500 caracteres). |
| 400 | `error.fronteira.adjustment.same.value` | | O valor informado é igual ao calculado pelo Taxify; não há o que ajustar. |
| 404 | `error.fronteira.adjustment.note.not.found` | | Nota não encontrada no relatório deste período. |
| 404 | `error.fronteira.adjustment.item.not.found` | | Item não encontrado nesta nota. |
| 404 | `error.fronteira.adjustment.not.found` | | Ajuste não encontrado. |
| 409 | `error.fronteira.adjustment.not.allowed` | `motivo`: `NOTA_CANCELADA` \| `SEM_CALCULO` \| `SEM_REGRA` | Esta nota não pode ser ajustada: {cancelada / ainda sem cálculo / tem item sem regra; cadastre a regra}. (o front escolhe o texto pelo `motivo`) |
| 409 | `error.fronteira.adjustment.level.conflict` | `nivelExistente` | Esta nota já tem ajuste {na nota / em itens}. Desfaça-o antes de ajustar {os itens / a nota}. |
| 409 | `error.fronteira.adjustment.version.conflict` | `versaoAtual` (long \| null) | Outro usuário alterou este ajuste agora há pouco. Recarregue a nota e confira. |

`companyId`/`periodo`/`documentId` malformados: 400 `error.generic.bad.request` (como hoje).

### 6.3 Campos novos no relatório (`GET /fronteira`), aditivos, sempre presentes

`NoteCalc` (em `Line.calculo` e `Uncharged.calculo`): `valor`, `minimo`, `maximo`, `conferido` e `semRegra` passam a ser **com o ajuste** (AJ-RN-10/11).

| Campo novo | Tipo | Regra |
|---|---|---|
| `valorCalculado` | decimal \| null | Cálculo do Taxify da nota sem ajuste nenhum (`null` se sem regra); igual a `valor` sem ajuste |
| `ajuste` | `Ajuste` \| null | Ajuste no nível NOTA |
| `ajustado` | boolean | Nota com ajuste em qualquer nível |
| `itensAjustados` | int | Quantos itens com ajuste próprio |
| `selo` | string \| null | Texto da linha (AJ-RN-20); null sem ajuste |
| `calculoMudou` | boolean | Algum ajuste da nota com AJ-RN-14 |

`ItemCalc`: `valorCalculado` (decimal \| null, sem ajuste), `ajuste` (`Ajuste` \| null), `selo` (string \| null). `valor`/`minimo`/`maximo`/`conferido`/`tratamento` com o ajuste (o `tratamento` de hoje é mantido; o item ajustado nunca é `SEM_REGRA`, AJ-RN-04).

`Report.ajustes`: `{ "linhas": AjusteTotais, "semCobranca": AjusteTotais }`, com `AjusteTotais = { notas, itens, icmsCalculadoOriginal, icmsAjustado, diferenca, calculoMudou }` (zeros sem ajuste). `Summary` não muda de forma.

Exemplo (trecho, CT-02):

```json
"calculo": { "valor": 240.00, "minimo": 239.99, "maximo": 240.01, "valorCalculado": 300.00,
  "ajustado": true, "itensAjustados": 1, "selo": "Ajustado manualmente · 1 item", "calculoMudou": false,
  "ajuste": null,
  "itens": [ { "numeroItem": 2, "valor": 40.00, "valorCalculado": 100.00, "selo": "Ajustado manualmente",
    "ajuste": { "id": "...", "versao": 0, "nivel": "ITEM", "numeroItem": 2, "modo": "VALOR",
      "valorAjustado": 40.00, "valorCalculadoNoAjuste": 100.00, "valorCalculadoAtual": 100.00,
      "calculoMudou": false, "selo": "Ajustado manualmente", "motivo": "Regime especial do fornecedor (fictício)",
      "criadoPor": "Fiscal Um", "criadoEm": "2026-12-30T14:05:00-03:00",
      "ajustadoPor": "Fiscal Um", "ajustadoEm": "2026-12-30T14:05:00-03:00" } } ] }
```

### 6.4 Front: modelo

`core/models/fronteira.model.ts`: tipos `FronteiraAjuste`, `FronteiraAjusteEvento`, `FronteiraAjusteTotais`, entrada `FronteiraAjusteInput`; campos novos em `NoteCalc`, `ItemCalc` e `Report`. Serviço da Fronteira do front: `salvarAjuste`, `desfazerAjuste`, `historicoAjustes`.

## 7. Modelo de dados (migration única, número acima de V91_96)

**`fronteira_icms_adjustments`** (estado atual; uma linha por alvo ativo):

| Coluna | Tipo | Nota |
|---|---|---|
| `id` | BINARY(16) PK | |
| `company_id` | BINARY(16) NOT NULL, FK `companies` | O escritório vem da empresa |
| `period` | CHAR(7) NOT NULL | `2026-12` |
| `document_id` | BINARY(16) NOT NULL | FK do documento fiscal |
| `item_number` | INT NOT NULL DEFAULT 0 | **0 = nível NOTA** (evita NULL na chave única) |
| `mode` | VARCHAR(10) NOT NULL | `ZERAR` / `VALOR` |
| `adjusted_value` | DECIMAL(15,2) NOT NULL | |
| `calculated_value` | DECIMAL(15,2) NULL | AJ-RN-14 |
| `reason` | VARCHAR(500) NOT NULL | |
| `version` | BIGINT NOT NULL DEFAULT 0 | `@Version` |
| auditoria | `created_by`, `created_date`, `last_modified_by`, `last_modified_date` | `AbstractAuditingEntity`; mais `created_by_name`, `modified_by_name` VARCHAR(150) (nome na hora) |

Índice único `uk_fia_target (company_id, period, document_id, item_number)` (serve também à consulta do relatório por `company_id, period`). Desfazer apaga a linha (a trilha fica na tabela de eventos).

**`fronteira_icms_adjustment_events`** (só insere): `id`, `adjustment_id`, `company_id`, `period`, `document_id`, `item_number`, `action` VARCHAR(10), `mode`, `calculated_value`, `adjusted_value`, `previous_adjusted_value`, `reason` VARCHAR(500), `user_id`, `user_name` VARCHAR(150), `created_at` DATETIME(6) UTC. Índice `ix_fiae_doc (company_id, period, document_id, created_at)`.

Impacto: tabelas novas e pequenas (dezenas de linhas por empresa e mês); nenhuma tabela grande alterada; o relatório ganha uma consulta indexada.

## 8. Variáveis de ambiente

Nenhuma (P-04).

## 9. Logs (sem valor, motivo, CNPJ, número de nota ou chave)

- `fronteira.adjustment action={CRIADO|ALTERADO|DESFEITO} company={id} period={AAAA-MM} document={id} item={n|nota} adjustment={id} version={n}` (INFO).
- `fronteira.adjustment.conflict code={version|level} company={id} document={id}` (INFO).
- Relatório: no log de debug existente, `{n} ajuste(s) aplicado(s)` (contagem).

## 10. Critérios de aceite

| CA | RN | Dado / Quando / Então |
|---|---|---|
| CA-01 | 01, 02, 10, 12 | Dada a nota N1 cobrada 550,00 e calculada 550,00, quando o FISCAL zera com motivo, então a linha fica `COBROU_A_MAIS` com diferença 550,00, selo "Zerado manualmente", e o resumo soma 550,00 a `cobradoAMais` |
| CA-02 | 11, 20 | Dado o ajuste do item 2 de N2 para 40,00, então só o item 2 muda; a nota soma 240,00; o item mostra "Ajustado manualmente" e a linha "Ajustado manualmente · 1 item" |
| CA-03 | 03 | Sem motivo, ou com menos de 10 caracteres: 400 `reason.required` e nada é gravado |
| CA-04 | 02, 05 | Valor negativo, com 3 casas, ou igual ao calculado na criação: 400 com o code da tabela |
| CA-05 | 04, 06 | Nota cancelada, sem cálculo ou com item sem regra: 409 `not.allowed` com `motivo`; ajuste de item com ajuste de nota existente: 409 `level.conflict` |
| CA-06 | 07 | Depois de qualquer ajuste, nenhuma linha nova em `fronteira_rules` e o cálculo das outras notas (JSON) é idêntico |
| CA-07 | 14, 15 | Dado um ajuste e depois uma regra alterada que muda o cálculo de 550,00 para 560,00, quando o relatório abre, então o ajuste continua (valor 0,00) e a tela mostra "O cálculo mudou desde o ajuste: era R$ 550,00, agora R$ 560,00." |
| CA-08 | 16, 17 | Quando o FISCAL desfaz, então a nota volta ao cálculo normal, o selo some e o histórico mostra CRIADO e DESFEITO com quem, quando, valores e motivo |
| CA-09 | 22 | O card "Ajustes manuais" e `Report.ajustes` mostram notas, itens, cálculo original × ajustado e a diferença; `valorGuia` = `icmsDevido − cobradoAMais` com os valores ajustados |
| CA-10 | 23 | O PDF do relatório mostra o valor "(ajustado)", o motivo em "Cálculo usado", a linha de ajustes no resumo e a seção "Ajustes manuais" |
| CA-11 | 24 | O CSV traz as 6 colunas novas no fim, cabeçalho de antes intacto, e motivo começando por "=" sai com "'" |
| CA-12 | 25 | O pedido de revisão (PDF e TXT) lista a nota ajustada com Calculado ajustado, Fundamento "Motivo do ajuste: ...", memória com o ajuste, o aviso de ajuste manual e sem nome de usuário |
| CA-13 | 09 | Dois usuários salvando o mesmo alvo com a mesma `versao`: um recebe 200, o outro 409 `version.conflict` com `versaoAtual`; nunca ficam dois ajustes ativos no mesmo alvo |
| CA-14 | 08 | Usuário de outro escritório ou FISCAL fora da carteira: 404 em PUT, DELETE e histórico, corpo sem dado; só `INVOICES_VIEW`: PUT/DELETE 403 (permissão), selos visíveis, botões ocultos |
| CA-15 | 08 | Escritório bloqueado: PUT e DELETE 403 `error.firm.access.blocked`; relatório, histórico, PDF, CSV e pedido 200 com os ajustes |
| CA-16 | 17, 9 | Os logs não trazem valor, motivo, CNPJ, número ou chave da nota |

## 11. Casos de teste (dados fictícios)

Empresa fictícia de PE, CNPJ 11.444.777/0001-61; fornecedores fictícios de MG (CNPJ 11.222.333/0001-81). Período 2026-12. Usuários "Fiscal Um" e "Fiscal Dois" (`fiscal1@exemplo.test`, `fiscal2@exemplo.test`). Extrato com `icmsARecolher` 970,00 e três notas:

| Nota | Cobrado | Cálculo do Taxify (valor; mín–máx) | Resultado hoje |
|---|---|---|---|
| N1 | 550,00 | 550,00; 549,98–550,02 | CONFERE |
| N2 | 300,00 | 300,00 = item 1 200,00 (199,99–200,01) + item 2 100,00 (100,00–100,00); 299,99–300,01 | CONFERE |
| N3 | 120,00 | 100,00; 100,00–100,00 | COBROU_A_MAIS, 20,00 |

Antes: `icmsDevido` 970,00; `icmsCalculado` 950,00; `cobradoAMais` 20,00; `valorGuia` 950,00.

| CT | Cenário | Esperado |
|---|---|---|
| CT-01 | Fiscal Um zera N1 (`ZERAR`, motivo de 60 caracteres) | 200, `versao 0`, `valorCalculadoNoAjuste 550,00`. N1: valor = mín = máx = 0,00; 550,00 > 0,03 → `COBROU_A_MAIS`, diferença 550,00, selo "Zerado manualmente", `conferido true`. Evento CRIADO |
| CT-02 | Fiscal Um ajusta N2 item 2 para 40,00 | Item 2 valor 40,00 (mín = máx 40,00); N2 valor 240,00, mín 239,99, máx 240,01; 300,00 > 240,04 → `COBROU_A_MAIS`, diferença 60,00. Item 1 intacto |
| CT-03 | **Total do mês** com CT-01 e CT-02 | `icmsCalculado` = 0 + 240 + 100 = **340,00**; `cobradoAMais` = 550 + 60 + 20 = **630,00**; `valorGuia` = 970 − 630 = **340,00**; `icmsDevido` 970,00 (igual). `ajustes.linhas` = notas 2, itens 1, `icmsCalculadoOriginal` 550 + 300 = **850,00**, `icmsAjustado` 0 + 240 = **240,00**, `diferenca` **−610,00**, `calculoMudou 0` |
| CT-04 | **Pedido de revisão** (PDF e TXT) com CT-03 | 3 notas; cobrado 970,00; devido 340,00; contestado 630,00; extrato após a revisão 970 − 630 = 340,00. N1: Cenário "Ajuste manual do ICMS", Fundamento "Motivo do ajuste: ..." (sem `NO_BASIS`), memória termina em "Ajuste manual: cálculo R$ 550,00 → R$ 0,00. Motivo: ...", marca AJUSTE MANUAL. N2: cenário de hoje + "· item(ns) 2 com ajuste manual", Fundamento "Item 2 - motivo do ajuste: ..." e depois os das regras. Aviso "Há 2 nota(s) com ICMS ajustado manualmente". Nenhum "Fiscal Um" no texto |
| CT-05 | **PDF do relatório** com CT-03 | Resumo com "Ajustes manuais: 2 nota(s), cálculo do Taxify R$ 850,00 → ajustado R$ 240,00 (diferença -R$ 610,00)"; N1 "R$ 0,00 (ajustado)", "Cálculo usado" começa por "Ajustado manualmente: ..."; seção "Ajustes manuais (2)" com Por "Fiscal Um" e Em em horário de Recife |
| CT-06 | **CSV** com CT-03 | Cabeçalho = o de hoje + `;Cálculo original do Taxify;Ajuste manual;Motivo do ajuste;Ajustado por;Ajustado em;Cálculo mudou desde o ajuste`. N1: `Cálculo do Taxify` 0,00, original 550,00, `nota`; N2: 240,00, 300,00, `itens 2`, motivo `Item 2: ...`; N3: colunas novas vazias. Motivo "=SOMA(A1)" sai `'=SOMA(A1)` |
| CT-07 | Ajuste acima do cobrado: N3 para 130,00 | 120,00 < 130,00 − 0,03 → `COBROU_A_MENOS`, `cobradoAMenos` +10,00; N3 sai do pedido de revisão |
| CT-08 | **Desfazer** N1 (`versao 0`) | 204; N1 volta a 550,00 / CONFERE, sem selo; `cobradoAMais` 80,00, `valorGuia` 890,00; histórico: DESFEITO (anterior 0,00, motivo que estava) e CRIADO. Ajustar N1 de novo cria id novo, `versao 0` |
| CT-09 | **Recálculo depois do ajuste**: com N1 zerada, uma regra é editada e o cálculo de N1 passa a 560,00 | N1 continua 0,00, `COBROU_A_MAIS` 550,00; `valorCalculadoAtual 560,00`, `calculoMudou true`, aviso "era R$ 550,00, agora R$ 560,00"; `ajustes.linhas.icmsCalculadoOriginal` = 560 + 300 = 860,00, `calculoMudou 1`. PUT com mesma valor/motivo e `versao 0` → 200, `versao 1`, aviso some, evento ALTERADO |
| CT-10 | Regra excluída e o item de N2 fica sem regra | O ajuste do item 2 continua; se o item 1 ficou sem regra, `valorCalculadoAtual` do item 2 segue 100,00, mas a nota fica `semRegra` → `SEM_REGRA` como hoje (o ajuste só cobre o item 2). Ajuste de N1 com N1 sem regra: aplicado, `valorCalculadoAtual null`, aviso "agora sem regra" |
| CT-11 | **Concorrência na criação**: Fiscal Um e Fiscal Dois enviam PUT de N3 com `versao null` ao mesmo tempo, em instâncias diferentes | Um 200; o outro 409 `version.conflict` com `versaoAtual 0`; uma só linha em `fronteira_icms_adjustments` |
| CT-12 | **Concorrência na edição/desfazer**: ambos com `versao 0`; Um edita (→ 1); Dois edita com 0 | 409 `versaoAtual 1`. Um desfaz com 1; Dois edita com 1 → 409 `versaoAtual null` |
| CT-13 | Concorrência de nível: Um cria nível NOTA em N2 e Dois cria item 1 de N2 ao mesmo tempo | Um 200, o outro 409 `level.conflict` (ou `version.conflict`), nunca os dois ativos |
| CT-14 | Validações | `VALOR` −1,00 / 10,005 / ausente → 400 `value.invalid`; `ZERAR` com 5,00 → 400; motivo "   curto  " → 400 `reason.required`; 501 caracteres → 400; N1 com 550,00 na criação → 400 `same.value`; nota cancelada → 409 `NOTA_CANCELADA`; item 9 de N2 → 404 `item.not.found`; documento de 2026-11 pedido em 2026-12 → 404 `note.not.found` |
| CT-15 | **Isolamento** | Usuário do escritório B: PUT com a empresa de A → 404; DELETE com id de ajuste de A e `companyId` de uma empresa de B → 404 `adjustment.not.found`; histórico → 404. FISCAL de A sem a empresa na carteira → 404 |
| CT-16 | Permissão | Usuário só `INVOICES_VIEW`: PUT/DELETE 403; GET relatório e histórico 200 com selos |
| CT-17 | **Escritório bloqueado** | PUT e DELETE 403 `error.firm.access.blocked`; relatório, histórico, PDF, CSV e pedido 200 com os ajustes |
| CT-18 | **Fuso e virada de mês** | Ajuste salvo em 30/12/2026 23:30 de Recife (31/12 02:30 UTC): `criadoEm` "2026-12-30T23:30:00-03:00", CSV "30/12/2026 23:30"; o ajuste é de 2026-12 (o do pedido), não aparece no relatório de 2027-01 |
| CT-19 | Entrada sem cobrança (sem extrato) com item ajustado de 80,00 para 0,00 | `previaIcms` cai 80,00; `ajustes.semCobranca` notas 1, original 80,00, ajustado 0,00; selo na entrada |
| CT-20 | Extrato reimportado sem N1 | Ajuste de N1 inerte (não aparece nem soma), linha preservada; reimportação com N1 → volta |
| CT-21 | Regressão sem nenhum ajuste no mês | JSON do relatório idêntico ao de antes (só campos novos com nulos/zeros), PDF/CSV/pedido sem nenhuma menção a ajuste, CSV só com as colunas novas vazias |
| CT-22 | Desempenho na maior empresa de PE da homologação | Relatório no máximo 5% mais lento (uma consulta a mais, indexada) |

## 12. Tarefas por agente

Contrato fechado na seção 6: **back e front em paralelo.**

| Tarefa | Agente | Entrega |
|---|---|---|
| **B-01** | dev-backend-taxify | Migration (número acima de V91_96), entidades, repositórios, `FronteiraAdjustmentService` com PUT/DELETE/GET histórico (AJ-RN-01 a 09, 15 a 17), `calcOf` extraído do relatório, trava do documento, `@Version`, erros e mensagens pt da 6.2, logs da seção 9. Rotas em `FronteiraResource` com `INVOICES_AUDIT` (sem `@ReadOnlyOperation`). Testes CT-01, CT-11 a CT-18 |
| **B-02** | dev-backend-taxify | Aplicar os ajustes no relatório (AJ-RN-10 a 14, 20, 22): uma consulta por (empresa, período), ajuste do mapa `calcs` antes de linhas/`Tally`/prévia, campos da 6.3, `Report.ajustes`. Testes CT-02, CT-03, CT-07 a CT-10, CT-19 a CT-22 |
| **B-03** | dev-backend-taxify | PDF e CSV do relatório (AJ-RN-23, 24, proteção de fórmula). Testes CT-05, CT-06 |
| **B-04** | dev-backend-taxify | Pedido de revisão PDF e TXT (AJ-RN-25): cenário, fundamento com motivo, memória, aviso e marca. Teste CT-04 |
| **F-01** | dev-frontend-taxify | Modelo e serviço (6.4) |
| **F-02** | dev-frontend-taxify | `fronteira.component.html`: selos na linha da nota, na entrada sem cobrança e no cabeçalho do item (tooltip AJ-RN-20); bloco "Ajuste manual" e aviso de cálculo alterado na memória (~:478-507, AJ-RN-21); card "Ajustes manuais" no resumo (~:148, AJ-RN-22). Valores exibidos já vêm ajustados do backend |
| **F-03** | dev-frontend-taxify | Botão "Ajustar ICMS" na linha e no item (só com `canWriteRules` e escritório não bloqueado, como "Nova regra"); modal: "Cálculo do Taxify: R$ X", opção Zerar / Informar outro valor (moeda pt-BR, ≥ 0, 2 casas), motivo com placeholder e contador 10-500, Salvar; com ajuste: "Editar ajuste", "Desfazer ajuste" (confirmação: "Voltar ao cálculo do Taxify (R$ X)?"), "Histórico" (lista de eventos, horário de Recife). Tratar 409 `version.conflict` (mensagem + recarregar), `level.conflict` e `not.allowed` (texto pelo `motivo`). Depois de salvar/desfazer, recarregar o relatório mantendo filtros e a nota aberta |
| **Q-01** | qa-taxify | CT-01 a CT-22 por HTTP real (CT-11/13 com duas requisições paralelas), telas no Chrome headless (selos, memória, aviso, card, modal, somente leitura), PDF/TXT/CSV abertos e conferidos |

## 13. Riscos, go-live e fora do escopo

- **R-01 Motivo vai para a SEFAZ.** O texto livre entra no pedido de revisão. Mitigação: aviso no topo do pedido, marca por nota, o pedido continua rascunho para o contador conferir (`DRAFT_NOTE`).
- **R-02 Guia reduzida sem conferência.** Por decisão do Tony não há etapa de conferência; o card do resumo, o selo e a seção do PDF deixam o efeito à vista; a trilha responde quem/quando/por quê.
- **R-03 Ajuste esquecido depois de mudança de regra.** Mitigação: AJ-RN-14 (aviso, contagem no resumo e no PDF).
- **R-04 Ajuste inerte.** Nota que sai do extrato deixa o ajuste guardado e invisível; aceito (volta se a nota voltar). Uma tela de "ajustes órfãos" fica fora do escopo.
- **Go-live:** esteira normal (revisão, QA, suíte completa por mexer no cálculo do relatório), deploy autorizado da fila; sem SES, jurídico ou infra. Backup antes (migration nova).
- **Fora do escopo:** ajuste em lote; ajustar nota sem regra (P-01); ajuste de outros campos (base, alíquota, MVA); levar o ajuste para a apuração ou o Domínio; e-mail ou notificação de ajuste.

## 14. Perguntas em aberto

Nenhuma é regra fiscal e nenhuma bloqueia; decididas aqui pela recomendação (o Tony pode reverter).

| P | Pergunta | Opções | Recomendação | Impacto se for diferente |
|---|---|---|---|---|
| P-01 | Pode ajustar nota/item **sem regra**? | (a) não, 409 `SEM_REGRA`; (b) sim, o valor manual cobre o item | **(a)**: o ajuste é exceção sobre um cálculo; sem regra, o caminho é cadastrar a regra (senão o "sem regra" deixa de puxar a tabela) | (b) tira a checagem do AJ-RN-04 e o `valorCalculadoNoAjuste` passa a aceitar null; CT-14 muda |
| P-02 | O pedido de revisão mostra quem ajustou? | (a) não; (b) sim | **(a)**: documento externo; quem/quando fica no PDF interno, no CSV e no histórico | (b) uma linha a mais no B-04 |
| P-03 | Nota e itens ajustados ao mesmo tempo? | (a) um nível por nota; (b) nota vence os itens | **(a)**: evita valor que ninguém entende de onde veio | (b) tira o `level.conflict`; a regra de precedência entra no B-02 |
| P-04 | Chave `TAXIFY_*` desligada? | (a) sem chave; (b) `TAXIFY_FRONTEIRA_ICMS_ADJUST_ENABLED=false` | **(a)**: nada muda até alguém ajustar, todo ajuste se desfaz, produção é beta | (b) chave no back (rotas 404 e ajustes ignorados) e um campo para o front esconder o botão |
| P-05 | Aceitar valor igual ao calculado na criação? | (a) rejeitar; (b) aceitar | **(a)**: sem efeito, só polui a trilha | (b) tira o `same.value` |
| P-06 | "Cálculo original" do resumo usa o cálculo de agora ou o gravado no ajuste? | (a) o de agora; (b) o gravado | **(a)**: compara com o que o Taxify faria hoje; o gravado aparece no aviso do AJ-RN-14 | (b) muda a soma do AJ-RN-22 e o CT-09 (850,00 em vez de 860,00) |
