# Exportação das notas de entrada para o Domínio, pronta para importar

- **Data:** 07/12/2026 (pedido urgente do Tony)
- **Prefixo:** `DOM`
- **Chave:** `TAXIFY_DOMINIO_EXPORT_ENABLED` (padrão `false`)

## 0. Status e decisões

| Item | Situação |
|---|---|
| **Status (07/12/2026)** | **Backend implementado** na branch `feature/exportacao-dominio` (B-DOM-01 a 06), com a chave `TAXIFY_DOMINIO_EXPORT_ENABLED=false`. Decididas as P-DOM-02, 03, 04, 06 e 07 (seção 16.0). **Falta:** front (F-DOM-01 a 03), homologação no Domínio (D-DOM-01) e os códigos do leiaute em configuração |
| Decisão do Tony (07/12, opção 1) | O Taxify gera uma exportação própria para o Domínio, com o **CFOP de entrada explícito por item**, calculado pelas regras do Taxify (fornecedor + produto, com o 1º dígito pelo `idDest`, como o `OperationCfops` já faz). O XML assinado não é alterado nessa saída. O resto do Taxify (captura, regras, retificação, telas, conferência e apuração) **não muda** |
| Formato recomendado | TXT **"Leiaute Domínio Sistemas com Separador"**: registros `0000`, `1000`, `1020` e, opcionalmente, `0020`. É o leiaute oficial publicado pela Domínio, que tem campo de CFOP na nota (`1000`, campo 6) e no item (`1030`, campo 34). Ver a seção 2 |
| **Pronto para implementar já** | Resolvedor do CFOP de entrada (B-DOM-03), seleção e prévia (B-DOM-04), tabela de acumuladores (B-DOM-02), botão e prévia no front (F-DOM-01 a 03). Nada disso depende do leiaute fechado |
| **Bloqueia o gerador do TXT (B-DOM-05) e o go-live** | Homologação do leiaute no Domínio (**D-DOM-01**, feita pelo Fiscal numa empresa de teste) e as perguntas **P-DOM-02** (acumulador), **P-DOM-03** (nota com mais de um CFOP) e **P-DOM-04** (valor contábil por CFOP) |
| Decisão separada e urgente do Tony | **P-DOM-01:** o ZIP de XML volta a entregar o **original** por padrão (entrega 0, B-DOM-00). É o que evita o erro da NF-e 508 hoje, mesmo antes desta feature existir |
| Recomendação provisória ao time | Seção 1.4: importar no Domínio **só o XML original** e ajustar a tabela de conversão de CFOP do Domínio |
| **Revogação parcial (decisão do Tony de 10/12/2026)** | A regra de que esta saída não altera o XML assinado (linha acima, DOM-RN-18 e a última história da seção 4) fica **revogada só para o formato XML** do botão "Exportar para o Domínio": a nota retificada sai com o CFOP espelho de saída do CFOP retificado (2124 → 6124). Ver [2026-12-10-dominio-xml-cfop-espelho-saida.md](2026-12-10-dominio-xml-cfop-espelho-saida.md). O TXT desta spec não muda |

## 1. Problema e objetivo

### 1.1 O que aconteceu (dados reais descritos sem número de cliente)
- A NF-e 508 da KDM (fornecedor do RN, destinatário em PE) traz CFOP **6124** no XML do fornecedor. A regra de produto do Taxify define a entrada como **2124**. A retificação gravou 2124 **dentro do XML**, no `det/prod/CFOP`, que é o campo do emitente (`tpNF=1`). O Tony importou esse XML no Domínio, que lançou **2949**.
- A NF-e 442 teve o mesmo problema: 6105 virou 2556 no XML retificado.

### 1.2 Por que aconteceu (agora com fonte da Domínio)
A hipótese do Tony está confirmada pela documentação oficial da Domínio:
- Na importação de entradas por XML, o Domínio **converte o CFOP de saída do emitente (5/6/7) em CFOP de entrada** pela guia *Entradas > CFOP* da *Configuração de Importação*. O padrão é 5→1, 6→2 e 7→3, com exceções por CST, fornecedor e produto ([Central de Soluções Domínio, código 921](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=921)).
- Quando o XML chega com CFOP começando por 1, 2 ou 3, a Domínio diz textualmente que o arquivo **não é o XML original do fornecedor**: outro programa o alterou e a conversão não funciona. A orientação é importar só os XMLs originais ([código 4643](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=4643)).
- O CFOP que não casa com nenhuma relação cai no CFOP de exceção configurado em *Definir exceções*, com campos separados para estadual e interestadual (código 921). O 2949 é, muito provavelmente, a exceção interestadual configurada na CS Hub. **A confirmar pelo Fiscal** na configuração do Domínio.

### 1.3 Objetivo
Gerar, a partir do que o Taxify já tem, um arquivo de **notas de entrada** que o Domínio importa **sem converter CFOP**. O CFOP de entrada de cada item vem das regras do Taxify, e cada CFOP vem com a memória de cálculo: de qual regra saiu.

**Como medir:**
- Notas exportadas que o Fiscal precisou corrigir o CFOP no Domínio. Meta: **0** no paralelo.
- Tempo do Fiscal por empresa no lançamento das entradas, medido antes e depois no paralelo. Meta: cair pela metade.
- Lançamentos em CFOP genérico (x949) vindos de nota com regra no Taxify. Meta: **0**.

### 1.4 Recomendação provisória (até a feature entrar em produção)
1. **Não importar XML retificado no Domínio.** Usar o "Baixar XML" individual, que já entrega o **original** (seção 9), ou o ZIP só depois da B-DOM-00. Até lá, o ZIP entrega o retificado quando existe (EXZ-RN-06).
2. **Ajustar a conversão no Domínio** (*Arquivos > Configuração de Importação > NF-e Arquivo XML > Entradas > CFOP*):
   - incluir a relação CFOP de saída → CFOP de entrada (ex.: 6124 → 2124);
   - quando a entrada depende do produto ou do fornecedor (ex.: 5102 → 1556 para material de uso e consumo), usar a coluna *Produtos* ("Selecionar") ou a *Exceção por fornecedor* ([código 921](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=921), [código 4643](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=4643));
   - a exceção por produto e por fornecedor só vale na importação de NF-e por XML e exige o produto ou o fornecedor já cadastrado no Domínio (código 921).
3. **Alternativa por produto:** ligar *Entradas > Opções > "importar as notas de entrada conforme o CFOP do cadastro do produto"* e relacionar os CFOPs no cadastro do produto (*Importações > Entradas > CFOPs*). Dá para fazer em lote por *Utilitários > Alterar Produtos* ([código 882](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=882)).
4. **Fonte dos CFOPs:** a tela de regras do Taxify mostra, por produto e fornecedor, o CFOP da regra. O Fiscal copia de lá. O Taxify **não** gera essa configuração do Domínio (fora do escopo).
5. **NF-e 508 e 442:** excluir os lançamentos no Domínio e reimportar o XML original depois do ajuste.

## 2. Pesquisa: formatos de importação de entradas no Domínio

### 2.1 Caminhos que existem (fonte: [código 2095](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=2095))

| Caminho | Informa o CFOP de entrada sem conversão? | Avaliação |
|---|---|---|
| **XML da NF-e** (Importação Padrão / *NF-e Arquivo XML*) | **Não.** Converte o CFOP do emitente pela tabela; XML com CFOP de entrada é tratado como alterado (4643) | É o caminho de hoje e a causa do erro. Serve só com o XML original e a tabela de conversão ajustada (1.4) |
| **API** (Onvio) | **Não.** Segue as configurações de XML já cadastradas; no Domínio Web é idêntico ao Local ([código 6901](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=6901), via resumo de busca) | Mesmo problema do XML |
| **TXT "Leiaute Domínio Sistemas com Separador"** | **Provável que sim, a confirmar.** O CFOP é campo do registro (nota e item); a documentação não fala em conversão nesse caminho | **Recomendado** (2.2) |
| **Planilha Excel** (*Notas Fiscais de Entradas (Leiaute Domínio - Excel) (2.0)*) | Não documentado | **Não serve:** a própria Domínio diz que o modelo é para quem não tem ERP e só para notas **não eletrônicas** ([código 9262](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=9262)) |
| **SPED Fiscal (EFD ICMS/IPI)** | Na EFD, o C170/C190 de entrada já traz o CFOP do destinatário; a importação pelo Domínio não foi verificada | **Alternativa B**, se o TXT falhar na homologação. Leiaute público (Guia Prático da EFD), mas pesado: 0000, 0150, 0190, 0200, C100, C170, C190 e 9999, todos coerentes. Esforço G |

### 2.2 Leiaute recomendado: "Domínio Sistemas com Separador"
Fonte única e oficial: [Central de Soluções Domínio, código 672, "Leiaute: Domínio Sistemas com Separador"](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=672). A página não mostra data nem versão, e a D-DOM-02 registra a data da consulta. Menu de importação: *Utilitários > Importação > Importação Padrão > "Leiaute Domínio Sistemas com Separador"*. O menu vem de material de terceiro ([Omie](https://ajuda.omie.com.br/pt-BR/articles/9009287-importando-os-lancamentos-contabeis-no-sistema-dominio-leiaute-com-separador)) e a D-DOM-01 confirma.

**Regras gerais publicadas:**
- separador `|` (pipe);
- data `dd/mm/aaaa`;
- campo "Numérico" só com inteiros;
- campo "Decimal" com as casas indicadas (os exemplos da página usam vírgula).

**Não publicado (vai para a D-DOM-01):**
- codificação do arquivo;
- se a linha começa e termina com `|`;
- como representar campo vazio;
- se o `0000` é obrigatório no início;
- quais campos são obrigatórios: a página só marca condições, nenhum campo como obrigatório.

**Registros que interessam (campos transcritos da página oficial):**

| Registro | Campos que o Taxify preencheria (nº: nome) | Observação |
|---|---|---|
| `0000` Identificação da empresa | 1: "0000"; 2: inscrição da empresa (CNPJ/CPF só números) | Uma empresa por arquivo |
| `0020` Cadastro de fornecedores (opcional, P-DOM-11) | 1: "0020"; 2: inscrição; 3: razão social (até 150); 5–8: endereço; 9: código do município ("estadual, federal ou IBGE/RAIS"); 10: UF; 12: CEP; 13: inscrição estadual | A página **não diz** se cadastra sozinho o fornecedor que não existe |
| `1000` Notas Fiscais de Entrada | 1: "1000"; 2: código da espécie; 3: inscrição do fornecedor; 5: **código do acumulador**; 6: **CFOP**; 8: número; 9: série; 11: data da entrada; 12: data de emissão; 13: valor contábil; 17: emitente (P/T); 26: frete; 27: seguro; 28: despesas; 39: valor dos produtos; 41: situação da nota (códigos 0, 1, 2, 6, 7, 8, 9, 10, sem significado publicado); 44: IE do fornecedor; 54: chave da NF-e; **57: "CFOP documento fiscal"**; 90: IPI; 91: ICMS ST | O campo 57 indica que o Domínio guarda **à parte** o CFOP do documento (do fornecedor) e o CFOP de lançamento (campo 6). Hipótese a confirmar na D-DOM-01 |
| `1020` Notas Fiscais de Entrada – Impostos | 1: "1020"; 2: código do imposto; 3: % de redução; 4: base; 5: alíquota; 6: valor; 7: isentas; 8: outras; 9: IPI; 10: ST; 11: valor contábil | **Os códigos do imposto não estão publicados na página.** Ela cita só "39-IRRFP", "08-DIFALI", "27-ICMSA" e "63-IRRF-APF"; os de ICMS, IPI e ST vêm da D-DOM-01/02 |
| `1030` Notas Fiscais de Entrada – Estoque (por item) | 2: código do produto; 3: quantidade; 10: CST; 13: base ICMS; 15: alíquota ICMS; 22: ICMS; 23: ST; **34: CFOP**; 27: valor unitário etc. | Exige **código de produto do Domínio** (e provavelmente o produto cadastrado, registro `0100`). **Fora da fase 1** (P-DOM-03) |

**O que a pesquisa não conseguiu confirmar** (vira D-DOM-01 ou pergunta):
1. se o CFOP do campo 6 do `1000` é gravado **sem passar pela tabela de conversão**;
2. se o acumulador é obrigatório no TXT ou se o Domínio aplica a relação acumulador × CFOP da configuração;
3. se o fornecedor é cadastrado sozinho;
4. os códigos de espécie (NF-e), de situação "regular" e de imposto (ICMS, IPI e ST);
5. se uma nota pode ter mais de um `1000` (um por CFOP);
6. a codificação;
7. se o comportamento é igual no Domínio Local e no Domínio Web.

**Decisão de produto:** o gerador do TXT é escrito com esses códigos em **configuração** (seção 7). A homologação ajusta a configuração, sem precisar de nova release.

## 3. Usuários e cenário

| Perfil | O que pode | Observação |
|---|---|---|
| ADMIN do escritório | Exporta de qualquer empresa; edita os acumuladores do escritório e de qualquer empresa | |
| FISCAL | Exporta só das empresas da carteira (`users_companies`); edita os acumuladores dessas empresas se tiver `FISCAL_RULES_MANAGE` | Empresa fora da carteira = 404 |
| Usuário de outro escritório | Nada | 404 `error.Company.not.found`, nunca 403 |
| Plataforma (CS Hub) | Nada pelo console | F1-RN-15 |

- **Frequência:** fechamento do mês, de 1 a 3 vezes por empresa.
- **Permissões:**
  - exportar e ver a prévia: `INVOICES_VIEW`, como o ZIP de XML;
  - acumuladores: `FISCAL_RULES_VIEW` para ver e `FISCAL_RULES_MANAGE` para editar.
- **Serviço do plano:** nenhum novo na fase 1 (P-DOM-12). Teste grátis igual.
- **Escritório bloqueado:**
  - exporta e vê a prévia, porque é leitura (como o EXZ, spec SaaS item 5);
  - **não edita** acumuladores, porque é escrita (403 `error.firm.readOnly` do mecanismo existente).
- **Chave desligada:** as rotas novas respondem 404 `error.dominioExport.disabled` e o botão não aparece.

## 4. Histórias
- Como FISCAL, quero exportar as entradas do mês de uma empresa num arquivo que o Domínio importa com o CFOP de entrada da regra do Taxify, para não corrigir CFOP à mão nem ver nota cair no 2949.
- Como FISCAL, quero ver **antes** de exportar quantas notas vão, quais CFOPs vão sair e quais notas ficam de fora (e por quê), para resolver as regras que faltam antes de importar.
- Como FISCAL, quero saber de qual regra veio cada CFOP (fornecedor ou geral, CFOP cadastrado, `idDest`), para conferir no paralelo.
- Como ADMIN, quero cadastrar uma vez o acumulador do Domínio para cada CFOP de entrada e poder trocar por empresa, para o arquivo sair completo.
- Como Tony, quero que o XML assinado nunca seja a peça que leva o CFOP de entrada ao Domínio.

## 5. Regras de negócio

### 5.1 O que entra

| Regra | Descrição |
|---|---|
| **DOM-RN-01 Uma empresa, um período** | A exportação é de **uma empresa** (o `0000` identifica uma só). Período pela **data de emissão**, com a mesma conversão da lista (`IssuePeriod.start`/`endExclusive`, horário de Recife). Período obrigatório, de até 31 dias. Fora disso: 400 `error.dominioExport.filter.invalid` com `invalidField` |
| **DOM-RN-02 Filtros da lista** | O corpo é o `XmlSearchFilterDTO` da lista de NF-e (último filtro **aplicado**, como na EXZ-RN-03), reaproveitando o mesmo predicado (`FiscalDocumentSearchFilter` via `screenFilter`), sem consulta paralela. O backend **força** `direction = ENTRY` e `documentTypes = [NFE]`, seja qual for a aba. Os demais filtros (`numero`, `participant`, `cfops`, `reviewStatus`, `origem`, `fonte`, `divergencia`) valem como na lista |
| **DOM-RN-03 Só NF-e de entrada de terceiro** | Entram só os documentos `Nfe` (modelo 55), com `direction = ENTRY`, `companyRole ≠ ISSUER` (não emitidos pela própria empresa) e `deleted = false` |
| **DOM-RN-04 Motivos de ficar de fora** | Toda nota do filtro que não vai para o arquivo aparece na prévia e no `_fora-da-exportacao.csv` com **um** motivo, o primeiro desta ordem: `CANCELADA` (status `CANCELED`); `EMISSAO_PROPRIA` (`companyRole = ISSUER`, P-DOM-09); `RESUMO_SEM_XML_COMPLETO` (nota só com resumo, sem itens); `SEM_XML` (`xml_purged_at` preenchido ou sem `xml_file_path`); `DIVERGENTE` (`reviewStatus = DIVERGENT` e a opção `includeDivergent` desligada, DOM-RN-09); `SEM_REGRA` (algum item sem regra, DOM-RN-06); `REGRA_INVALIDA` (algum item cuja regra não dá CFOP de entrada, DOM-RN-07); `SEM_IDDEST` (`header_destination_type` vazio ou fora de 1–3); `SEM_ACUMULADOR` (algum CFOP de entrada da nota sem acumulador, DOM-RN-12); `MULTIPLOS_CFOP` (nota com mais de um CFOP de entrada enquanto a P-DOM-03/04 não estiver decidida, DOM-RN-14) |
| **DOM-RN-05 Nota inteira ou nada** | Uma nota só vai para o arquivo com **todos** os itens resolvidos. Nunca sai nota parcial |

### 5.2 CFOP de entrada por item

| Regra | Descrição |
|---|---|
| **DOM-RN-06 Fonte do CFOP** | Para cada item: (1) a regra pelo `ProductRules.forItem(item)`: a do código **para o emitente da nota** e, na falta dela, a regra geral do código (RN-06 da spec de regras); (2) existindo a regra, `cfopEntrada = OperationCfops.forOperation(regra.correctCfop, nota.header.destinationType)` (RN-07 da spec de regras). **Sem regra:** o item fica sem CFOP e a nota sai com `SEM_REGRA` (recomendação da P-DOM-07, opção b) |
| **DOM-RN-07 Nunca CFOP de saída** | O CFOP resolvido precisa ter 4 dígitos e começar por **1, 2 ou 3**. Se a regra estiver cadastrada com CFOP de saída (5/6/7, aceito pela RN-07 da spec de regras) ou com formato inválido, o item **não** é convertido nem "corrigido": a nota sai com `REGRA_INVALIDA` e a prévia mostra o produto e o CFOP cadastrado. O gerador tem ainda uma **trava final**: nenhuma linha `1000` sai com CFOP fora de `[123]\d{3}`. Se sair, é erro de programação: a exportação falha com 500 e log |
| **DOM-RN-08 1º dígito pelo `idDest`** | `idDest` 1 → 1xxx; 2 → 2xxx; 3 → 3xxx. Ex.: regra 1556 com `idDest=1` → **1556**, com `idDest=2` → **2556**; regra 2124 com `idDest=2` → **2124**, com `idDest=1` → 1124. `idDest` ausente ou inválido → `SEM_IDDEST` (sem inferir pela UF: não há regra decidida para isso) |
| **DOM-RN-09 Regra vigente, não o XML retificado** | O CFOP vem da regra **no momento da exportação**. Não depende de a nota ter sido retificada nem do `effective_cfop`, nem de `last_rectification_checked_at`. O arquivo retificado **nunca** é lido nesta exportação |
| **DOM-RN-10 Memória do CFOP** | Para cada item, a memória guarda: item, código do produto, CFOP do fornecedor (`prod/CFOP` original), `idDest`, tipo da regra (`FORNECEDOR` ou `GERAL`), id da regra, CFOP cadastrado na regra, data da última alteração da regra e CFOP de entrada exportado. Vai no `_memoria-cfop.csv` (DOM-RN-20) |

### 5.3 Divergência, acumulador e montagem

| Regra | Descrição |
|---|---|
| **DOM-RN-11 Divergentes** | Nota com `reviewStatus = DIVERGENT` (marcada pelo Fiscal) fica de fora por padrão (`DIVERGENTE`). A prévia tem a opção "Incluir notas marcadas com divergência" (`includeDivergent`, padrão `false`). Nota `PENDING` (não conferida) e `REVIEWED` entram. Achado do motor de conferência que não virou marca **não** tira a nota (P-DOM-08) |
| **DOM-RN-12 Acumulador** | Para cada CFOP de entrada, o código do acumulador vem de `dominio_accumulator_mappings`: primeiro o da **empresa**, depois o do **escritório**. Não achou → `SEM_ACUMULADOR`. Código só com dígitos, de 1 a 10. A regra fica sujeita à P-DOM-02: se a homologação mostrar que o Domínio aceita acumulador vazio e aplica a própria relação, a chave `TAXIFY_DOMINIO_EXPORT_ACCUMULATOR_REQUIRED=false` faz o campo sair vazio sem tirar a nota |
| **DOM-RN-13 Valores: só do XML original** | Os valores do arquivo vêm do **XML original** da nota (`xml_file_path`, lido pelo parser existente): `vProd`, `vFrete`, `vSeg`, `vOutro`, `vDesc`, `vIPI`, `vST`, `vNF`, ICMS por item (base, alíquota, valor). O Taxify **não rateia nem recalcula** valor. Dinheiro em `BigDecimal`, 2 casas, como no XML; soma sem arredondamento intermediário |
| **DOM-RN-14 Nota com um CFOP de entrada** | Um `1000` por nota. Valor contábil (campo 13) = `vNF` do XML. Frete, seguro, despesas, valor dos produtos, IPI e ST vêm dos totais (`ICMSTot`) |
| **DOM-RN-15 Nota com mais de um CFOP de entrada** | **Depende das P-DOM-03 e P-DOM-04.** Recomendação: um `1000` por CFOP de entrada, com os valores **somados dos itens** do grupo e o valor contábil pela fórmula da P-DOM-04; conferência Σ valores contábeis dos grupos = `vNF`, e a diferença vira aviso `DIFERENCA_VALOR_CONTABIL` na memória. Até a decisão, essas notas ficam de fora com `MULTIPLOS_CFOP` |
| **DOM-RN-16 Impostos (`1020`)** | Por `1000`: uma linha de ICMS (base, alíquota, valor do grupo; isentas e outras vazias), uma de IPI quando `vIPI > 0` e uma de ST quando `vST > 0`. Os valores são os do documento. Os **códigos** dos impostos vêm da configuração (D-DOM-01). Se o ICMS do item tiver alíquotas diferentes dentro do mesmo CFOP, sai uma linha de ICMS por alíquota. CST, crédito e PIS/COFINS: P-DOM-06 |
| **DOM-RN-17 Campos fixos** | Emitente (campo 17) = `T` (terceiros). Chave (campo 54) = chave de 44 dígitos. CFOP do documento (campo 57) = CFOP do fornecedor do 1º item do grupo, se a D-DOM-01 confirmar o significado; senão, vazio. Data de emissão (campo 12) = `dhEmi` convertido para Recife. **Data da entrada** (campo 11) = data de emissão na fase 1 (P-DOM-05). Espécie (2) e situação (41) vêm da configuração |
| **DOM-RN-18 O XML não muda** | A exportação não grava, não altera e não gera XML. Nada muda em `fiscal_documents`, `fiscal_document_items`, regras, retificação ou trilha da nota |

### 5.4 Prévia, arquivo e limites

| Regra | Descrição |
|---|---|
| **DOM-RN-19 Prévia antes de exportar** | `POST /dominio-exports/preview` devolve, sem ler XML (só o banco): notas no filtro, notas exportáveis, notas fora por motivo, CFOPs que vão sair (CFOP, notas, itens, soma de `total_amount` dos itens, rotulada "valor dos produtos"), produtos sem regra ou com regra inválida (código, descrição, fornecedor, ocorrências; até 200 linhas) e avisos. O front **sempre** mostra a prévia antes do botão "Exportar". A exportação refaz a seleção no momento do clique (pode diferir da prévia se uma regra mudou no meio; os totais finais vão no `_leia-me.txt`) |
| **DOM-RN-20 Conteúdo do ZIP** | Arquivo `dominio-entradas-{cnpj}-{AAAAMMDD}-a-{AAAAMMDD}.zip` (nome montado no backend, `Content-Disposition`), com: (a) `dominio-entradas-{cnpj}-{AAAAMMDD}-a-{AAAAMMDD}.txt`, o arquivo para o Domínio; (b) `_memoria-cfop.csv`, uma linha por item exportado (DOM-RN-10) mais número, série, chave, emissão e acumulador; (c) `_fora-da-exportacao.csv`, uma linha por nota fora (número, série, emissão, chave, motivo e, para `SEM_REGRA`/`REGRA_INVALIDA`, os códigos de produto); (d) `_leia-me.txt`, com empresa, período, filtros aplicados em texto, data e hora em Recife, totais e o aviso "Importe pelo Domínio em Utilitários > Importação > Importação Padrão > Leiaute Domínio Sistemas com Separador. Não importe o XML destas notas junto, para não duplicar." Os CSVs vão em UTF-8 com BOM, separador `;`, datas `dd/MM/aaaa` e valores com vírgula |
| **DOM-RN-21 Codificação e texto do TXT** | Codificação por `TAXIFY_DOMINIO_EXPORT_CHARSET` (padrão `windows-1252`, a confirmar na D-DOM-01). Quebra de linha `CRLF`. Nos campos de texto, o gerador troca `|`, `CR` e `LF` por espaço e corta no tamanho máximo do leiaute; o caractere que não existe no charset vira `?` e conta no aviso `TEXTO_AJUSTADO`. Decimal com vírgula e sem separador de milhar; "Numérico" só com dígitos |
| **DOM-RN-22 Limite** | No máximo `TAXIFY_DOMINIO_EXPORT_MAX_DOCUMENTS` (padrão **5.000**) notas no filtro. Acima disso: 422 `error.dominioExport.too.many` com `total` e `limit`. Filtro vazio: 422 `error.dominioExport.empty`. Notas no filtro, mas nenhuma exportável: 422 `error.dominioExport.nothing.exportable` com `total` e `excludedByReason` |
| **DOM-RN-23 Concorrência** | Até `TAXIFY_DOMINIO_EXPORT_MAX_CONCURRENT` (padrão **2**) exportações por instância (semáforo local, sem estado compartilhado; com duas instâncias, o teto real é 4). A terceira recebe 429 `error.export.busy` (code já existente). A prévia não usa o semáforo, porque só lê o banco |
| **DOM-RN-24 Leitura dos XMLs** | Os XMLs originais são lidos em lotes de até 16 em paralelo (o mesmo padrão medido na exportação de XML: 1.709 XMLs em 9,8 s). O ZIP é montado em arquivo temporário, que é **apagado** no fim, no erro e no cancelamento, e depois enviado em fluxo. Nada vai para o S3. XML ilegível na hora → a nota vai para o `_fora-da-exportacao.csv` com `XML_ILEGIVEL` e a exportação segue |
| **DOM-RN-25 Histórico** | Toda exportação concluída grava uma linha em `dominio_exports`: quem, quando, empresa, período, nomes dos filtros ativos, contagens por motivo, notas e itens exportados e SHA-256 do TXT. **Não grava** o arquivo nem chave ou CNPJ de fornecedor. Serve para a auditoria do paralelo ("o que foi enviado ao Domínio em tal dia") |
| **DOM-RN-26 Isolamento** | `CompanyValidation#checkExist` antes de tudo: outro escritório ou empresa fora da carteira = 404. As regras e os acumuladores lidos são só os da empresa e do escritório dela. Um mapeamento de acumulador de outro escritório nunca é visível (404) |
| **DOM-RN-27 Sem dado sensível em log e sem serviço externo** | Log só com ids, contagens e tempos (seção 10). O arquivo vai só para o usuário que pediu; nada sai para serviço externo |

### 5.5 Acumuladores (tabela de apoio)

| Regra | Descrição |
|---|---|
| **DOM-RN-28 Escopo** | Mapeamento `CFOP de entrada → código do acumulador`, no **escritório** (vale para todas as empresas) ou na **empresa** (prevalece). Um por CFOP e escopo |
| **DOM-RN-29 Validação** | CFOP com 4 dígitos começando por 1, 2 ou 3 (400 `error.dominioExport.accumulator.cfop.invalid`). Acumulador só com dígitos, de 1 a 10 (400 `error.dominioExport.accumulator.invalid`). Duplicado no mesmo escopo → 409 `error.dominioExport.accumulator.duplicate` (unicidade no banco; duas instâncias gravando ao mesmo tempo → uma recebe 409) |
| **DOM-RN-30 Quem edita** | Escopo escritório: só ADMIN. Escopo empresa: ADMIN ou FISCAL com `FISCAL_RULES_MANAGE` e a empresa na carteira. Exclusão lógica com auditoria (`AbstractAuditingEntity`) |

## 6. Contrato da API
Todas as rotas ficam sob `/api/v1/dominio-exports`. Com a chave desligada, todas respondem 404 `error.dominioExport.disabled`. Erros no formato único `{timestamp, status, code, message, details}`, com campos extras no topo.

### 6.1 `GET /dominio-exports/settings`
- **Acesso:** `INVOICES_VIEW`.
- **Resposta 200:** `{ "enabled": true, "maxDocuments": 5000, "accumulatorRequired": true }`.
- Com a chave desligada, responde `200 { "enabled": false }`. É a única rota que não dá 404, para o front esconder o botão sem tratar erro.

### 6.2 `POST /dominio-exports/preview`
- **Acesso:** `INVOICES_VIEW`, `@ReadOnlyOperation`.
- **Corpo:** `XmlSearchFilterDTO` + `includeDivergent` (boolean, padrão `false`). `direction`, `documentTypes` e `pagination` são ignorados (DOM-RN-02).

Resposta 200:
```json
{
  "companyId": "c1a2...",
  "periodStart": "2026-11-01",
  "periodEnd": "2026-11-30",
  "notesInFilter": 120,
  "exportableNotes": 104,
  "exportableItems": 391,
  "excludedByReason": [
    { "reason": "SEM_REGRA", "notes": 9 },
    { "reason": "CANCELADA", "notes": 2 },
    { "reason": "DIVERGENTE", "notes": 3 },
    { "reason": "SEM_ACUMULADOR", "notes": 2 }
  ],
  "cfops": [
    { "cfop": "1556", "notes": 40, "items": 88, "productsAmount": "15320.50", "accumulatorCode": "12", "accumulatorScope": "FIRM" },
    { "cfop": "2124", "notes": 6, "items": 6, "productsAmount": "48000.00", "accumulatorCode": null, "accumulatorScope": null }
  ],
  "productsWithoutRule": [
    { "productCode": "P-0099", "description": "PARAFUSO 8MM", "supplierDocument": "11444777000161", "supplierCfop": "6102", "occurrences": 4 }
  ],
  "productsWithInvalidRule": [
    { "productCode": "P-0100", "ruleId": "r-77...", "ruleCfop": "5102", "occurrences": 1 }
  ],
  "warnings": [ { "code": "MULTIPLOS_CFOP_PENDENTE", "notes": 1 } ],
  "limit": 5000
}
```
- **Ordenação:**
  - `excludedByReason` na ordem da DOM-RN-04;
  - `cfops` por CFOP crescente;
  - `productsWithoutRule` por ocorrências (decrescente) e depois por código, até 200 linhas, com `productsWithoutRuleTotal` à parte.
- `productsAmount` é string decimal com 2 casas.
- `supplierDocument` vai na resposta porque o usuário já vê esse dado na lista; **nunca em log**.

### 6.3 `POST /dominio-exports`
- **Acesso:** `INVOICES_VIEW`, `@ReadOnlyOperation` (grava o histórico, que é técnico, como no log de exportação).
- **Corpo:** o mesmo da prévia.
- **Resposta 200:** `application/zip` (DOM-RN-20), com os cabeçalhos `X-Export-Id`, `X-Export-Notes`, `X-Export-Items` e `X-Export-Excluded`.

### 6.4 `GET /dominio-exports?companyId=&page=&size=`
- **Acesso:** `INVOICES_VIEW`.
- **Resposta:** histórico paginado (padrão 20, máximo 100), mais recente primeiro.
- **Campos:** `id`, `createdDate`, `userName`, `periodStart`, `periodEnd`, `exportedNotes`, `exportedItems`, `excludedNotes`, `fileSha256`.

### 6.5 Acumuladores
| Método e rota | Acesso | Descrição |
|---|---|---|
| `GET /dominio-exports/accumulators?companyId=` | `FISCAL_RULES_VIEW` | Sem `companyId`: os do escritório. Com `companyId`: os da empresa **e** os do escritório, cada um com `scope` (`FIRM`/`COMPANY`) e `effective` (o que vale). Ordenação por CFOP crescente, sem paginação (no máximo algumas centenas) |
| `POST /dominio-exports/accumulators` | DOM-RN-30 | `{ "companyId": null, "entryCfop": "1556", "accumulatorCode": "12" }` → 201 com o registro |
| `PUT /dominio-exports/accumulators/{id}` | DOM-RN-30 | Troca `accumulatorCode` |
| `DELETE /dominio-exports/accumulators/{id}` | DOM-RN-30 | 204 |

### 6.6 Codes novos (pt)

| Code | Status | Extras | Mensagem |
|---|---|---|---|
| `error.dominioExport.disabled` | 404 | | Exportação para o Domínio não disponível. |
| `error.dominioExport.filter.invalid` | 400 | `invalidField` | Filtro inválido para a exportação ao Domínio. Informe um período de até 31 dias. |
| `error.dominioExport.empty` | 422 | | Nenhuma nota de entrada com estes filtros. |
| `error.dominioExport.too.many` | 422 | `total`, `limit` | São {total} notas; o limite é {limit} por arquivo. Reduza o período ou use mais filtros. |
| `error.dominioExport.nothing.exportable` | 422 | `total`, `excludedByReason` | Nenhuma das {total} notas pode ser exportada. Veja os motivos na prévia. |
| `error.dominioExport.accumulator.cfop.invalid` | 400 | `invalidField` | Informe um CFOP de entrada com 4 dígitos, começando por 1, 2 ou 3. |
| `error.dominioExport.accumulator.invalid` | 400 | `invalidField` | O código do acumulador deve ter só números (até 10). |
| `error.dominioExport.accumulator.duplicate` | 409 | | Já existe acumulador para este CFOP neste escopo. |
| `error.dominioExport.layout.notConfigured` | 503 | | Exportação para o Domínio ainda não configurada. Fale com o administrador. |
| `error.export.busy` (existente) | 429 | | (texto atual) |
| `error.Company.not.found` (existente) | 404 | | (texto atual) |

Textos dos motivos na tela:

| Motivo | Texto |
|---|---|
| `CANCELADA` | Nota cancelada |
| `EMISSAO_PROPRIA` | Emitida pela própria empresa |
| `RESUMO_SEM_XML_COMPLETO` | Só o resumo, aguardando XML completo |
| `SEM_XML` | XML não está mais no Taxify |
| `XML_ILEGIVEL` | XML ilegível |
| `DIVERGENTE` | Marcada com divergência |
| `SEM_REGRA` | Produto sem regra de CFOP |
| `REGRA_INVALIDA` | Regra com CFOP que não é de entrada |
| `SEM_IDDEST` | Nota sem destino da operação (idDest) |
| `SEM_ACUMULADOR` | CFOP sem acumulador do Domínio |
| `MULTIPLOS_CFOP` | Nota com mais de um CFOP de entrada (aguardando definição) |

## 7. Modelo de dados e configuração
Migrations implementadas com os números **V91_84** (`dominio_accumulator_mappings`) e **V91_85** (`dominio_exports`), acima da V91_83 (efisco-diagnostico-fronteira) e da V91_81 (captura-saidas-pe), que estão em outras branches; sobre a master `f6ec7fe` o último era V91_80. Onde o texto abaixo diz V91_70/71, leia V91_84/85. A tabela de acumuladores tem ainda a coluna `deleted_marker varchar(36) not null default ''` (vazia enquanto vale; recebe o id na exclusão lógica). O Asaas precisa ser renumerado antes do merge, conforme a fila.

**Desvios da implementação (07/12/2026):** (1) a prévia também responde 422 `too.many` acima do limite (ela já calcula tudo); (2) sem `MULTIPLOS_CFOP` nem o aviso `MULTIPLOS_CFOP_PENDENTE` (decisão P-DOM-03); o aviso novo `NOTA_DIVIDIDA_EM_CFOPS` conta as notas que saem em mais de um `1000`; (3) o registro `0020` (P-DOM-11) não foi implementado; (4) sem ICMS no grupo (Simples, isento), não sai linha `1020` de ICMS; (5) código de acumulador de escritório sem permissão responde 403 `error.dominioExport.accumulator.firm.admin.only`; mapeamento inexistente ou de outro escritório, 404 `error.dominioExport.accumulator.not.found`; (6) o ZIP traz também `_memoria-valor-contabil.csv` (P-DOM-04); (7) o semáforo é liberado quando o ZIP temporário está pronto, não depois do envio ao navegador. Revisão (07/12): (a) migrations renumeradas para V91_84/85 por colisão com outras branches; (b) o histórico grava com `saveAndFlush` numa transação própria e uma falha dele não derruba a exportação; (c) o filtro `divergencia` conta as notas antes de carregá-las e responde 422 `too.many` acima do limite; (d) a leitura de cada XML tem timeout (`taxify.dominio-export.read-timeout-seconds`, padrão 60 s; estourou, a nota sai como `XML_ILEGIVEL`); (e) novo aviso da prévia `SOMA_DIFERENTE_VNF` (nota dividida cuja soma dos itens gravados difere do vNF; usa só o banco, então pode marcar nota com frete/IPI, e a soma exata fica na memória de cálculo); (f) a alíquota do `1020` segue com 2 casas como no XML (DOM-RN-13), até a homologação D-DOM-01 dizer o contrário.

**`dominio_accumulator_mappings`** (V91_84)

| Coluna | Tipo | Observação |
|---|---|---|
| `id` | varchar(36) PK | UUID |
| `accounting_firm_id` | varchar(36) NOT NULL | FK |
| `company_id` | varchar(36) NULL | NULL = escopo do escritório |
| `scope_key` | varchar(36) NOT NULL | `company_id` ou o literal `FIRM` (o MySQL não impede duplicidade com NULL no UNIQUE) |
| `entry_cfop` | char(4) NOT NULL | |
| `accumulator_code` | varchar(10) NOT NULL | |
| `deleted` | bit NOT NULL default 0 | |
| colunas de auditoria | | `created_by`, `created_date`, `last_modified_by`, `last_modified_date` |

- **Índice único:** `(accounting_firm_id, scope_key, entry_cfop, deleted_marker)`. Na exclusão lógica, `deleted_marker` recebe o id, para permitir recriar.
- **Índice:** `(accounting_firm_id, company_id)`.
- Tabela pequena: até dezenas de linhas por empresa.

**`dominio_exports`** (V91_85)
- **Colunas:** `id`, `accounting_firm_id`, `company_id`, `user_id`, `created_date`, `period_start`, `period_end`, `active_filters` (varchar(500), só os **nomes** dos filtros ativos), `exported_notes`, `exported_items`, `excluded_notes`, `excluded_by_reason` (JSON com contagens), `include_divergent`, `file_sha256` (char(64)).
- **Índice:** `(company_id, created_date)`.
- Crescimento baixo: dezenas de linhas por empresa por ano.

**Tabelas grandes:** nenhuma coluna nova em `fiscal_documents` ou `fiscal_document_items`.
- A seleção usa os índices existentes: `idx_fd_company_type_direction_issue`, e `idx_fdi_document_effective_cfop` (com `document_id` na frente) para os itens.
- Os itens são lidos em lotes de 500 notas (`document_id IN (...)`), por projeção, sem carregar entidade nem coleção (sem N+1).
- As regras da empresa são carregadas **uma vez** (`ProductRules`).

**Configuração do leiaute** (`application.yaml`, prefixo `taxify.dominio-export.layout`, sobrescrevível por variável). Valores iniciais **vazios** até a D-DOM-01:
- `species-code-nfe`;
- `situation-code-regular`;
- `tax-code-icms`, `tax-code-ipi` e `tax-code-icms-st`;
- `line-leading-pipe` (`true`/`false`);
- `fill-document-cfop-field-57` (`true`/`false`).

Com campo obrigatório vazio, a exportação responde 503 `error.dominioExport.layout.notConfigured` (tabela 6.6) e a prévia funciona.

## 8. Variáveis de ambiente

| Variável | Padrão | Quem liga |
|---|---|---|
| `TAXIFY_DOMINIO_EXPORT_ENABLED` | `false` | Tony, depois da D-DOM-01 e da P-DOM-02 a 04 |
| `TAXIFY_DOMINIO_EXPORT_MAX_DOCUMENTS` | `5000` | Devops, se o Tony pedir |
| `TAXIFY_DOMINIO_EXPORT_MAX_CONCURRENT` | `2` | Devops |
| `TAXIFY_DOMINIO_EXPORT_CHARSET` | `windows-1252` | Ajuste da D-DOM-01 |
| `TAXIFY_DOMINIO_EXPORT_ACCUMULATOR_REQUIRED` | `true` | Ajuste da P-DOM-02 |
| `TAXIFY_DOMINIO_EXPORT_LAYOUT_*` | vazios | Ajuste da D-DOM-01 (seção 7) |

## 9. Ponto de decisão: "Baixar XML" e o ZIP voltam ao original? (P-DOM-01)

**Como está hoje (confirmado no código):**
- **"Baixar XML" individual** (lista e detalhe da nota): já entrega o **original**.
  - O front chama `GET /integrations/xmls/{id}/xml` sem `retificado` (`taxify-front/src/app/core/services/fiscal-xml.service.ts`, `downloadXml` e `getXml`).
  - O backend usa `retificado=false` como padrão (`rest/FiscalXmlResource.java#baixarXml` e `FiscalXmlQueryService#findXml`).
- **ZIP** ("Exportar ZIP", `POST /integrations/xmls/exportar/zip`, e a rota nova da spec de 02/12): entrega o **retificado** quando existe. Base: RN-13 da spec de retificação, EXZ-RN-06 e `FiscalXmlIntegrationService`, perto da linha 1110.
- Portanto, um XML retificado só chega ao Domínio pelo ZIP. O XML da NF-e 508 deve ter vindo por ele. **A confirmar com o Tony.**

**Recomendação: sim, original por padrão em toda saída de arquivo XML.**
- O XML retificado fica **só para consulta**, por opção explícita no ZIP: caixa "Usar o XML retificado (só para consulta; não importar no Domínio)".
- O nome da entrada no ZIP ganha `-retificado`, e o `_filtros.txt` registra a escolha.
- **Por quê:**
  1. A própria Domínio rejeita XML alterado (4643).
  2. O retificado tem a assinatura inválida, e o próprio comentário que o Taxify grava nele já avisa isso.
  3. Com a exportação para o Domínio, o "tudo com o novo" passa a valer **dentro do Taxify** (telas, filtros, conferência e apuração continuam com o CFOP efetivo). A saída para outro sistema passa a ser o TXT, que leva o CFOP certo no campo certo.
- **Impacto se o Tony mantiver o retificado:** o ZIP continua sendo uma armadilha para quem importa no Domínio. Nesse caso, a recomendação mínima é um aviso no botão.
- **Não bloqueia esta feature.** É a entrega 0 (B-DOM-00 e F-DOM-04): pequena, independente, e pode subir antes.

## 10. Logs
Nunca registrar CNPJ, chave, número da nota, nome de participante, código de produto, valor ou caminho de arquivo.

| Evento | Campos |
|---|---|
| `dominio.export.preview` | `firmId`, `companyId`, `userId`, `notesInFilter`, `exportable`, contagem por motivo, `ms` |
| `dominio.export.done` | `exportId`, `firmId`, `companyId`, `userId`, `notes`, `items`, `excluded`, `bytes`, `ms` |
| `dominio.export.failed` | `firmId`, `companyId`, classe da exceção, `ms` (sem a mensagem crua de I/O com caminho) |
| `dominio.export.cfopGuard` (ERROR) | `exportId`, `documentId`, `itemNumber` (DOM-RN-07) |
| `dominio.accumulator.changed` | `firmId`, `companyId` ou `FIRM`, `mappingId`, ação |

## 11. Tela (front)
- **Lista de NF-e** (`features/invoices/invoice-xml-list`):
  - botão de página **"Exportar para o Domínio"** (`variant: outlined`, `severity: secondary`, ação de leitura);
  - visível quando `settings.enabled` e o usuário tem `INVOICES_VIEW`;
  - **escondido** quando `?tipo=NFCE`.
- **Botão desabilitado com tooltip:**
  - sem empresa: "Escolha a empresa para exportar.";
  - sem busca: "Busque antes de exportar.";
  - período maior que 31 dias ou vazio: "Escolha um período de até 31 dias.";
  - exportando: "Exportando...".
- **Clique → diálogo "Exportar entradas para o Domínio":**
  1. cabeçalho com empresa, período e o aviso "Só notas de entrada (NF-e). O CFOP de cada item vem das regras do Taxify.";
  2. cartões com "No filtro", "Vão para o arquivo" e "Ficam de fora";
  3. tabela "CFOPs que vão sair" (CFOP, notas, itens, valor dos produtos, acumulador), com "Sem acumulador" em vermelho e um link para os acumuladores;
  4. tabela "Ficam de fora" (motivo e notas);
  5. lista "Produtos sem regra", com link para criar a regra (tela de regras com código e fornecedor preenchidos), e "Regras com CFOP de saída";
  6. caixa "Incluir notas marcadas com divergência", que refaz a prévia;
  7. botões "Cancelar" e "Exportar" (desabilitado com 0 exportáveis).
- **Depois do download:** toast "{n} nota(s) exportada(s) para o Domínio. {m} ficaram de fora: veja _fora-da-exportacao.csv no ZIP."
- **Erros:** os codes da 6.6 em toast. O download é em blob, então o JSON de erro se lê com `withJsonErrorBody`.
- **Acumuladores:** nova seção em *Regras fiscais*, aba "Acumuladores do Domínio": tabela CFOP/acumulador/escopo, com seletor "Escritório" ou empresa, e incluir, editar e excluir conforme a DOM-RN-30. Somente leitura para quem não pode editar e no escritório bloqueado.
- **Histórico:** fica na fase 2 (a rota 6.4 já existe para o QA).

## 12. Critérios de aceite

| CA | Dado / Quando / Então | RN |
|---|---|---|
| CA-DOM-01 | Dada a chave desligada, quando o front carrega, então o botão não aparece, e `POST /dominio-exports` responde 404 `error.dominioExport.disabled` | 3, 6.1 |
| CA-DOM-02 | Dada uma entrada interestadual (`idDest=2`) com item de CFOP 6124 do fornecedor e regra 2124, quando exporta, então o `1000` sai com CFOP **2124** e a memória mostra regra, CFOP cadastrado 2124 e `idDest` 2 | 6, 8, 10 |
| CA-DOM-03 | Dada uma regra 1556 e uma nota interna com CFOP 5102 do fornecedor, quando exporta, então sai **1556**; com nota interestadual (6102), sai **2556** | 6, 8 |
| CA-DOM-04 | Dada qualquer combinação de regra e nota, quando exporta, então nenhum `1000` tem CFOP começando por 5, 6 ou 7 | 7 |
| CA-DOM-05 | Dada uma regra cadastrada com CFOP 5102, quando a prévia roda, então a nota fica com `REGRA_INVALIDA` e o produto aparece em `productsWithInvalidRule` | 7 |
| CA-DOM-06 | Dado um item sem regra, quando exporta, então a nota inteira fica de fora com `SEM_REGRA`, e nenhum item dela vai para o TXT | 5, 6 |
| CA-DOM-07 | Dadas uma nota cancelada, uma emitida pela própria empresa e uma NFC-e no período, quando exporta, então a cancelada e a própria aparecem no `_fora-da-exportacao.csv` com o motivo, e a NFC-e não aparece em lugar nenhum | 3, 4 |
| CA-DOM-08 | Dada uma nota `DIVERGENT`, quando exporta sem `includeDivergent`, então fica de fora com `DIVERGENTE`; com `includeDivergent=true`, entra | 11 |
| CA-DOM-09 | Dada uma nota retificada com regra alterada depois da retificação, quando exporta, então o CFOP é o da regra atual, e o XML retificado e o original continuam iguais (hash) | 9, 18 |
| CA-DOM-10 | Dado o CFOP 1556 com acumulador 12 no escritório e 15 na empresa, quando exporta, então sai **15**; sem nenhum dos dois, a nota fica com `SEM_ACUMULADOR` | 12, 28 |
| CA-DOM-11 | Dada uma nota com um só CFOP de entrada, quando exporta, então o valor contábil é o `vNF` do XML original | 13, 14 |
| CA-DOM-12 | Dada uma nota com dois CFOPs de entrada e a P-DOM-03/04 sem decisão, quando exporta, então fica de fora com `MULTIPLOS_CFOP` | 15 |
| CA-DOM-13 | Dado um filtro com 5.001 notas, quando exporta, então 422 `error.dominioExport.too.many` com `total=5001` e `limit=5000` | 22 |
| CA-DOM-14 | Dadas duas exportações em curso na instância, quando chega a terceira, então 429 `error.export.busy` | 23 |
| CA-DOM-15 | Dado um FISCAL sem a empresa na carteira, ou um usuário de outro escritório, quando chama a prévia, a exportação ou os acumuladores da empresa, então 404 | 26 |
| CA-DOM-16 | Dado o escritório bloqueado, quando exporta, então recebe o ZIP; quando tenta gravar um acumulador, então recebe a recusa de somente leitura | 3 |
| CA-DOM-17 | Dada uma exportação concluída, então há uma linha em `dominio_exports` com as contagens e o SHA-256 igual ao do TXT entregue, e o log não contém CNPJ, chave nem valor | 25, 27 |
| CA-DOM-18 | Dado um campo de texto com `|` ou quebra de linha, quando o TXT é gerado, então o caractere vira espaço e nenhuma linha tem número de campos diferente do esperado | 21 |
| CA-DOM-19 | Dada a configuração do leiaute vazia, quando exporta, então 503 `error.dominioExport.layout.notConfigured`, e a prévia funciona | 7 (seção) |
| CA-DOM-20 | **Homologação:** dado o TXT gerado para a empresa de teste, quando o Fiscal importa no Domínio, então cada nota é lançada com o CFOP do arquivo (sem conversão), o acumulador do arquivo e os valores iguais aos do XML | D-DOM-01 |
| CA-DOM-21 | (Entrega 0, se a P-DOM-01 for aprovada) Dada uma NF-e retificada, quando exporta o ZIP sem marcar a opção, então sai o XML original; marcando, sai o retificado com `-retificado` no nome | 9 |

## 13. Casos de teste
Dados fictícios:
- empresa destinatária E: CNPJ 11.222.333/0001-81, em PE;
- fornecedor F1: CNPJ 11.444.777/0001-61, no RN;
- fornecedor F2: CNPJ 12.345.678/0001-95, em PE;
- e-mails `@exemplo.test`.

| CT | Cenário | Esperado | CA |
|---|---|---|---|
| CT-DOM-01 | Nota 9001 de F1, `idDest=2`, 1 item `KIT-01` CFOP 6124, `vProd` 1.000,00, `vIPI` 50,00, `vNF` 1.050,00. Regra geral `KIT-01` = 2124. Acumulador 2124 → 30 | `1000` com CFOP 2124, acumulador 30, valor contábil 1.050,00 e IPI 50,00. Memória: `GERAL`, cadastrado 2124, `idDest` 2, exportado 2124 | 02, 11 |
| CT-DOM-02 | Mesma regra, nota 9002 de F2, `idDest=1`, CFOP 5124 | Exporta 1124 | 02 |
| CT-DOM-03 | Nota 9003 de F2, `idDest=1`, item `LUVA-01` CFOP 5102, `vNF` 200,00. Regra de F2 para `LUVA-01` = 1556; regra geral `LUVA-01` = 1102 | Vale a do fornecedor: **1556**. Memória `FORNECEDOR` | 03 |
| CT-DOM-04 | Nota 9004 de F1, `idDest=2`, `LUVA-01` CFOP 6102 (sem regra de F1; geral 1102) | 2102 (regra geral). Se a regra geral fosse 1556 → 2556 | 03 |
| CT-DOM-05 | Regra `CABO-01` cadastrada como 5102; nota 9005 com o item | `REGRA_INVALIDA`; `productsWithInvalidRule` com `ruleCfop` 5102; nada no TXT | 05 |
| CT-DOM-06 | Nota 9006 com 2 itens: `KIT-01` (com regra) e `PARAF-8` (sem regra) | Nota inteira `SEM_REGRA`; `productsWithoutRule` com `PARAF-8`, `supplierCfop` 6102, ocorrências 1 | 06 |
| CT-DOM-07 | Nota 9007 cancelada; nota 9008 emitida por E (`companyRole=ISSUER`, entrada própria); NFC-e 9009 | 9007 `CANCELADA`, 9008 `EMISSAO_PROPRIA`, 9009 ausente | 07 |
| CT-DOM-08 | Nota 9010 `DIVERGENT`, prévia com e sem `includeDivergent` | Sem: fora `DIVERGENTE`. Com: exportável | 08 |
| CT-DOM-09 | Nota 9011 retificada em 01/12 com regra 1102. Em 05/12 a regra vira 1556. Exporta em 07/12 sem rodar a retificação | Sai 1556. O hash do original e do retificado não muda | 09 |
| CT-DOM-10 | CFOP 1556: acumulador 12 (escritório) e 15 (empresa E); empresa G do mesmo escritório sem mapeamento | E → 15; G → 12. Apagando os dois → `SEM_ACUMULADOR` | 10 |
| CT-DOM-11 | Nota 9012 com 2 itens: `KIT-01` (→2124, `vProd` 1.000,00, `vIPI` 50,00) e `LUVA-01` (→2556, `vProd` 500,00); `vNF` 1.550,00 | Antes da P-DOM-03/04: fora `MULTIPLOS_CFOP`. Depois, com a recomendação: dois `1000` (2124 com 1.050,00 e 2556 com 500,00); Σ = 1.550,00 = `vNF`, sem aviso | 12 |
| CT-DOM-12 | Variação do CT-11 com `vFrete` 30,00 no item `LUVA-01` (`vNF` 1.580,00) | Pela fórmula recomendada: 2556 com 530,00; Σ 1.580,00 | 12 |
| CT-DOM-13 | **Virada de mês e fuso:** nota com `dhEmi` 2026-11-30T23:30-03:00 e outra com 2026-12-01T00:10-03:00; período 01/11 a 30/11 | Só a primeira entra; data de emissão 30/11/2026 | 01 |
| CT-DOM-14 | Período 01/11 a 15/12 (45 dias) | 400 `filter.invalid`, `invalidField=dataEmissaoFim` | 01 |
| CT-DOM-15 | 5.001 notas geradas no filtro; depois 0 notas | 422 `too.many` (total 5001, limit 5000); 422 `empty` | 13 |
| CT-DOM-16 | 3 exportações simultâneas na mesma instância (limite 2) | A 3ª recebe 429; depois que uma termina, uma nova passa | 14 |
| CT-DOM-17 | Usuário do escritório B pede a prévia da empresa E (escritório A); FISCAL de A sem E na carteira | 404 nos dois; nenhum log com dado de E | 15 |
| CT-DOM-18 | Escritório A bloqueado | Exporta 200; `POST accumulators` recusado | 16 |
| CT-DOM-19 | Duas instâncias criam ao mesmo tempo o acumulador 1556/FIRM | Uma 201, outra 409 | 10 |
| CT-DOM-20 | Razão social `ALFA|BETA COMERCIO` com quebra de linha no endereço | Sai `ALFA BETA COMERCIO`; contagem de campos por linha constante | 18 |
| CT-DOM-21 | XML de uma nota expurgado (`xml_purged_at`) e XML de outra ilegível no storage | `SEM_XML` (já na prévia) e `XML_ILEGIVEL` (só no CSV do ZIP); o resto exporta | 07 |
| CT-DOM-22 | Teste de propriedade: todas as regras com CFOP 1xxx a 3xxx × `idDest` 1 a 3 | Resultado sempre `[123]\d{3}`, com o 1º dígito = `idDest` | 04 |
| CT-DOM-23 | Exportação completa | `dominio_exports.file_sha256` = SHA-256 do TXT do ZIP; logs sem CNPJ, chave, número nem valor (grep no log do teste) | 17 |

## 14. Tarefas por agente
O backend vem primeiro para o contrato. O front pode começar pela 6.1 e 6.2 com mock, porque o contrato está fechado.

| Tarefa | Descrição | Esforço | Depende |
|---|---|---|---|
| **B-DOM-00** (entrega 0, se P-DOM-01 = sim) | ZIP de XML (`/exportar/zip` e a rota nova do EXZ) entrega o original por padrão; parâmetro `rectified=true` opcional; entrada com `-retificado` e registro no `_filtros.txt`. Atualizar a RN-13 da spec de retificação e a EXZ-RN-06 | P | P-DOM-01 |
| B-DOM-01 | Propriedades `taxify.dominio-export.*`, chave, `GET /settings`, 404 `disabled` nas outras rotas, codes e mensagens pt/en | P | — |
| B-DOM-02 | V91_84 e V91_85; entidade, repositório e serviço dos acumuladores com escopo, validação, unicidade, isolamento e somente leitura do bloqueado; rotas 6.5 | M | B-DOM-01 |
| B-DOM-03 | `EntryCfopResolver` puro (regra → CFOP de entrada + memória; motivos `SEM_REGRA`, `REGRA_INVALIDA`, `SEM_IDDEST`), sobre `ProductRules` e `OperationCfops`, sem tocar no `EffectiveCfops`. Testes de unidade, incluindo o de propriedade CT-22 | P | — |
| B-DOM-04 | Seleção pelo predicado da lista (forçando ENTRY/NFE), projeção em lotes de 500, motivos na ordem da DOM-RN-04, prévia 6.2 | M | B-DOM-02, 03 |
| B-DOM-05 | Gerador do TXT (`0000`, `1000`, `1020`; `0020` atrás de propriedade, P-DOM-11) a partir do XML original pelo parser existente; charset, sanitização, trava de CFOP; códigos da configuração. **Merge só depois da D-DOM-01** | M | B-DOM-04, D-DOM-01, P-DOM-02/03/04/06 |
| B-DOM-06 | `POST /dominio-exports`: semáforo, leitura em paralelo (16), ZIP em temporário apagado sempre, CSVs, `_leia-me.txt`, cabeçalhos, histórico e rota 6.4. Logs da seção 10 | M | B-DOM-05 |
| F-DOM-01 | Modelos e serviço (`dominio-export.service.ts`): settings, prévia, exportação em blob com nome do `Content-Disposition`, acumuladores | P | contrato |
| F-DOM-02 | Botão na lista de NF-e e diálogo de prévia (seção 11), com o filtro aplicado e o link para criar a regra | M | F-DOM-01 |
| F-DOM-03 | Aba "Acumuladores do Domínio" em Regras fiscais | M | F-DOM-01 |
| F-DOM-04 (entrega 0) | Caixa "Usar o XML retificado (só para consulta)" no Exportar XML/ZIP | P | B-DOM-00 |
| Q-DOM-01 | API: CT-DOM-01 a 23 por HTTP real | M | B-DOM-06 |
| Q-DOM-02 | Front: estados do botão, diálogo, erros e toasts | P | F-DOM-02/03 |
| Q-DOM-03 | **Homologação com o Fiscal** (D-DOM-01): TXT da empresa de teste importado no Domínio; checklist da seção 15 preenchido e anexado à spec | M | B-DOM-06 em ambiente de teste |
| Q-DOM-04 | Paralelo: 1 mês, de 3 a 5 empresas da CS Hub. Exportação × lançamento manual, comparando CFOP, acumulador e valor por nota | M | ligar em produção para a CS Hub |

## 15. Pré-requisitos de go-live, riscos e fora do escopo

### 15.1 Pré-requisitos
**D-DOM-01 Homologação no Domínio** (Fiscal + QA, numa empresa de teste do Domínio usado pela CS Hub). Importar um TXT com 3 notas fictícias e responder:
1. O CFOP do campo 6 do `1000` foi lançado **sem conversão**?
2. Para que serve o campo 57?
3. O acumulador é obrigatório? Vazio usa a relação da configuração?
4. O fornecedor não cadastrado é criado sozinho, rejeitado ou exige o `0020`?
5. Quais são os códigos de espécie (NF-e), situação regular e imposto (ICMS, IPI, ST)?
6. A linha começa com `|`?
7. Qual é o charset (testar com acento)?
8. Uma nota com dois `1000` (um por CFOP) é aceita?
9. A nota já lançada é recusada ou duplicada?
10. O resultado é igual no Domínio Local e no Web?

**D-DOM-02 Documentação oficial:**
- baixar os exemplos oficiais (`arquivos_exemplos.zip`, na página 672);
- obter o **Manual da Importação Padrão**, que fica na pasta de instalação do Domínio, conforme a própria Domínio;
- anexar à spec, registrando a data da consulta.

**D-DOM-03:** aprovação do Tony para ligar a chave na EC2, primeiro só para o paralelo da CS Hub.

### 15.2 Riscos
| Risco | Mitigação |
|---|---|
| O TXT também converte CFOP ou exige cadastro que o Taxify não tem | D-DOM-01 antes do merge do gerador; alternativa B (SPED) registrada |
| Acumulador errado lança a nota no livro errado | Tabela conferida pelo Fiscal; prévia mostra o acumulador por CFOP; paralelo |
| Importar o TXT **e** o XML da mesma nota duplica o lançamento | Aviso no `_leia-me.txt`; resposta 9 da D-DOM-01; marca de "exportada" na fase 2 |
| Regra desatualizada gera CFOP errado em lote | Memória por item; prévia; paralelo de 1 mês |
| Data da entrada = emissão lança no mês errado nota recebida no mês seguinte | P-DOM-05; o Fiscal ajusta no Domínio na fase 1 |
| Leiaute muda na Domínio sem aviso | Códigos em configuração; D-DOM-02 com data; histórico com hash |

### 15.3 Fora do escopo
- CT-e (fase 2, P-DOM-10) e NFS-e.
- Saídas.
- Entradas de emissão própria (P-DOM-09).
- Registro `1030` de estoque e `0100` de produtos (P-DOM-03).
- Exportar a carteira inteira num só clique (fase 2: um TXT por empresa no mesmo ZIP).
- Gerar a configuração de conversão do Domínio.
- Envio pela API do Onvio.
- Alterar CST, NCM ou valores pela regra.
- Marcar nota como "exportada" (P-DOM-14).
- Tela de histórico.

## 16. Perguntas em aberto

### 16.0 Decidido pelo Tony em 07/12/2026 ("faça o padrão": ficam aceitas as recomendações)

| P | Decisão |
|---|---|
| **P-DOM-02** | O acumulador sai da tabela configurável CFOP de entrada → acumulador, por escritório, com exceção por empresa (opção a). A tabela **começa vazia**, para o Fiscal preencher pela tela; nenhum código de acumulador é inventado. CFOP sem acumulador deixa a nota fora (`SEM_ACUMULADOR`), com o motivo na prévia |
| **P-DOM-03** | Nota com produtos em mais de um CFOP de entrada vai **dividida**: um registro `1000` por CFOP (opção a). O motivo `MULTIPLOS_CFOP` deixa de ser usado |
| **P-DOM-04** | Valor contábil por CFOP = `vProd − vDesc + vFrete + vSeg + vOutro + vIPI + vST + vFCPST`, somado por item. A memória de cálculo vai no ZIP (`_memoria-valor-contabil.csv`). Nota com um só CFOP continua com o `vNF` (DOM-RN-14) |
| **P-DOM-06** | Fase 1: só os valores do documento, sem CST e sem PIS/COFINS |
| **P-DOM-07** | Item sem regra: a nota **não** vai e aparece na prévia como "sem regra" (opção b) |
| **P-DOM-01** | O ZIP de XML voltar ao original está sendo feito em outra branch (`fix/exportar-xml-original`). **Fora desta feature** |

### 16.1 Bloqueiam (o gerador B-DOM-05 e o go-live; não o resto)

| P | Pergunta | Opções | Recomendação | Impacto se for diferente |
|---|---|---|---|---|
| **P-DOM-02** (Fiscal) | De onde vem o acumulador no TXT? | (a) tabela CFOP de entrada → acumulador no Taxify, por escritório com exceção por empresa; (b) vazio, e o Domínio aplica a própria relação; (c) acumulador na regra de produto | **(a)**, mantendo (b) por chave se a D-DOM-01 provar que o Domínio aceita vazio. (c) duplica cadastro | (b) sozinha dispensa a B-DOM-02/F-DOM-03 (menos trabalho); (c) muda a tela de regras (fora do pedido do Tony) |
| **P-DOM-03** (Fiscal) | Nota com mais de um CFOP de entrada: como lançar? | (a) um `1000` por CFOP, com valores somados dos itens; (b) um `1000` com o CFOP "principal" e `1030` por item com o CFOP de cada um (exige produto do Domínio e `0100`) | **(a)**: é como o livro e a EFD separam por CFOP e não depende de cadastro de produto | (b) aumenta o esforço (G): cadastro de produtos, código do produto no Domínio |
| **P-DOM-04** (Fiscal) | Valor contábil de cada CFOP numa nota com vários | Fórmula por item: `vProd − vDesc + vFrete + vSeg + vOutro + vIPI + vST + vFCPST` | Usar essa fórmula, **com fonte a confirmar pelo Fiscal**. O material de referência é a definição de `VL_OPR` do C190 no Guia Prático da EFD ICMS/IPI (versão e item a citar). Conferir Σ = `vNF` | Outra fórmula muda só a soma do grupo; a nota de um CFOP não é afetada (usa `vNF`) |
| **P-DOM-06** (Fiscal) | Quais impostos e CSTs vão no TXT? | (a) só os valores do documento (ICMS base/alíquota/valor, IPI, ST) no `1020`, sem CST nem PIS/COFINS, e o acumulador do Domínio decide crédito; (b) também CST de ICMS e de PIS/COFINS da regra do Taxify quando existir | **(a) na fase 1**: o Tony pediu só o CFOP, e o CST de entrada é regra fiscal que o Taxify não tem decidida | (b) exige regra de CST de entrada por produto e a revisão do Fiscal |

### 16.2 Com recomendação (não bloqueiam)

| P | Pergunta | Recomendação | Impacto |
|---|---|---|---|
| **P-DOM-01** (Tony) | O ZIP de XML volta a entregar o **original** por padrão, com o retificado só por opção? | **Sim** (seção 9), como entrega 0 imediata | Se não, manter aviso no botão; o risco da NF-e 508 continua para quem usa o ZIP |
| **P-DOM-07** (Tony/Fiscal) | Item sem regra: (a) espelho do CFOP do fornecedor (5→1, 6→2, 7→3, com as exceções da RN-10 de regras), marcado "sem regra" na prévia; (b) a nota não vai até haver regra | **(b)**. O espelho reproduz a conversão padrão do Domínio, que o Fiscal já tem pelo XML original, e esconderia a falta de regra justamente no paralelo. A prévia lista os produtos com link para criar a regra | (a) aumenta o volume exportado já no 1º mês; esforço P (opção `mirrorWithoutRule` na prévia, desligada por padrão) |
| P-DOM-05 (Fiscal) | Data da entrada no `1000` | Data de emissão na fase 1; na fase 2, data de recebimento informada na prévia ou vinda da manifestação | Lançamento no mês da emissão; o Fiscal ajusta as que chegaram no mês seguinte |
| P-DOM-08 (Fiscal) | Quais notas "com divergência" ficam de fora? | Só as **marcadas** `DIVERGENT`, com a opção de incluir. Achados automáticos não tiram a nota, porque o CFOP já vem da regra | Excluir também achados automáticos reduziria muito o volume |
| P-DOM-09 (Fiscal) | Entradas de emissão própria (devolução de venda, importação, produtor rural) | Fora da fase 1: o CFOP do XML já é de entrada e o Domínio tem fluxo próprio | Incluí-las pede regra de CFOP para nota própria (não existe) |
| P-DOM-10 (Tony) | CT-e (tomador) | Fase 2, com o mesmo resolvedor, depois das P-CX-10 a 13 | — |
| P-DOM-11 (Fiscal) | Mandar `0020` (fornecedor) no arquivo? | Só se a D-DOM-01 mostrar que o `1000` é recusado sem fornecedor cadastrado, e só depois de confirmar que o `0020` não sobrescreve o cadastro existente | Sem `0020`, o Fiscal cadastra o fornecedor novo antes (ou ele já veio de importações anteriores) |
| P-DOM-12 (Tony) | Serviço do plano | Nenhum na fase 1 (quem vê a lista exporta, como o ZIP). Avaliar um serviço "Integração contábil" quando houver mais de um sistema contábil | — |
| P-DOM-13 (Tony) | A CS Hub e os escritórios do SaaS usam o Domínio Local ou o Web? | Homologar no que a CS Hub usa; a documentação trata os dois como o mesmo sistema na importação por API | Se forem diferentes, a D-DOM-01 roda nos dois |
| P-DOM-14 (Tony) | Marcar a nota como "exportada para o Domínio" e avisar na segunda exportação | Fase 2, depois da resposta 9 da D-DOM-01 | — |
| P-DOM-15 (Tony) | Exportar a carteira inteira (um TXT por empresa num ZIP) | Fase 2, depois do paralelo | — |

## 17. Fontes consultadas (07/12/2026)
- [Domínio, código 672: Leiaute Domínio Sistemas com Separador](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=672) (registros 0000, 0020, 1000, 1020 e 1030).
- [Domínio, código 4643: "Não foi encontrada relação de CFOP de entrada..."](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=4643) (conversão de CFOP; XML alterado).
- [Domínio, código 921: guia CFOPs das Entradas na Importação Padrão](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=921).
- [Domínio, código 922: guia Acumuladores das Entradas](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=922).
- [Domínio, código 882: importar entradas conforme o CFOP do produto](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=882).
- [Domínio, código 2095: como importar notas fiscais](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=2095).
- [Domínio, código 5350: perguntas e respostas da Importação Padrão](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=5350).
- [Domínio, código 9262: notas de entrada por planilha Excel](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=9262).
- [Domínio, código 6901: importação via API](https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=6901) (visto só pelo resumo da busca).
- Material de terceiro, que "afirma" e não é fonte: [Omie: importação no leiaute com separador](https://ajuda.omie.com.br/pt-BR/articles/9009287-importando-os-lancamentos-contabeis-no-sistema-dominio-leiaute-com-separador) (menu).
