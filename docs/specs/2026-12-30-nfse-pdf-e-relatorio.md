# NFS-e: "Ver PDF" da nota e "Relatório de NFS-e" em PDF

> Spec do PO, 30/12/2026, a partir de dois pedidos do Tony do mesmo dia. Prefixos: **NP** (Entrega A, PDF da nota) e **NR** (Entrega B, relatório).

## 1. Status e decisões

| Item | Situação |
|---|---|
| Entrega A: PDF da NFS-e gerado a partir do XML guardado (nacional e ABRASF) | **Pronta para implementar** |
| Buscar o DANFSe oficial no ADN | **Não recomendado.** A API de geração do DANFSe do Portal Nacional foi **descontinuada** pela NT 008/2026 (ver 1.1). Fica a tarefa D-NP-01, que confirma que não existe rota de DANFSe na API de contribuintes |
| Entrega B: relatório PDF de prestadas e tomadas por empresa e período, com totais | **Pronta para implementar.** As colunas são as sugeridas pelo Tony; ajustes posteriores não mexem no contrato (o PDF é binário) |
| Contrato da API | Fechado na seção 7: back e front podem rodar em paralelo |
| Migration | **Nenhuma** (sem tabela, coluna ou índice novos) |
| Variáveis | Só os tetos do relatório (seção 9). Nada nasce desligado: é leitura sobre dados que a tela já mostra, sem chamada externa (produção é beta) |
| Regra fiscal nova | **Nenhuma.** Os totais e as retenções usam a mesma regra da tela de NFS-e e das Retenções (`NfseApiMapper.totalWithheld`/`federalWithheld`, M1) |
| Perguntas | P-01 a P-06, todas com recomendação. **Nenhuma bloqueia o dev** |

**Base de código.** O checkout local (`feature/painel-captura-completude`) está atrás da master, e eu não tinha como trocar de branch nesta sessão. A leitura foi feita nessa branch. A tarefa **B-00** manda conferir na master os pontos citados aqui, inclusive a rota `POST /notas-servico/zip` da spec de 02/12, que no checkout local ainda não aparece.

**B-00, conferido na master `ea3656b` (30/12/2026).** Nada mudou de nome de campo, rota ou erro do contrato da seção 7. O que divergia:

- A rota `POST /notas-servico/zip` está em `XmlExportResource`, não em `ServiceInvoiceResource`. As duas rotas novas ficaram em `ServiceInvoiceResource`.
- `NfseApiMapper.totalWithheld`/`federalWithheld` existem, mas recebem a entidade `Nfse`. Como o relatório lê uma projeção, a regra passou para `domain/fiscaldocument/NfseAmounts` (que a entidade e a projeção usam) e `NfseTotals` (as somas, usadas também pelo `/totais`): a regra continua uma só.
- `Nfse.isCanceled()` existe (status `CANCELED`); no nacional o XML da nota não traz o cancelamento (vem do evento), por isso o PDF usa o status do banco e, no ABRASF, também a tag do XML.
- A função `mask` da CX-RN-05 era `TransportDocumentQueryService.mask` (pacote); agora é `common/DocumentMask.mask`, e o antigo método delega a ela.
- Índices: `idx_fd_company_type_issue` (company_id, document_type, issue_date) existe; há também `idx_fd_company_type_issue_role` (cobre papel e `deleted`), que o MySQL escolhe para a contagem (`Using index`). EXPLAIN em 60.000 notas fictícias: contagem `range` / `idx_fd_company_type_issue_role` / `Using index`; leitura `range` / `idx_fd_company_type_issue`.

### 1.1 DANFSe oficial pelo ADN: o que a pesquisa achou

- A notícia oficial da SE/CGNFS-e sobre a NT 008/2026 diz: "a atual API de geração do DANFSe será descontinuada a partir de 1º de julho de 2026". A mesma NT cria um "padrão nacional obrigatório para a geração do DANFSe por sistemas emissores de NFS-e" ([gov.br/nfse, NT 008](https://www.gov.br/nfse/pt-br/noticias/se-cgnfs-e-publica-nota-tecnica-no-008-2026-com-regras-para-emissao-do-danfse)).
- A versão 1.02 da NT 008, de 14/07/2026, ajustou o leiaute e levou a data de adequação para **03/08/2026** ([gov.br/nfse, ajustes](https://www.gov.br/nfse/pt-br/noticias/danfse-novos-ajustes-de-leiaute-e-prorrogacao-do-prazo-para-adequacao)). Há também uma v1.03 publicada ([PDF](https://www.gov.br/nfse/pt-br/biblioteca/documentacao-tecnica/rtc/nt-008-se-cgnfse-danfse-v1-03.pdf)), cujo conteúdo não consegui ler nesta sessão.
- Os manuais da API de contribuintes do ADN (v1.2, 09/12/2026, [PDF](https://www.gov.br/nfse/pt-br/biblioteca/documentacao-tecnica/documentacao-atual/manual-contribuintes-api-adn-snnfse-v1-2-20261209.pdf/@@display-file/file)) listam a distribuição por NSU (`/DFe/...`, que o Taxify já usa em `integration/nfse/AdnClient.java`) e os eventos por chave (`/NFSe/{chave}/Eventos`). Nas buscas, nenhuma rota de DANFSe apareceu. O Swagger (`https://adn.nfse.gov.br/contribuintes/docs/index.html`) exige TLS mútuo, então não consegui abri-lo.
- **Conclusão:** em 30/12/2026, quem mostra a NFS-e em PDF é o próprio sistema, a partir do XML. O Taxify já tem o XML guardado de toda NFS-e capturada, então não precisa de chamada ao ADN, de cache no storage nem de certificado nesta funcionalidade.

## 2. Problema e objetivo

- **A.** Hoje a tela de NFS-e (`taxify-front/src/app/features/service-invoices`) só oferece "Baixar XML" no detalhe (`service-invoices.component.html:210`). Para ler a nota, o Fiscal abre o XML ou vai ao portal da prefeitura ou ao nacional. Na NF-e isso já foi resolvido com o DANFE gerado (`service/DanfePdfService.java`, `GET /integrations/xmls/{id}/pdf`, aba PDF em `invoice-detail.component.ts`).
- **B.** No fechamento, o Fiscal monta à mão (planilha ou PDF do portal) a lista das NFS-e do mês da empresa, separando prestadas e tomadas, com o ISS e as retenções, para conferir e mandar ao cliente. Os números já existem nos cards de `/notas-servico/totais`, mas sem a lista nota a nota em documento.
- **Como medir:**
  - A: cliques em "Ver PDF" por mês e queda dos downloads de XML de NFS-e (log de contagem);
  - B: relatórios gerados por empresa e mês, e o tempo de geração (p95 menor que 5 s com 2.000 notas);
  - no paralelo (seção 13), o Fiscal compara o relatório com a conferência manual de 3 empresas por 1 mês.

## 3. Usuários e cenário

| Perfil | Uso |
|---|---|
| FISCAL (`INVOICES_VIEW`) | Abre o PDF de uma nota ao conferir. Gera o relatório no fechamento, uma vez por empresa e mês. Vê só a própria carteira (`users_companies`) |
| ADMIN | O mesmo, para o escritório inteiro |
| Plataforma (`@PlatformAdminOnly`) | **Sem acesso** (F1-RN-15). Nenhuma rota nova no console |
| Escritório bloqueado | **Pode ver o PDF e gerar o relatório**: as duas rotas são `GET`, só de leitura, e não chamam nenhuma rotina |
| Teste grátis | Liberado, como a tela de NFS-e. Nenhuma checagem nova de serviço do plano: entra no serviço que já dá acesso à tela (`FISCAL_XML_IMPORT`). `REPORTS` não é checado em lugar nenhum hoje (`enumerated/PlanFeature.java`), e esta spec não muda isso |

## 4. Histórias

1. Como FISCAL, quero clicar em "Ver PDF" no detalhe da NFS-e e ler a nota dentro do Taxify, para conferir sem abrir o XML nem o portal.
2. Como FISCAL, quero baixar esse PDF ou abri-lo em nova aba, para guardar ou mandar ao cliente.
3. Como FISCAL, quero o relatório em PDF das NFS-e prestadas e tomadas da empresa no período da tela, com os totais por seção e o geral, para fechar o mês e entregar ao cliente.
4. Como FISCAL, quero ver as canceladas à parte e fora dos totais, para não somar nota que não vale.
5. Como FISCAL, quero que os totais do relatório batam com os cards da tela, para confiar no documento.

## 5. Regras de negócio: Entrega A (PDF da nota)

| RN | Regra |
|---|---|
| **NP-RN-01 Fonte** | O PDF é montado **do XML guardado** da nota (`fileStorage.read(invoice.getXmlFilePath())`, o mesmo de `ServiceInvoiceQueryService.xml`), lido de novo por um leitor de visualização. Não há chamada ao ADN, ao SIEG nem à prefeitura, e nada é gravado (é gerado a cada pedido, como o DANFE da NF-e) |
| **NP-RN-02 Acesso** | Mesmo caminho do `/xml`: `owned(id)`, ou seja, `findFirstByIdAndDeletedIsFalse` e depois `companyValidation.checkExist`. Nota de outro escritório ou fora da carteira do FISCAL: **404** `error.Company.not.found`. Id inexistente ou de outro tipo: 400 `error.generic.bad.request`, como já acontece no `/xml` e no detalhe |
| **NP-RN-03 Layouts** | Só os dois que o Taxify lê (`enumerated/NfseLayout.java`, `integration/nfse/NfseXml.java`): **NACIONAL** (`infNFSe`/`infDPS`) e **ABRASF** 1.x/2.x (`CompNfse`/`InfNfse`). Um XML que o leitor não entende não vira nota (`NfseXml.parse` devolve vazio), então "layout próprio" não chega à tela. Se, mesmo assim, o XML guardado não for lido: 422 `error.nfse.pdf.unreadable` |
| **NP-RN-04 Nunca inventar campo** | Cada campo do PDF sai de uma tag do XML (tabelas 5.1 e 5.2). Tag ausente ou vazia faz o campo **não aparecer**: nada de "0,00", nada de valor derivado e nada de campo calculado pelo Taxify. Valores com 2 casas, separador pt-BR, sem recálculo (o ISS é o `vISSQN`/`ValorIss` do XML, não base × alíquota) |
| **NP-RN-05 Alíquota ABRASF** | `Aliquota` aparece **como está no XML** (há prefeituras que mandam 0,05 e outras 5,00), com o rótulo "Alíquota (como no XML)". Não se converte para % |
| **NP-RN-06 Tarja e título** | Nacional: título "NFS-e — visualização (padrão nacional)" e tarja "Visualização gerada pelo Taxify a partir do XML da NFS-e. Não substitui a NFS-e; a validade se confere no Portal Nacional da NFS-e". ABRASF: título "NFS-e — documento auxiliar" e a tarja pedida pelo Tony, "Documento auxiliar gerado pelo Taxify — não substitui a NFS-e". O nome "DANFSe" **não** é usado (P-01) |
| **NP-RN-07 Cancelada** | Se `Nfse.isCanceled()` (evento nacional ou `NfseCancelamento`/`CancelamentoNfse` no ABRASF), marca d'água diagonal "CANCELADA" em todas as páginas, como o DANFE faz com `PdfGState` |
| **NP-RN-08 Horário** | O `dhEmi` nacional traz fuso: é convertido para America/Recife e mostrado como `dd/MM/yyyy HH:mm:ss`, com a nota "horário de Recife" no rótulo. Na `DataEmissao` ABRASF sem fuso, aparece o valor do XML. A competência sai como `MM/yyyy`. "Gerado em" fica no rodapé, em America/Recife |
| **NP-RN-09 Documentos das partes** | CNPJ completo e formatado. CPF mascarado pela CX-RN-05 (`***.456.789-**`, mesma função de `TransportDocumentQueryService.mask`, a extrair para `common/`); ver P-02. **Telefone e e-mail das partes não entram** (LGPD: minimização) |
| **NP-RN-10 Texto longo** | Discriminação, `xDescServ` e `xInfComp` vêm do XML, não da coluna (que corta em 1.000), e quebram em quantas páginas precisarem. O teto é 20.000 caracteres por campo, com "(texto cortado na visualização; veja o XML)" |
| **NP-RN-11 Leitura segura** | O XML é lido com `FiscalXmlDomParser` (o mesmo da captura). O XML ou trechos dele nunca vão para o log |
| **NP-RN-12 Sem arquivo** | Se o XML foi expurgado ou falta no storage: **409** `error.nfse.pdf.xml.unavailable`. É o mesmo caso do `_sem-xml.csv` do ZIP |
| **NP-RN-13 Nome do arquivo** | `Content-Disposition: inline; filename="nfse-<numero>.pdf"`, só com o número (dígitos e letras), ou `nfse-<id>.pdf` se não houver número. Nunca CNPJ nem chave |

### 5.1 Campos do PDF nacional (tags lidas)

A tabela usa as tags que `NfseXml.national` já lê, mais as marcadas com (*), que **o dev confere no leiaute nacional vigente** (D-NP-02) antes de usar. Tag não confirmada não entra.

| Bloco | Campo | Tag |
|---|---|---|
| Identificação | Chave de acesso (50 dígitos, em grupos de 4) | `infNFSe/@Id` |
| | Número da NFS-e | `infNFSe/nNFSe` |
| | Número e série da DPS (*) | `infDPS/nDPS`, `infDPS/serie` |
| | Emissão / competência | `infDPS/dhEmi`, `infDPS/dCompet` |
| | Município emissor (código IBGE) | `infDPS/cLocEmi` |
| | Município de incidência (código IBGE) | `infNFSe/cLocIncid` |
| Prestador | Nome, CNPJ/CPF | `emit` (ou `prest`): `xNome`, `CNPJ`/`CPF` |
| | Inscrição municipal, endereço (*) | `emit/IM`, `emit/enderNac` |
| Tomador | Nome, CNPJ/CPF | `toma`: `xNome`, `CNPJ`/`CPF` |
| | Inscrição municipal, endereço (*) | `toma/IM`, `toma/end` |
| Intermediário (*) | Nome, CNPJ/CPF, se houver | `interm` |
| Serviço | Código de tributação nacional / municipal | `serv/cServ/cTribNac`, `cTribMun` |
| | Descrição | `serv/cServ/xDescServ` |
| Valores | Valor do serviço | `valores/vServPrest/vServ` |
| | Deduções/reduções | `valores/vDedRed/vDR` |
| | Base de cálculo, alíquota aplicada, ISS | `infNFSe/valores`: `vBC`, `pAliqAplic` (ou `tribMun/pAliq`), `vISSQN` |
| | Retenção do ISS | `tribMun/tpRetISSQN` (texto: 1 = "Não retido"; 2 e 3 = "Retido", com o código entre parênteses) |
| | IRRF, CSLL, CP/INSS retidos | `tribFed`: `vRetIRRF`, `vRetCSLL`, `vRetCP` |
| | PIS, COFINS e indicador de retenção | `tribFed/piscofins`: `vPis`, `vCofins`, `tpRetPisCofins` |
| | Valor líquido | `infNFSe/valores/vLiq` |
| Complemento (*) | Informações complementares | `xInfComp` |

**Fora da fase 1:**
- QR Code e URL de consulta (P-03);
- grupos IBS/CBS da RTC (P-04);
- logotipo.

### 5.2 Campos do PDF ABRASF (tags lidas)

As tags são as de `NfseXml.abrasf`, com os mesmos *fallbacks* entre 1.x e 2.x.

| Bloco | Campo | Tag |
|---|---|---|
| Identificação | Número, código de verificação | `InfNfse/Numero`, `CodigoVerificacao` |
| | Emissão, competência | `DataEmissao`, `Competencia` |
| | Município gerador (código IBGE) | `OrgaoGerador/CodigoMunicipio` |
| Prestador | Razão social (ou nome fantasia), CNPJ/CPF | `PrestadorServico`/`Prestador`: `RazaoSocial`, `NomeFantasia`, `Cnpj`/`Cpf` |
| | Inscrição municipal, endereço | `InscricaoMunicipal`, `Endereco` (`Endereco`, `Numero`, `Bairro`, `CodigoMunicipio`, `Uf`, `Cep`), o que existir |
| Tomador | Razão social, CNPJ/CPF, endereço | `TomadorServico`/`Tomador`: `RazaoSocial`, `CpfCnpj`, `Endereco` |
| Serviço | Item da lista, código de tributação municipal | `Servico/ItemListaServico`, `CodigoTributacaoMunicipio` |
| | Discriminação | `Servico/Discriminacao` |
| | Município da prestação ou incidência | `Servico/MunicipioIncidencia` ou `CodigoMunicipio` |
| Valores | Serviços, deduções, base, alíquota (NP-RN-05), ISS | `Valores`/`ValoresNfse`: `ValorServicos`, `ValorDeducoes`, `BaseCalculo`, `Aliquota`, `ValorIss` |
| | ISS retido (Sim/Não) e valor | `IssRetido` (1 = Sim), `ValorIssRetido` |
| | IR, PIS, COFINS, CSLL, INSS | `ValorIr`, `ValorPis`, `ValorCofins`, `ValorCsll`, `ValorInss` |
| | Valor líquido | `ValorLiquidoNfse` |
| Complemento | Outras informações | `InfNfse/OutrasInformacoes`, se existir |

**Prioridade por município (D-NP-03).** Um único renderizador ABRASF cobre todos os municípios. Mesmo assim, antes do merge o dev mede, com uma consulta de leitura em produção que traz só contagens e códigos IBGE, os 10 municípios com mais NFS-e ABRASF. Para cada um, confere num XML real, só na própria tela e sem copiar para fixture, que os blocos acima saem preenchidos. Município com tag fora do padrão vira item da fase 2 e não ganha tratamento novo agora.

```sql
-- só leitura; sai código IBGE e contagem, nenhum dado de nota
select nfse_incidence_city_code, count(*) from fiscal_documents
 where document_type = 'NFSE' and nfse_layout = 'ABRASF' and deleted = 0
 group by nfse_incidence_city_code order by 2 desc limit 10;
```

(Conferido na master em B-00: tabela `fiscal_documents`, discriminador `document_type`; faltava o filtro `document_type = 'NFSE'` na consulta, já corrigido acima.)

## 6. Regras de negócio: Entrega B (relatório)

| RN | Regra |
|---|---|
| **NR-RN-01 Recorte** | Uma empresa (`companyId`) e o período da tela (`dataEmissaoInicio`, `dataEmissaoFim`, **os dois obrigatórios**), pela **data de emissão** e meio aberto (`IssuePeriod.start`/`endExclusive`), igual à lista e aos cards. Os demais filtros da tela (direção, participante, número, retenção, fonte) **não** entram (P-05). Nota excluída (`deleted`) não entra |
| **NR-RN-02 Período** | `dataEmissaoFim >= dataEmissaoInicio` e no máximo 366 dias. Sem as datas: 400 `error.nfse.report.period.required`. Datas invertidas ou período longo demais: 400 `error.nfse.report.period.invalid`. O título mostra "Dezembro/2026" quando o período é um mês inteiro; caso contrário, "01/12/2026 a 15/12/2026" |
| **NR-RN-03 Seções** | (1) **Prestadas**: `companyRole = ISSUER`, não canceladas. (2) **Tomadas**: `companyRole = TAKER`, não canceladas. (3) **Canceladas**: qualquer papel, listadas com a coluna "Tipo" (Prestada/Tomada/Outra), **sem somar**. (4) **Outras participações**: `THIRD_PARTY` (intermediário), não canceladas, listadas **sem somar**, porque os cards também não somam. Seção vazia mostra "Nenhuma nota no período" (as seções 3 e 4 só aparecem se houver nota) |
| **NR-RN-04 Colunas** | Número · Emissão (`dd/MM/yyyy`, data como gravada) · **Contraparte**: tomador nas prestadas, prestador nas tomadas e as duas partes nas seções 3 e 4 (nome, até 60 caracteres, mais CNPJ/CPF) · Município (código IBGE de incidência, `nfse_incidence_city_code`; P-06) · Valor do serviço · ISS · ISS retido ("Sim" + valor, ou "Não") · IRRF · PIS · COFINS · CSLL · INSS · Total retido |
| **NR-RN-05 Retenções** | Mesma regra da tela e das Retenções (M1), sem duplicar código. ISS retido conta só se `iss.withheld`, com `iss.withheldAmount`. IRRF, CSLL e INSS, o valor gravado. **PIS e COFINS só quando `pisCofinsWithheld`**; se não houver retenção, a célula mostra "—" e não soma. Total retido da nota = `NfseApiMapper.totalWithheld(n)`. Valor nulo = 0 na soma e "—" na célula |
| **NR-RN-06 Totais** | Por seção somável (Prestadas, Tomadas): quantidade e a soma exata de cada coluna monetária (`BigDecimal.add`, sem arredondamento intermediário). Os valores já têm 2 casas (`precision 19, scale 2`). A exibição usa `setScale(2, HALF_UP)`, que só age se vier valor com mais casas |
| **NR-RN-07 Total geral** | Tabela "Resumo": linha Prestadas, linha Tomadas e linha **Total geral** = soma aritmética das duas, coluna a coluna, como pedido. Embaixo, duas linhas informativas, Canceladas e Outras participações (quantidade e valor do serviço), com a nota "não somadas" (P-05) |
| **NR-RN-08 Bate com a tela** | Para o mesmo `companyId` e período, os totais de Prestadas e Tomadas são **iguais** aos de `POST /notas-servico/totais`: `count`, `valorServico`, `valorIss`, `issRetido`, `federaisRetidos` (= IRRF + PIS + COFINS + CSLL + INSS da seção) e `totalRetido`. É critério de aceite (CA-NR-03) |
| **NR-RN-09 Memória e fonte** | A última seção, "Como os totais foram calculados", traz o texto fixo das regras NR-RN-03, 05 e 06, a fonte de cada valor ("valores lidos do XML de cada NFS-e: padrão nacional (`vServ`, `vISSQN`, `tpRetISSQN`, `vRetIRRF`, `vRetCSLL`, `vRetCP`, `tpRetPisCofins`) ou ABRASF (`ValorServicos`, `ValorIss`, `IssRetido`, `ValorIr`, `ValorPis`, `ValorCofins`, `ValorCsll`, `ValorInss`)") e a frase "Os totais conferem com os cards da tela de NFS-e do mesmo período" |
| **NR-RN-10 Ordenação** | Em cada seção: `issueDate` crescente, depois `number` (texto, com zeros à esquerda para comparar quando for numérico) e depois `id` |
| **NR-RN-11 Documentos** | CNPJ formatado e completo. CPF mascarado pela CX-RN-05 (`***.444.777-**`) |
| **NR-RN-12 Cabeçalho e rodapé** | Título "Relatório de NFS-e: <período>"; empresa (nome e CNPJ formatado, que é o cliente do próprio usuário); "Gerado em dd/MM/yyyy HH:mm (horário de Recife) pelo Taxify a partir das NFS-e importadas"; "Página N" no rodapé. A4 **paisagem**, no padrão visual de `service/report/ReportPdf.java` (cores `BRAND`/`HEADER_BG`, Helvetica 6,5 a 8,5 pt nas tabelas) |
| **NR-RN-13 Volume** | Antes de carregar, `count` das notas do recorte. Acima de `TAXIFY_NFSE_REPORT_MAX_NOTES` (padrão 10.000): 422 `error.nfse.report.too.large`, com `count` e `max`. A leitura é **uma consulta de projeção** (só as colunas da NR-RN-04, sem `sources`, sem XML e sem N+1), pelo índice `idx_fd_company_type_issue`, que já existe |
| **NR-RN-14 Concorrência** | No máximo `TAXIFY_NFSE_REPORT_MAX_CONCURRENT` (padrão 2) gerações simultâneas **por instância** (semáforo, sem espera). A terceira recebe 429 `error.nfse.report.busy`. Não há estado compartilhado entre instâncias: cada pedido é independente, e duas instâncias geram o mesmo PDF para os mesmos dados |
| **NR-RN-15 Nome do arquivo** | `attachment; filename="relatorio-nfse-<AAAA-MM>.pdf"` para o mês inteiro, ou `relatorio-nfse-<AAAA-MM-DD>_<AAAA-MM-DD>.pdf`. Sem CNPJ |
| **NR-RN-16 Não duplica Retenções** | O relatório lista notas; a tela de Retenções (`2026-11-26-retencoes.md`) continua sendo o lugar de ação, vencimento e "a recolher × a compensar" por **competência**. Nada disso é repetido aqui |

## 7. Contrato da API

Base: `/api/v1/notas-servico`, dentro de `ServiceInvoiceResource`. Vale o `@RequiresPermission(Permission.INVOICES_VIEW)` da classe. As duas rotas são `GET` e, por isso, funcionam no escritório bloqueado.

### 7.1 `GET /notas-servico/{id}/pdf` (Entrega A)

| Item | Valor |
|---|---|
| Quem acessa | ADMIN e FISCAL com `INVOICES_VIEW`, carteira do usuário |
| Resposta 200 | `application/pdf`, `Content-Disposition: inline; filename="nfse-<numero>.pdf"`, `Cache-Control: no-store` |

| Erro | Status | `code` | `message` (pt) |
|---|---|---|---|
| Id inválido, inexistente ou de outro tipo | 400 | `error.generic.bad.request` | (já existe) |
| Nota de outro escritório ou fora da carteira | 404 | `error.Company.not.found` | (já existe) |
| XML não está no storage | 409 | `error.nfse.pdf.xml.unavailable` | "O XML desta NFS-e não está disponível para gerar o PDF." |
| XML guardado não pôde ser lido | 422 | `error.nfse.pdf.unreadable` | "Não foi possível ler o XML desta NFS-e para montar o PDF. Baixe o XML para conferir." |

### 7.2 `GET /notas-servico/relatorio.pdf` (Entrega B)

| Parâmetro | Tipo | Obrigatório | Observação |
|---|---|---|---|
| `companyId` | UUID | sim | |
| `dataEmissaoInicio` | `AAAA-MM-DD` | sim | NR-RN-02 |
| `dataEmissaoFim` | `AAAA-MM-DD` | sim | NR-RN-02 |

Resposta 200: `application/pdf`, `Content-Disposition: attachment; filename="relatorio-nfse-2026-12.pdf"`, `Cache-Control: no-store`.

| Erro | Status | `code` | `message` (pt) | Extras no topo |
|---|---|---|---|---|
| `companyId` ausente ou mal formado | 400 | `error.generic.bad.request` | (já existe) | |
| Datas ausentes | 400 | `error.nfse.report.period.required` | "Escolha um período com data inicial e final para gerar o relatório." | |
| Fim antes do início, ou mais de 366 dias | 400 | `error.nfse.report.period.invalid` | "Período inválido: a data final deve ser igual ou posterior à inicial, e o período não pode passar de 12 meses." | |
| Empresa de outro escritório ou fora da carteira | 404 | `error.Company.not.found` | (já existe) | |
| Notas demais | 422 | `error.nfse.report.too.large` | "O período tem {count} NFS-e e o relatório aceita até {max}. Escolha um período menor." | `count`, `max` |
| Gerações simultâneas no teto | 429 | `error.nfse.report.busy` | "Já há relatórios sendo gerados. Tente de novo em alguns segundos." | |

Erros no formato único `{timestamp, status, code, message, details}`. Como o front pede `blob`, ele lê o JSON do corpo `Blob` com o mesmo tratamento já usado nos downloads da Fronteira.

## 8. Modelo de dados

- **Nenhuma migration.** Não há tabela, coluna nem índice novos, e nada é gravado.
- **Repositório (`NfseRepository`):**
  - `countForReport(companyId, from, to)`;
  - `findForReport(companyId, from, to)`, uma projeção (record `NfseReportRow`, *constructor expression* JPQL) com `id`, `number`, `issueDate`, `companyRole`, `status`, `issuer.name`, `issuer.document`, `recipient.name`, `recipient.document`, `incidenceCityCode`, `totalAmount`, `iss.amount`, `iss.withheld`, `iss.withheldAmount`, `withholdings.irrf`, `pisAmount`, `cofinsAmount`, `pisCofinsWithheld`, `withholdings.csll` e `withholdings.inss`;
  - filtro: `company.id = :companyId and deleted = false and issueDate >= :from and issueDate < :to`, ordenado conforme NR-RN-10.
- **Tabela grande:** `fiscal_documents` pelo índice `idx_fd_company_type_issue`, sem varrer outras empresas. O `EXPLAIN` vai no PR (B-NR-01).

## 9. Variáveis de ambiente

| Variável | Padrão | Quem liga | Uso |
|---|---|---|---|
| `TAXIFY_NFSE_REPORT_MAX_NOTES` | `10000` | devops (sem aprovação especial) | NR-RN-13 |
| `TAXIFY_NFSE_REPORT_MAX_CONCURRENT` | `2` | devops | NR-RN-14 (a EC2 t3.small tem Xmx de 640m) |

Nenhuma chave liga/desliga: a funcionalidade é leitura, sem chamada externa e reversível pelo deploy anterior.

## 10. Logs

Só ids, contagens e tempos, sem número de nota, nome, CNPJ, valor ou XML.

- `nfse.pdf generated id=<uuid> layout=<NATIONAL|ABRASF> pages=<n> ms=<t>`
- `nfse.pdf failed id=<uuid> reason=<XML_UNAVAILABLE|UNREADABLE>`
- `nfse.report generated company=<uuid> days=<n> notes=<n> ms=<t> bytes=<n>`
- `nfse.report refused company=<uuid> reason=<TOO_LARGE|BUSY> count=<n>`

## 11. Critérios de aceite

| CA | RN | Dado / Quando / Então |
|---|---|---|
| CA-NP-01 | NP-RN-01, 04 | Dado uma NFS-e nacional com o XML guardado, quando o FISCAL da carteira chama `GET /{id}/pdf`, então recebe 200 `application/pdf` com os campos da 5.1 presentes no XML e nenhum campo de tag ausente |
| CA-NP-02 | NP-RN-03, 05 | Dado uma NFS-e ABRASF com `Aliquota` 0.05, quando o PDF é gerado, então aparece "Alíquota (como no XML): 0,05" e o ISS é o `ValorIss` do XML |
| CA-NP-03 | NP-RN-06 | Dado uma ABRASF, então o PDF traz "Documento auxiliar gerado pelo Taxify — não substitui a NFS-e"; numa nacional, a tarja nacional; em nenhuma, a palavra "DANFSe" |
| CA-NP-04 | NP-RN-07 | Dado uma nota cancelada, então todas as páginas têm a marca "CANCELADA" |
| CA-NP-05 | NP-RN-02 | Dado uma NFS-e do escritório B, quando um usuário do escritório A pede o PDF, então 404 `error.Company.not.found`, e o mesmo para um FISCAL de A sem a empresa na carteira |
| CA-NP-06 | NP-RN-12 | Dado uma nota sem arquivo no storage, então 409 `error.nfse.pdf.xml.unavailable`, sem stack trace no corpo |
| CA-NP-07 | NP-RN-08 | Dado `dhEmi` `2026-12-31T22:30:00-04:00`, então a emissão aparece como 31/12/2026 23:30:00 (horário de Recife) |
| CA-NP-08 | NP-RN-09 | Dado um tomador com CPF, então o PDF mostra `***.444.777-**` e não mostra telefone nem e-mail, mesmo que o XML tenha |
| CA-NP-09 | 3 | Dado um escritório bloqueado, quando o FISCAL abre o PDF, então 200 |
| CA-NP-10 | front | Dado o detalhe da NFS-e aberto, quando o FISCAL clica em "Ver PDF", então o PDF aparece num visualizador dentro do Taxify, com "Abrir em nova aba" e "Baixar PDF", e um erro da API aparece com a `message` em pt |
| CA-NR-01 | NR-RN-03, 05, 06, 07 | Dado o cenário do CT-NR-01, quando o relatório de dezembro/2026 é gerado, então os totais são os da conta do CT-NR-01 |
| CA-NR-02 | NR-RN-03 | Dado uma nota cancelada no período, então ela aparece só na seção Canceladas e não muda nenhum total |
| CA-NR-03 | NR-RN-08 | Para o mesmo cenário, os totais de Prestadas e Tomadas são iguais aos de `POST /notas-servico/totais` (teste automatizado compara os dois) |
| CA-NR-04 | NR-RN-01 | Dado uma nota emitida em 31/12/2026 23:30 e outra em 01/01/2027 00:00, quando o período é 01/12 a 31/12, então só a primeira entra |
| CA-NR-05 | NR-RN-02 | Sem as datas, então 400 `period.required`; com fim antes do início ou 400 dias, então 400 `period.invalid` |
| CA-NR-06 | NR-RN-13 | Dado `TAXIFY_NFSE_REPORT_MAX_NOTES=3` e 4 notas no período, então 422 `error.nfse.report.too.large` com `count=4`, `max=3` |
| CA-NR-07 | NR-RN-14 | Dado o teto 2 e duas gerações em curso, quando chega a terceira, então 429 `error.nfse.report.busy`, e as duas primeiras terminam com 200 |
| CA-NR-08 | 3, NR-RN-01 | Empresa de outro escritório: 404. Escritório bloqueado: 200 |
| CA-NR-09 | NR-RN-13 | Com 5.000 notas fictícias numa empresa, o relatório é gerado em uma consulta de contagem e uma de leitura (contador de SQL do teste), em menos de 10 s no CI |
| CA-NR-10 | front | Dado a tela com empresa e período escolhidos, quando o FISCAL clica em "Relatório PDF", então o arquivo baixa com o nome da NR-RN-15. Com o período "Tudo" (sem datas), o botão fica desabilitado com a dica "Escolha um período" |

## 12. Casos de teste

Todo dado é fictício. Empresa "Empresa Exemplo Serviços Ltda", CNPJ 11.222.333/0001-81. Contraparte PJ 11.444.777/0001-61, contraparte PF CPF 111.444.777-35 (mascarado: `***.444.777-**`). Usuários `fiscal@exemplo.test` e `admin@exemplo.test`.

**CT-NR-01: relatório de dezembro/2026** (período 01/12/2026 a 31/12/2026)

| Nota | Papel | Emissão | Serviço | ISS | ISS retido | IRRF | PIS | COFINS | `tpRetPisCofins` | CSLL | INSS | Total retido |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 101 | Prestada | 05/12 10:00 | 10.000,00 | 500,00 | Não | 150,00 | 65,00 | 300,00 | 1 (retido) | 100,00 | — | 615,00 |
| 102 | Prestada (tomador PF) | 10/12 | 2.000,00 | 100,00 | Sim 100,00 | — | — | — | — | — | — | 100,00 |
| 103 | Prestada **cancelada** | 15/12 | 5.000,00 | 250,00 | Não | — | — | — | — | — | — | (não soma) |
| 9001 | Tomada | 20/12 | 3.000,00 | 90,00 | Sim 90,00 | — | 19,50 → "—" | 90,00 → "—" | 2 (não retido) | — | 330,00 | 420,00 |
| 9002 | Tomada | 31/12 23:30 | 1.000,00 | 50,00 | Não | — | — | — | — | — | — | 0,00 |
| 9003 | Tomada | 01/01/2027 00:00 | 700,00 | 35,00 | Não | — | — | — | — | — | — | (fora do período) |

A conta esperada:
- **Prestadas:** 2 notas · serviço 12.000,00 · ISS 600,00 · ISS retido 100,00 · IRRF 150,00 · PIS 65,00 · COFINS 300,00 · CSLL 100,00 · INSS 0,00 · **total retido 715,00** (federais 615,00).
- **Tomadas:** 2 notas · serviço 4.000,00 · ISS 140,00 · ISS retido 90,00 · IRRF 0,00 · PIS 0,00 · COFINS 0,00 · CSLL 0,00 · INSS 330,00 · **total retido 420,00** (federais 330,00).
- **Total geral:** 4 notas · 16.000,00 · ISS 740,00 · ISS retido 190,00 · IRRF 150,00 · PIS 65,00 · COFINS 300,00 · CSLL 100,00 · INSS 330,00 · **total retido 1.135,00** (= 715,00 + 420,00).
- **Canceladas** (informativo): 1 nota · 5.000,00.
- `/totais` do mesmo período: `prestadas{count 2, valorServico 12000.00, valorIss 600.00, issRetido 100.00, federaisRetidos 615.00, totalRetido 715.00}` e `tomadas{count 2, 4000.00, 140.00, 90.00, 330.00, 420.00}`. Iguais (CA-NR-03).

| CT | Cenário | Esperado |
|---|---|---|
| CT-NR-02 | Período 01/12 a 15/12 | Título "01/12/2026 a 15/12/2026". Entram 101, 102 e 103 (cancelada); prestadas 2 / 12.000,00; tomadas "Nenhuma nota no período"; arquivo `relatorio-nfse-2026-12-01_2026-12-15.pdf` |
| CT-NR-03 | Nota `THIRD_PARTY` de 800,00 em 12/12 | Aparece em "Outras participações", que fica fora dos totais; o resumo informa 1 nota · 800,00 "não somadas" |
| CT-NR-04 | Nota com `deleted = true` em 08/12 | Não aparece em seção nenhuma |
| CT-NR-05 | Mesmo pedido com usuário do escritório B | 404 `error.Company.not.found` |
| CT-NR-06 | FISCAL de A sem a empresa na carteira | 404 |
| CT-NR-07 | Escritório A bloqueado | 200 e PDF idêntico ao do CT-NR-01 |
| CT-NR-08 | Duas instâncias geram ao mesmo tempo o mesmo relatório | Os dois 200, com o mesmo conteúdo (fora o "Gerado em") |
| CT-NR-09 | Três pedidos simultâneos na mesma instância, teto 2 | 2 × 200 e 1 × 429 |
| CT-NR-10 | Período 01/01/2026 a 06/02/2027 (402 dias) | 400 `error.nfse.report.period.invalid` |
| CT-NR-11 | 5.000 notas fictícias geradas em teste | Contagem + 1 leitura; p95 < 10 s no CI; logs sem nome nem valor |
| CT-NP-01 | Nacional fictícia (chave de 50 dígitos fictícia), `tpRetISSQN=2`, `vISSQN=100.00` | PDF com "Retido (2)" e ISS 100,00; sem bloco de intermediário (não há `interm`) |
| CT-NP-02 | ABRASF 2.x sem `CodigoVerificacao` e sem `Endereco` do tomador | Campos não aparecem (nem rótulo vazio) |
| CT-NP-03 | ABRASF 1.0 com `IssRetido` dentro de `Valores` | "ISS retido: Sim" |
| CT-NP-04 | Discriminação com 25.000 caracteres | Cortada em 20.000 com o aviso; várias páginas |
| CT-NP-05 | XML guardado corrompido (bytes aleatórios) | 422 `error.nfse.pdf.unreadable`; o log só tem o id |
| CT-NP-06 | `dhEmi` `2027-01-01T00:30:00-02:00` (outro fuso) | Mostra 31/12/2026 23:30:00 (Recife), virada de ano |
| CT-NP-07 | Id de uma NF-e (outro tipo) | 400 `error.generic.bad.request` |

As fixtures de XML são montadas à mão, com nomes como "Tomador Exemplo Ltda" e valores redondos, **nunca** copiadas de XML de cliente.

## 13. Paralelo com a conferência manual

Durante a competência de janeiro/2027, o Fiscal da CS Hub gera o relatório de 3 empresas (uma só prestadora, uma só tomadora e uma com retenções federais) e compara com a planilha de hoje. Divergência vira bug ou ajuste de coluna (o Tony pode mudar colunas sem mudar o contrato). O PDF da nota é comparado, em 10 notas dos municípios da D-NP-03, com o PDF do portal.

## 14. Tarefas por agente

| Tarefa | Agente | Entrega | Depende |
|---|---|---|---|
| **B-00** | backend | Conferir na master: `ServiceInvoiceResource`, `ServiceInvoiceQueryService.owned/xml`, `NfseApiMapper`, `NfseRepository`, o índice `idx_fd_company_type_issue` e a rota de ZIP. Anotar no PR o que divergir desta spec | — |
| **D-NP-01** | backend | Com o A1 de teste, abrir o Swagger da API de contribuintes do ADN e confirmar que não há rota de DANFSe. Se houver, anotar o caminho na P-03 e **não** implementar | — |
| **D-NP-02** | backend + PO | Conferir as tags (*) da 5.1 no leiaute nacional vigente (Portal NFS-e, documentação técnica) e a ordem dos blocos da NT 008 v1.03, usada **só como referência de organização**, sem declarar conformidade | — |
| **D-NP-03** | backend | Consulta de leitura dos 10 municípios ABRASF (5.2) e checagem visual, sem copiar XML | B-NP-02 |
| **B-NP-01** | backend | Leitor de visualização `NfsePdfView` (nacional e ABRASF, só as tags das tabelas, `FiscalXmlDomParser`) e testes CT-NP-01 a 06 | D-NP-02 |
| **B-NP-02** | backend | `NfsePdfService` (OpenPDF, como `DanfePdfService`: tarjas, CANCELADA, quebra de texto, Recife) e rota `GET /{id}/pdf` com os erros da 7.1; extrair `mask` da CX-RN-05 para `common/DocumentMask` | B-NP-01 |
| **B-NR-01** | backend | `countForReport` e `findForReport` (projeção) + `EXPLAIN` no PR | B-00 |
| **B-NR-02** | backend | `NfseReportService`: seções, totais com `NfseApiMapper`, validação de período, teto, semáforo e variáveis da seção 9 | B-NR-01 |
| **B-NR-03** | backend | `NfseReportPdf` (A4 paisagem, padrão `ReportPdf`), rota `GET /relatorio.pdf` e mensagens pt em `messages` | B-NR-02 |
| **F-NP-01** | frontend | `ServiceInvoiceService.pdf(id)` e `report(companyId, inicio, fim)` (blob), pelo contrato 7.1/7.2 | contrato |
| **F-NP-02** | frontend | No modal de detalhe, "Ver PDF" ao lado de "Baixar XML": abre um modal visualizador (iframe de object URL, padrão de `invoice-detail.component.ts` `loadPdf`/`openPdfInNewTab`/`downloadPdf`), com carregando, erro em pt e `revokeObjectURL` ao fechar | F-NP-01 |
| **F-NR-01** | frontend | Botão "Relatório PDF" (ícone `file-pdf`) na barra da tela, com as datas resolvidas do filtro de período atual (as mesmas do `loadTotals`); desabilitado sem empresa ou sem datas; "Gerando..." durante o download; erro 422/429 com a `message` | F-NP-01 |
| **Q-01** | QA | CA-NP-01 a 10 e CA-NR-01 a 10 por HTTP real, com o cenário do CT-NR-01 montado por fixture fictícia | B-*, F-* |
| **Q-02** | QA | Isolamento (CT-NR-05/06, CA-NP-05), bloqueado (CT-NR-07), concorrência (CT-NR-08/09) e virada de mês e ano (CA-NR-04, CT-NP-06) | B-* |
| **Q-03** | QA | Conferir visualmente, com Chrome headless, um PDF de cada layout e o relatório (tarja, marca CANCELADA, colunas sem cortar valor) | B-NP-02, B-NR-03 |

O backend e o front rodam em paralelo: o contrato está fechado na seção 7.

## 15. Riscos, pré-requisitos e fora do escopo

**Riscos**
- **O PDF pode ser lido como documento oficial.** A mitigação é a tarja em todas as páginas e o título sem "DANFSe" (P-01).
- **ABRASF com tags fora do padrão:** o campo some, não é inventado. A D-NP-03 mede o alcance.
- **Memória na t3.small** com relatório grande: tetos de 10.000 notas e de 2 gerações simultâneas, e projeção sem entidades.
- **Branch local atrasada:** a B-00 confere na master.

**Pré-requisitos de go-live:** nenhum jurídico, de SES ou de infra. Nada sai do Taxify e não há e-mail.

**Fora do escopo**
- Busca do DANFSe no ADN e cache no storage (API descontinuada).
- QR Code e grupos IBS/CBS no PDF nacional (P-03, P-04).
- Nome do município (P-06).
- Relatório da carteira inteira ou de várias empresas num PDF.
- CSV do relatório.
- Envio por e-mail.
- Os demais filtros da tela no relatório (P-05).
- Layouts municipais próprios que o Taxify ainda não lê.

## 16. Perguntas em aberto

Nenhuma bloqueia o dev.

| P | Pergunta | Opções | Recomendação | Impacto se a resposta for outra |
|---|---|---|---|---|
| **P-01** | O PDF nacional pode se chamar "DANFSe"? | (a) Não; "NFS-e — visualização" com tarja. (b) Sim, depois de o Fiscal conferir a conformidade com a NT 008 vigente | **(a)** agora. O Taxify não é o emissor e ainda não validou o leiaute contra a NT 008; (b) pode vir numa fase 2 | Trocar título e tarja (texto fixo), sem mudar o contrato |
| **P-02** | CPF de pessoa física no PDF da nota: mascarado ou completo? | (a) Mascarado pela CX-RN-05. (b) Completo, como no documento | **(a)**, que é o padrão do projeto. Quem precisa do completo tem o XML | Trocar a função de máscara por formatação, numa linha |
| **P-03** | QR Code ou URL de consulta pública no PDF nacional? | (a) Fase 2, depois de ler na NT 008 o formato oficial. (b) Agora | **(a)**, para não inventar URL | Bloco novo no PDF, sem mudar o contrato |
| **P-04** | Mostrar os grupos IBS/CBS (RTC) da NFS-e nacional? | (a) Fase 2, junto com as tags oficiais da NT 004/NT 008. (b) Agora | **(a)**. As tags não foram confirmadas nesta spec (seção 4 do PO: nada sem fonte) | Bloco novo no PDF |
| **P-05** | O relatório deve seguir **todos** os filtros da tela (direção, participante, só com retenção) e o resumo deve somar prestadas com tomadas? | (a) Só empresa e período; total geral como soma aritmética, com as canceladas e as outras participações informativas. (b) Todos os filtros | **(a)**, que é o que o Tony pediu e mantém o "bate com os cards". Somar receita com despesa só faz sentido como conferência de volume | Com (b), o `Filter` vira parâmetro e o CA-NR-03 passa a valer só sem filtros. Retirar o total geral é uma linha a menos |
| **P-06** | Município: código IBGE ou nome? | (a) Código IBGE agora; nome numa fase 2, com a tabela oficial de municípios do IBGE versionada. (b) Nome já | **(a)**: não há tabela de municípios no Taxify hoje, e o nome do XML não vem em todos os layouts | Coluna troca de código para nome quando a tabela existir |
| (base do período) | O relatório usa a data de **emissão** (como a tela) e não a **competência** (como Retenções) | — | Emissão, para bater com a tela. Se o Tony preferir competência, o recorte troca de coluna (`nfse_competence`) e o CA-NR-03 deixa de valer | Uma condição na consulta e no título |

## Fontes

- [SE/CGNFS-e publica a Nota Técnica nº 008/2026 com regras para emissão do DANFSe (gov.br/nfse)](https://www.gov.br/nfse/pt-br/noticias/se-cgnfs-e-publica-nota-tecnica-no-008-2026-com-regras-para-emissao-do-danfse)
- [DANFSe: novos ajustes de leiaute e prorrogação do prazo para adequação (gov.br/nfse)](https://www.gov.br/nfse/pt-br/noticias/danfse-novos-ajustes-de-leiaute-e-prorrogacao-do-prazo-para-adequacao)
- [NT 008 SE/CGNFS-e, DANFSe v1.03 (PDF)](https://www.gov.br/nfse/pt-br/biblioteca/documentacao-tecnica/rtc/nt-008-se-cgnfse-danfse-v1-03.pdf)
- [Manual Contribuintes API ADN SNNFS-e v1.2, 09/12/2026 (PDF)](https://www.gov.br/nfse/pt-br/biblioteca/documentacao-tecnica/documentacao-atual/manual-contribuintes-api-adn-snnfse-v1-2-20261209.pdf/@@display-file/file)
- Swagger da API de contribuintes: `https://adn.nfse.gov.br/contribuintes/docs/index.html` (exige TLS mútuo; D-NP-01)

**D-NP-02, resultado (revisão de 30/12/2026).** Sem acesso à documentação do leiaute, o PDF passou a mostrar **só as tags que o `NfseXml` já lê**. Ficam para a **fase 2**, após confirmar no leiaute vigente com fonte: nacional `nDPS`/`serie`, `IM`, `enderNac`/`end` (e subtags), `interm` e `xInfComp`; ABRASF `InscricaoMunicipal`, endereço (`Endereco` interno, `Numero`, `Complemento`, `Bairro`, `Uf`, `Cep`) e `OutrasInformacoes`. Do endereço ABRASF fica só o `CodigoMunicipio` do prestador. As linhas correspondentes das tabelas 5.1 e 5.2 valem para a fase 2.
