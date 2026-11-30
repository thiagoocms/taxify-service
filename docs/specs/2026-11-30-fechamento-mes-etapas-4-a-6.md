# Fechamento do mês, etapas 4 a 6: guia, declarações e entrega ao cliente (discovery + spec em fases)

> Pedido do Tony em 30/11/2026: "queria que só o Taxify fosse necessário para apoiar pequenos escritórios a fechar o mês".
> As etapas 1 (capturar), 2 (conferir) e 3 (apurar) já existem em parte. A etapa 3 fiel (Simples com segregação de
> ST/monofásico, fator R e NFS-e na receita) é **outro item** e é pré-requisito de várias fases daqui.
> Prefixo das regras: `FM-` (Fechamento do Mês).

## 0. Status e decisões

| Fase | O que entrega | Status | Depende de |
|---|---|---|---|
| **F1. Painel do fechamento e calendário de obrigações** | Por empresa e mês: obrigações que se aplicam, prazo, situação, e a "ficha de digitação" com os valores que o Taxify já tem (PGDAS-D/DAS em prévia, DARFs de retenção, DAE da Fronteira, PIS/COFINS do Presumido). Lembrete de prazo como pendência | **Backend implementado** na branch `feature/fechamento-mes-f1`; contrato final em [2026-11-30-fechamento-mes-f1-contrato-api.md](2026-11-30-fechamento-mes-f1-contrato-api.md). Frontend pendente. Nasce desligada. **Na fila de dev logo após a completude** (decisão do Tony de 30/11) | Nada bloqueia o dev. **Ligar** depende do time Fiscal da CS Hub confirmar o catálogo (P-FM-01 decidida) e do ok do Tony na P-FM-02 (feriados, sem resposta) |
| F2. Acessórias: leitura das entregas | Para quem usa o Acessórias, o painel mostra a situação da entrega lá (prazo, entregue, guia lida pelo cliente) ao lado da situação fiscal | Em especificação (seção 5) | P-FM-06 |
| F3. SERPRO Integra Contador: só consultas | Importa o PGDAS-D transmitido, o extrato do DAS e os pagamentos; compara o declarado com as notas capturadas | Em especificação (seção 5) | **Bloqueiam:** P-FM-07 (modelo de contratação/certificado), P-FM-08 (LGPD). D-FM-01 |
| F4. Entrega ao cliente | PDF do DAS (pela API) + resumo do mês do Taxify, enviados pelo canal escolhido | Em especificação (seção 5). Canal decidido (P-FM-10): Acessórias para a CS Hub, e-mail com link para os outros escritórios | SES fora do sandbox para e-mail. F3 para o DAS. P-FM-08 |
| F5. Transmissão do PGDAS-D pelo Taxify | Declarar e emitir o DAS pela API, com confirmação humana por empresa | Em avaliação. **Decidido que haverá** (P-FM-09) | Etapa 3 fiel + 2 meses de paralelo; F3 |

Recomendação de ordem para o pequeno escritório do Simples: **F1 → F3 → F4 → F2 → F5**. A F2 sobe para segundo lugar
se o Tony quiser priorizar a CS Hub, que já usa o Acessórias (P-FM-06).

O que **não** muda: nenhuma decisão anterior é reaberta. A F3 e a F4 levam dado de empresa cliente a serviço externo
(SERPRO, Acessórias, SES), o que exige decisão do Tony (seção 3, LGPD) e atualização da política de privacidade.

## 1. Problema e objetivo

Hoje, depois de conferir e apurar no Taxify, o analista sai do sistema para:
1. digitar a receita no PGDAS-D (portal do Simples), emitir o DAS e baixar o PDF;
2. emitir DARF (retenções, Presumido) no Sicalc/DCTFWeb e o DAE da Fronteira no e-Fisco;
3. lembrar quais declarações cada empresa entrega no mês (DeSTDA, DCTFWeb, EFD-Reinf...) e o prazo de cada uma, numa
   planilha ou no Acessórias;
4. mandar a guia e o resumo ao cliente (Acessórias, e-mail, WhatsApp).

O pequeno escritório que assina o Taxify não tem o Acessórias nem um sistema contábil grande. Para ele, o Taxify só
substitui a planilha se cobrir a parte final do mês.

**Objetivo:** o analista fecha o mês de uma empresa olhando uma tela só: o que falta fazer, até quando, e os valores
prontos para digitar, com a memória de cálculo e a fonte da regra. Depois (F3 a F5), o Taxify confere o que foi
declarado, busca a guia e entrega ao cliente.

**Como medir (F1):**
- % das empresas ativas com todas as obrigações do mês em `DONE` até o prazo (meta no paralelo: igual à planilha);
- obrigações vencidas sem baixa por mês (deve cair);
- tempo médio do fechamento por empresa, medido pelo Fiscal da CS Hub em 2 meses de paralelo (antes × depois);
- em SaaS: escritórios em teste que marcaram ao menos 10 obrigações (sinal de uso para conversão).

## 2. O que já existe (reaproveitar)

| Item | Onde | Uso aqui |
|---|---|---|
| Apuração do mês (Simples por anexo, RBT12, Presumido, Real; cache da lista) | `service/assessment/TaxAssessmentService`, spec [apuração](2026-11-26-apuracao-do-mes.md) | Valores da ficha de digitação (prévia). Limitações: sem ST/monofásico, sem fator R, NFS-e fora da receita (P-02 da apuração) |
| Fechamento e "guia registrada" à mão (`guide_issued`, `guide_amount`, `guide_due_date`) | `domain/assessment/FiscalPeriodClosing`, V20 | Continua sendo o registro do DAS/DARF principal; o painel lê |
| Retenções a recolher/compensar, com DARF 1708/5952 e vencimento dia 20 (antecipa no fim de semana) | `service/retention/RetentionCalculator` (RN-08/09 da spec [retenções](2026-11-26-retencoes.md)) | Bloco "retenções" da ficha; ISS retido do Simples ("informar no PGDAS-D") |
| Extrato do e-Fisco: ICMS a recolher, pago, vencimento; valor da guia ajustada | `domain/fronteira/EfiscoExtract` (`dueDate`, `icmsARecolher`, `icmsPago`), spec [Fronteira](2026-11-26-fronteira-pe-efisco.md) | Bloco "DAE da Fronteira" e prazo vindo do extrato |
| Pendências com tipos e severidade; aviso de pendência alta por e-mail | `enumerated/PendencyType`, spec [pendências](2026-11-26-pendencias.md), [avisos](2026-11-27-senha-e-avisos-de-pendencia.md) | Tipos novos de prazo |
| Integração Acessórias (token por escritório, `companies/ListAll`, `users/ListAll`, Feign) | `integration/acessorias/*`, spec [integrações](2026-11-26-integracoes-do-escritorio.md) | F2/F4 reaproveitam cliente e token |
| Certificado A1 cifrado (`SecretCipher`), e-CPF do contador | specs de captura e plataforma | F3: guardar o e-CNPJ do escritório do mesmo jeito |
| E-mail pelo SES com allowlist e intervalo (`TAXIFY_MAIL_*`) | `integration/mail/GuardedMailSender` | F4 (só fora do sandbox) |
| Somente leitura do escritório bloqueado | `security/FirmAccessInterceptor` (403 `error.firm.access.blocked`) | Toda escrita nova respeita |
| Feature flags por escritório | spec [rollout MVP](2026-11-29-rollout-funcionalidades-mvp.md) | Liberar F1 por escritório no paralelo |
| Cadastro: `uf`, `addressCityCode`, IEs, regime por mês | `domain/company/Company`, `company_tax_regimes` | Aplicabilidade das obrigações |

**Não existe hoje** (procurado por `reinf|dctf|pgdas|destda|defis|DAE|serpro|holiday|feriado` no backend): nenhum
catálogo de obrigações, nenhuma tabela de feriados (só a regra de fim de semana em `RetentionCalculator`), nenhuma
integração com o SERPRO, nenhum envio ao cliente.

## 3. Discovery

### 3.1 Etapa 4: guias

| Guia | Regime | O que o Taxify tem | Emissão automática possível? | Recomendação |
|---|---|---|---|---|
| **DAS (Simples)** | Simples | Prévia por anexo (sem ST/monofásico/fator R) | Sim, pelo Integra Contador: `PGDASD/GERARDAS12` gera o DAS de um período **já declarado**; `TRANSDECLARACAO11` entrega a declaração [catálogo SERPRO] | F1: mostrar a prévia para digitar, com aviso. F3: buscar declaração/extrato. F4: buscar o PDF do DAS depois que o analista declarou. F5: declarar pelo Taxify |
| **DAS-MEI** | MEI | Só alerta de limite | Sim: `PGMEI/GERARDASPDF21` | Fora desta spec (MEI à parte); candidato barato para depois da F3 |
| **DARF retenções** (IRRF 1708, PIS/COFINS/CSLL 5952) | Todos (tomador) | Valores, natureza e vencimento já calculados | Não pelo Integra Contador fora da DCTFWeb; Sicalc é manual | F1: totais por código e vencimento para digitar |
| **DARF Presumido** (PIS 8109, COFINS 2172 mensais; IRPJ 2089, CSLL 2372 trimestrais) | Presumido | Prévia mensal (o adicional do IRPJ é mensal hoje, P-04 da apuração) | Desde 2025 o débito é declarado na DCTFWeb/MIT e o DARF sai da DCTFWeb; API: `MIT/ENCAPURACAO314`, `DCTFWEB/GERARGUIA31` | F1: PIS/COFINS do mês para digitar no MIT. IRPJ/CSLL só depois de P-FM-13. Emissão pela API fica fora |
| **DAE PE: Fronteira (ICMS antecipado)** | Todos com IE em PE | Extrato do e-Fisco com valor, vencimento, pago; guia ajustada | Não há API pública conhecida. A emissão é no portal e-Fisco (Telesefaz: "Portal de Atendimento → Acesso Rápido → DAE"). O material cita o código **058-2** para o ICMS antecipado e vencimento "dia 28 (ou 26 em fevereiro)" [Telesefaz SEFAZ-PE], a validar pelo Fiscal | F1: valor do extrato, vencimento do extrato, situação pago/aberto e o valor da guia ajustada. **Não** automatizar a emissão no e-Fisco (risco de bloqueio do e-CPF) |
| **DAE PE: DIFAL / antecipação do Simples** | Simples com IE | Cálculo de DIFAL de uso e consumo dentro da Fronteira (pergunta 5 em aberto naquela spec) | Não | Fora da F1. O material cita LC 123/2006, art. 13, §1º, XIII, "g" e "h" como base da cobrança fora do DAS, a validar pelo Fiscal. Código de receita do DAE não confirmado (P-FM-14) |
| **DAE PE: ICMS normal** | Regime normal de ICMS | Nada (o Taxify não apura ICMS normal) | Não | Fora do escopo |
| **ISS Recife** | Fora do Simples, ou Simples acima do sublimite / retido | Retenção de ISS lida das NFS-e | Não | Fora da F1 até P-FM-05 |

**Integra Contador (SERPRO)**, resumo do que foi apurado:
- **O que é:** APIs pagas da Receita/SERPRO para escritórios e software houses. Serviços relevantes (catálogo oficial do
  SERPRO): `PGDASD` (TRANSDECLARACAO11 entregar; GERARDAS12 gerar DAS; CONSDECLARACAO13, CONSULTIMADECREC14,
  CONSDECREC15, CONSEXTRATO16 consultar; GERARDASAVULSO19), `PGMEI`, `DEFIS`, `DCTFWEB` (GERARGUIA31,
  TRANSDECLARACAO310, consultas), `MIT` (ENCAPURACAO314, consultas), `PROCURACOES/OBTERPROCURACAO41`, `CAIXAPOSTAL`,
  `SITFIS`, `PAGTOWEB/PAGAMENTOS71`.
- **Acesso:** certificado **e-CNPJ** do contratante. Dois modelos: (a) o escritório contrata e usa o próprio e-CNPJ, com
  autorização de acesso de cada cliente no e-CAC; (b) a software house usa o e-CNPJ dela mais um **Termo de
  Autorização** assinado eletronicamente pelo procurador (o escritório) ["Autenticar Procurador", material de
  fornecedores; a confirmar na documentação oficial, D-FM-01].
- **Procuração → autorização de acesso:** material de terceiros afirma que, desde 05/12/2025, a procuração eletrônica
  do e-CAC foi substituída pela "autorização de acesso", que só vale depois que o representante confirma (prazo de 30
  dias), com validade de até 5 anos e limite de 20 autorizações ativas por CPF (por isso recomenda autorizar o CNPJ do
  escritório) [e-Auditoria; Receita: guia "Autorizações de acesso"]. A validar (D-FM-01).
- **Custo:** cobrado por chamada, pago ao SERPRO, por faixa de consumo mensal (quanto maior o volume, menor o preço
  unitário). Valores da **faixa 1** citados por um fornecedor (não oficial, data não informada): entregar declaração
  R$ 0,40; emitir guia R$ 0,32; consultar R$ 0,24 [Domínio]. Tabela oficial só na Loja SERPRO (acesso bloqueado à
  ferramenta, D-FM-01).
- **Conta de custo (faixa 1, a confirmar):**

| Uso por empresa/mês | Chamadas | Custo | 300 empresas | 5.000 empresas |
|---|---|---|---|---|
| F3: última declaração + extrato do DAS + pagamentos | 3 consultas | 3 × 0,24 = R$ 0,72 | R$ 216,00 | R$ 3.600,00 (menos nas faixas maiores) |
| F4: gerar o PDF do DAS | 1 emissão | R$ 0,32 | R$ 96,00 | R$ 1.600,00 |
| F5: declarar + gerar DAS + consultar recibo | 1 + 1 + 1 | 0,40 + 0,32 + 0,24 = R$ 0,96 | R$ 288,00 | R$ 4.800,00 |

  Procuração: 1 consulta por empresa a cada 30 dias (cache), R$ 0,24. Retificação e reprocessamento custam de novo,
  então toda chamada de escrita precisa de idempotência (F5).
- **Alternativa sem SERPRO:** só mostrar os valores para digitar (F1). Custo zero, sem procuração, sem risco de
  transmissão; o ganho é menor (o analista ainda digita e baixa o PDF).

### 3.2 Etapa 5: declarações (empresas de PE / Recife)

Legenda da recomendação: **Lembrar** = só prazo no calendário; **Conferir** = o Taxify compara o que foi declarado com
o que capturou; **Preparar** = valores prontos para digitar; **Gerar** = arquivo ou transmissão pelo Taxify.

| Declaração | Quem é obrigado | Prazo | Fonte (situação) | O que o Taxify tem | O que falta | Recomendação |
|---|---|---|---|---|---|---|
| **PGDAS-D** | ME/EPP do Simples (não MEI), mesmo sem receita | Mensal, até o dia 20 do mês seguinte (mesmo prazo do DAS) | Res. CGSN 140/2018, art. 38 (declaração) e art. 40 (pagamento até o dia 20) — citados por material de terceiros; **a validar no texto consolidado** (P-FM-15). Regra de dia não útil não confirmada | Receita de NF-e/NFC-e por anexo, RBT12, ISS retido (retenções) | NFS-e na receita, segregação ST/monofásico/retido por município, fator R, receita sem nota (etapa 3) | F1 Preparar (prévia) + Lembrar; F3 Conferir; F5 Gerar |
| **Informação anual do Simples (ex-DEFIS)** | ME/EPP do Simples | DEFIS do ano-calendário 2025 venceu em 31/03/2026. As informações de 2026 passam a ser prestadas **no próprio PGDAS-D**, de janeiro a março de 2027 | Res. CGSN 190/2026 (revoga o art. 72 e cria o art. 38-B da Res. 140) — **fonte jornalística, a validar** (P-FM-16) | Nada útil (pede empregados, sócios, lucros, caixa, estoque) | Tudo | Lembrar |
| **DeSTDA** (SEDIF-SN) | Simples contribuinte de ICMS em PE, com ST, antecipação ou DIFAL | Mensal, até o dia 28 do mês seguinte; dia não útil → 1º dia útil seguinte | Ajuste SINIEF 12/2015, cláusula 11ª, redação do Ajuste SINIEF 15/2016; página "Prazos de transmissão do SEDIF-SN" da SEFAZ-PE (**confirmada**). Exclusões (MEI, impedidos de recolher ICMS no Simples) só num FAQ de outro estado (P-FM-04). Transmissão exige contador vinculado na SEFAZ-PE [Telesefaz] | Antecipação (extrato e-Fisco), ICMS-ST das entradas, DIFAL de uso e consumo (prévia) | ST como substituto nas saídas, layout SEDIF-SN | F1 Lembrar; depois Preparar (resumo por grupo). **Não** gerar o arquivo agora (G) |
| **EFD ICMS/IPI** | Regime normal de ICMS em PE desde 01/2020 (substituiu SEF/eDoc/RI) | Mensal, "mesmos prazos do SEF" | Decreto PE 44.650/2017, Portaria SF 126/2018, página SEFAZ-PE "Adesão de Pernambuco à EFD-ICMS/IPI" (confirmada para o regime normal). **Simples: a página não trata**; prazo do SEF não confirmado (P-FM-03) | Notas de entrada e saída | Inventário, apuração de ICMS/IPI, ajustes, CIAP | Lembrar (só regime normal, depois de P-FM-03). Gerar: **não recomendo** (G, é produto de escrita fiscal) |
| **EFD-Reinf** | Quem tem retenção na fonte de INSS (R-2010 tomador, R-2020 prestador) ou IRRF/PIS/COFINS/CSLL (série R-4000), entre outros | Mensal; prazo **não confirmado** nesta pesquisa (P-FM-15) | IN RFB que rege a Reinf, a validar | Retenções lidas de NFS-e e NF-e, natureza tomador/prestador, por documento | Cessão de mão de obra × empreitada, CNO, eventos de folha | F1 Lembrar + Preparar (totais por tributo, já existe na tela de retenções). Gerar eventos: não agora |
| **DCTFWeb** (+ MIT para débitos que eram da DCTF) | Quem tem débito previdenciário/retenções (eSocial, Reinf); desde 2025 também os tributos antes declarados na DCTF (Presumido: PIS, COFINS, IRPJ, CSLL pelo MIT) | Mensal, até o último dia útil do mês seguinte | IN RFB 2.237/2024, art. 6º, redação da IN RFB 2.248/2025 — citada por material de terceiros, **a validar** | Prévia de PIS/COFINS do Presumido; retenções | Folha (eSocial), IRPJ/CSLL trimestrais fiéis | F1 Lembrar + Preparar (PIS/COFINS); F3 Conferir (consultas DCTFWEB/MIT) depois |
| **NFS-e / ISS Recife** | Prestadores estabelecidos no Recife | Recife aderiu ao Emissor Nacional (Portaria SEFIN 12/2026, DOM 30/04/2026); material cita a DPS "até o dia 10 do mês seguinte" — não confirmado no texto | Portaria SEFIN 12/2026 (PDF não legível pela ferramenta) | NFS-e prestadas e tomadas pelo ADN | Prazo e vencimento do ISS | Lembrar, só depois de P-FM-05 |
| **DSR-e (serviços recebidos, Recife)** | PJ estabelecida no Recife, tomadora/intermediária, inclusive isenta e imune; NFS-e emitidas no portal da Prefeitura não entram | Mensal; prazo **não encontrado** | Decreto Recife 28.048/2014; se continua com o Emissor Nacional não está claro (P-FM-05) | NFS-e tomadas pelo ADN | Prazo, regra pós-adesão | Lembrar depois de P-FM-05; Conferir (tomadas × declaradas) é candidato futuro |
| **MEI: DAS-MEI e DASN-SIMEI** | MEI | DAS-MEI mensal; DASN-SIMEI anual | Não pesquisado a fundo (MEI à parte) | Alerta de limite | — | Fora desta spec |

### 3.3 Etapa 6: entrega ao cliente e controle de prazos

| Opção | Como | Ganho | Custo/risco | Para quem |
|---|---|---|---|---|
| **A. Acessórias** | API pública (Bearer do escritório, 100 req/min, 429 sem corpo). Leitura: `GET /deliveries/{CNPJ}` com `DtInitial/DtFinal` (máx. 31 dias) devolve por entrega: nome, prazo (`EntDtPrazo`), entrega (`EntDtEntrega`), `Status`, **`EntGuiaLida`** (o cliente leu a guia), responsável; `ListAll` só com `DtLastDH` de hoje/ontem. Escrita: **`POST /econtinuo`** recebe um PDF (multipart `arquivo`), o robô identifica a guia e a entrega correspondente ("Entrega processada com sucesso! [GPS ...]") ou erra ("Entrega [...] inexistente [Comp. ...]"). Não há endpoint para dar baixa nem para enviar resumo; `POST /requests` aceita anexos (até 10 arquivos, 30 MB) [documentação da API Acessórias] | A CS Hub já usa: o cliente já recebe guias por lá; "guia lida" pronta; zero e-mail nosso | Só serve a quem tem Acessórias (minoria dos pequenos). O comportamento do e-Contínuo (baixa? envio ao cliente? tipos de guia reconhecidos?) **não está documentado** (D-FM-02). Dado do cliente vai ao Acessórias (já vai hoje, pelo uso da CS Hub) | CS Hub e escritórios que usam Acessórias |
| **B. E-mail (SES)** | Aviso curto com link para baixar a guia/resumo numa página com token de uso limitado; **sem anexo**, sem CNPJ e sem valor no corpo | Serve a todos os escritórios | SES em sandbox (allowlist e teto diário) → só depois do acesso de produção; entregabilidade; LGPD do link | Pequenos escritórios sem Acessórias |
| **C. Portal do cliente no Taxify** | Usuário "cliente final" vê guias, resumo e prazos | Fideliza; base para "cliente do cliente" (discovery de rollout) | G: novo tipo de usuário, convite, isolamento por empresa, termos, suporte | Fase futura |
| **D. WhatsApp** | API oficial (Business), modelos aprovados, cobrança por conversa | Canal preferido do pequeno cliente | Custo por mensagem, aprovação de modelos, número verificado, LGPD | Fora por agora |

**Controle de prazos/obrigações por empresa:** fica no Taxify (F1), porque o pequeno escritório não tem onde controlar.
Para quem tem Acessórias, o Taxify **lê** o Acessórias (F2) e não duplica o cadastro de prazos lá.

### 3.4 Riscos transversais

| Risco | Onde | Mitigação |
|---|---|---|
| Prazo errado no calendário (multa para o cliente) | F1 | Obrigação só aparece para o escritório depois de **confirmada pelo Fiscal** com fonte; paralelo de 2 meses com a planilha/Acessórias; texto "confira no portal oficial" |
| Prévia tratada como valor oficial | F1 | Rótulo "Prévia" e avisos fixos das limitações; bloco PGDAS-D só vira "pronto" depois da etapa 3 |
| Responsabilidade pela transmissão | F5 | Nunca automática; confirmação por empresa com resumo; trilha; termos de uso; comparação com a prévia antes de transmitir |
| Custo SERPRO sem controle | F3–F5 | Teto mensal por escritório (variável), contador de chamadas, cache, sem retry cego; repasse no plano |
| Certificado e-CNPJ do escritório | F3–F5 | Cifrado como o A1; uso só no backend; alerta de vencimento (pendência existente de certificado) |
| Autorização de acesso faltando | F3–F5 | Consulta `OBTERPROCURACAO41` com cache e situação "sem autorização" por empresa, sem chamar o serviço principal |
| LGPD / sigilo | F2–F4 | Decisão do Tony, política de privacidade, logs só com ids e contagens, sem texto cru do provedor |
| Duas instâncias | F2–F5 | Reserva atômica por (empresa, período, operação) como no NSU; idempotência por chave |

## 4. Fase 1: painel do fechamento e calendário de obrigações (pronta para implementar)

### 4.1 Usuários e cenário

| Perfil | O que faz | Frequência |
|---|---|---|
| FISCAL (EMPLOYEE/USER com `TAX_ASSESSMENT_VIEW`) | Abre o painel do mês da **sua carteira**, vê o que vence, abre a ficha da empresa, digita no portal oficial | Diária na 2ª e 3ª semana do mês |
| FISCAL com `TAX_ASSESSMENT_CLOSE` | Marca obrigação como feita, não se aplica, informa valor | Idem |
| ADMIN | Tudo acima para o escritório inteiro; liga/desliga obrigação por empresa | Implantação e exceções |
| Plataforma (`@PlatformAdminOnly`) | Mantém o **catálogo** de obrigações e os **feriados** (dado público, não é dado de cliente) | Quando muda norma; feriados uma vez por ano |
| Escritório bloqueado | Vê o painel e a ficha; não marca nada (403 `error.firm.access.blocked`) | — |
| Escritório em teste | Usa normalmente (P-FM-12) | — |

### 4.2 Histórias

- H1. Como FISCAL, quero ver no início do mês a lista das empresas da minha carteira com as obrigações do mês e o prazo de cada uma, para planejar o fechamento sem planilha.
- H2. Como FISCAL, quero abrir a ficha de uma empresa e ver os valores que o Taxify já tem (prévia do DAS, DARFs de retenção, DAE da Fronteira, PIS/COFINS do Presumido) com a memória e a fonte, para digitar no portal oficial.
- H3. Como FISCAL, quero marcar uma obrigação como feita (com o valor da guia, se houver), para controlar o andamento.
- H4. Como FISCAL, quero receber uma pendência quando uma obrigação está perto de vencer ou venceu sem baixa, para não perder prazo.
- H5. Como ADMIN, quero dizer que uma obrigação não se aplica a uma empresa (ou se aplica sempre), para tratar exceções do cadastro.
- H6. Como plataforma, quero cadastrar cada obrigação com a regra de prazo, a fonte e a vigência, e só liberar depois de confirmada pelo Fiscal, para que nenhum prazo apareça sem fonte.

### 4.3 Regras de negócio

**Catálogo**

**FM-RN-01. Catálogo global e versionado.** Uma obrigação (`obligation_types`) tem: `code` (único por versão), nome,
tipo (`DECLARATION`, `PAYMENT`), periodicidade (`MONTHLY`, `QUARTERLY`, `ANNUAL`), regra de prazo (FM-RN-04),
aplicabilidade (FM-RN-02), `revenue_code` (código de receita, opcional, só exibição), `source_reference` (norma e
artigo, obrigatório), `source_url` (opcional), `valid_from` (competência inicial, obrigatório), `valid_to` (opcional),
`status` (`DRAFT`, `CONFIRMED`, `RETIRED`), `confirmed_by`, `confirmed_at`. Mudar regra, aplicabilidade ou código de
uma obrigação `CONFIRMED` cria **nova versão** (`version + 1`, `DRAFT`); a anterior continua valendo até a nova ser
confirmada e ganha `valid_to` = competência anterior ao `valid_from` da nova.

**FM-RN-02. Aplicabilidade pelo cadastro.** Uma obrigação se aplica à empresa na competência quando todos os filtros
preenchidos batem:
- `regimes`: conjunto de `TaxRegimeType`; vale o regime **da competência** (mesma regra da apuração, RN-07, via
  `CompanyTaxRegimeService`, em lote);
- `uf`: UF da empresa (`company.uf`);
- `city_code`: `company.addressCityCode` (IBGE);
- `requires_state_registration_uf`: a empresa tem IE ativa nessa UF;
- `default_mode`: `AUTO` (segue os filtros) ou `OPT_IN` (só com ajuste por empresa, FM-RN-03). Obrigações que dependem
  de fato do mês que o Taxify não sabe com segurança (DCTFWeb do Simples, EFD-Reinf) nascem `OPT_IN`.
Empresa inativa (`active = false`) ou excluída não entra. Sem regime na competência: só entram obrigações sem filtro de
regime, e a linha mostra o alerta `REGIME_MISSING` (já existente).

**FM-RN-03. Ajuste por empresa** (`company_obligation_settings`): `ALWAYS` (entra mesmo fora dos filtros), `NEVER`
(não entra) ou ausência (segue FM-RN-02). Só ADMIN grava. Vale a partir da competência informada (`from_competence`),
sem efeito retroativo sobre linhas já marcadas.

**FM-RN-04. Prazo.** Calculado em `America/Recife`, só com datas (`LocalDate`):
1. Competência `C` (mês). Para `QUARTERLY`, a obrigação só existe nos meses de fim de trimestre (mar, jun, set, dez) e
   `C` é o último mês do trimestre. Para `ANNUAL`, existe só em `annual_month` e `C` é dezembro do ano anterior.
2. Mês do prazo `M = C + due_month_offset` (ex.: 1 = mês seguinte).
3. Tipo de regra:
   - `FIXED_DAY`: dia `due_day` de `M` (se `M` tem menos dias, último dia do mês);
   - `LAST_BUSINESS_DAY`: último dia útil de `M`;
   - `FROM_SOURCE`: prazo vindo do dado (Fronteira: `EfiscoExtract.dueDate` da competência; sem extrato, "sem prazo").
4. Dia não útil (sábado, domingo ou feriado de FM-RN-05 com escopo aplicável) só em `FIXED_DAY`, conforme
   `non_business_day_rule`: `NEXT` (primeiro dia útil seguinte), `PREVIOUS` (último dia útil anterior) ou `NONE`.
A regra de cada obrigação é dado do catálogo com fonte; **o código não traz prazo fixo**.

**FM-RN-05. Feriados.** Tabela `calendar_holidays` (data, escopo `NATIONAL` / `UF` / `CITY`, `uf`, `city_code`, nome,
fonte). Para uma empresa valem os nacionais, os da UF dela e os do município dela. Começa **vazia**; enquanto estiver
vazia para o ano do prazo, a ficha mostra "Feriados de AAAA não cadastrados: prazo considera só fim de semana"
(P-FM-02).

**Situação e marcações**

**FM-RN-06. Linha calculada na hora, marcação gravada.** O painel calcula as obrigações aplicáveis na consulta (sem
rotina que pré-gera linhas). Só a marcação do usuário é gravada em `company_obligations`, chave única
`(company_id, obligation_type_id, competence)`; a linha guarda a `obligation_version` e o `due_date` vistos na hora da
marcação (snapshot). **Prazo exibido (decisão do Tony,
30/11):** numa linha já marcada (`DONE` ou `NOT_APPLICABLE`) o painel e a ficha mostram o `due_date` do snapshot, não o
prazo recalculado pela versão vigente do catálogo; linha sem marcação mostra o prazo da regra vigente. Marcar de novo
grava outro snapshot; desfazer a marcação (`PENDING`) volta ao prazo vigente.

**FM-RN-07. Situação exibida** (`status`), avaliada com a data de hoje em `America/Recife`:
- `DONE`, `NOT_APPLICABLE`: as gravadas pelo usuário;
- `NO_DEADLINE`: `FROM_SOURCE` sem dado (ex.: sem extrato do e-Fisco);
- sem marcação: `OVERDUE` se `hoje > due_date`; `DUE_SOON` se `due_date − hoje ≤ 3 dias úteis` (FM-RN-05); senão
  `PENDING`.
Para a Fronteira, se o extrato da competência tem `icmsPago ≥ icmsARecolher` e `icmsARecolher > 0`, a situação
sugerida é `PAID_AT_SOURCE` (pago segundo o extrato), sem gravar; o usuário ainda pode marcar `DONE`.

**FM-RN-08. Marcar.** `PUT` com `status ∈ {DONE, NOT_APPLICABLE, PENDING}` (`PENDING` apaga a marcação: a linha volta a
ser calculada), `amount` opcional (`BigDecimal`, ≥ 0, 2 casas, `HALF_UP`), `doneAt` opcional (data ≤ hoje; padrão hoje),
`notes` até 500 caracteres. Não marca competência futura (`C > mês atual`): 400 `error.obligation.competence.future`.
Concorrência: `version` otimista; conflito → 409 `error.obligation.conflict`. Duas instâncias: a chave única impede
linha duplicada; o perdedor do insert recebe 409 e o front relê.

**FM-RN-09. Relação com o fechamento existente.** Marcar `DONE` em uma obrigação `PAYMENT` com `revenue_code` do DAS do
Simples **não** altera `fiscal_period_closings.guide_*` na F1 (evita dois donos do mesmo dado). A ficha mostra os dois
lado a lado. Unificar é P-FM-17.

**Ficha de digitação (valores)**

**FM-RN-10. Bloco Simples (prévia do PGDAS-D/DAS).** Lê o detalhe da apuração da competência (`TaxAssessmentService`,
sem cache; snapshot se o mês está fechado) e mostra, por anexo: receita, alíquota efetiva, valor, faixa, RBT12 e a
memória já existente. Acrescenta o **ISS retido** das NFS-e prestadas no mês (retenções `A_COMPENSAR` de ISS: total e
quantidade de notas, link para a tela de retenções). Rótulo fixo: "Prévia pelas notas. Não considera ST/monofásico,
fator R, NFS-e na receita e receita sem nota. Confira antes de digitar no PGDAS-D." Nenhum valor novo é calculado aqui.

**FM-RN-11. Bloco retenções a recolher.** Total por código de DARF (1708; 5952) e o vencimento, exatamente como a tela
de retenções calcula hoje (RN-08/RN-09 da spec de retenções). INSS: total "informar na EFD-Reinf/DCTFWeb", sem DARF.

**FM-RN-12. Bloco Presumido.** PIS e COFINS do mês, base e alíquota da apuração (RN-13), com o `revenue_code` da
obrigação do catálogo, se confirmada. IRPJ e CSLL: **não mostrados** na F1 até P-FM-13 (a apuração atual calcula o
adicional por mês, P-04 da apuração).

**FM-RN-13. Bloco Fronteira PE** (empresa com IE em PE): do extrato da competência: ICMS a recolher, pago, vencimento,
número do extrato, valor da guia ajustada (já existente) e o link para a tela da Fronteira. Sem extrato: "Extrato do
e-Fisco não encontrado" e a prévia já existente.

**FM-RN-14. Memória e fonte.** Todo valor da ficha traz `origin` (`ASSESSMENT`, `RETENTIONS`, `EFISCO_EXTRACT`) e o
texto da memória que a origem já produz. Toda obrigação traz `sourceReference` do catálogo.

**Pendências e e-mail**

**FM-RN-15. Pendências novas.** `OBLIGATION_DUE_SOON` (MEDIA, "Obrigação perto do prazo") e `OBLIGATION_OVERDUE`
(MEDIA no paralelo, P-FM-11, "Obrigação vencida sem baixa"), uma por (empresa, obrigação, competência), geradas pelo
`PendencyFinder` para a competência atual e a anterior, com o mesmo limite `MAX_PER_TYPE` e só para escritórios com a
F1 ligada. Somem quando a linha vira `DONE`/`NOT_APPLICABLE`. Nenhum e-mail novo na F1.

**Plano e acesso**

**FM-RN-16. Acesso.** Leitura: `TAX_ASSESSMENT_VIEW`; marcar: `TAX_ASSESSMENT_CLOSE`; ajuste por empresa: ADMIN. Quem não
é ADMIN vê só a carteira (`TenantAccessService.filterAccessible`). Empresa de outro escritório ou fora da carteira:
**404** `error.company.not.found` (mesmo comportamento de `CompanyValidation.checkExist`). Catálogo e feriados: escrita
`@PlatformAdminOnly`; leitura do catálogo `CONFIRMED` para qualquer logado.

**FM-RN-17. Plano.** Novo serviço `MONTH_CLOSING` em `PlanServiceEnum` (P-FM-12). Sem o serviço: rotas da F1 respondem
404 `error.feature.not.available` e o menu some. Escritório bloqueado: leitura liberada, escrita 403
`error.firm.access.blocked` (interceptor existente), pendências deixam de ser geradas.

**FM-RN-18. Liga/desliga.** `TAXIFY_MONTH_CLOSING_ENABLED` (padrão `false`) é o teto; com a flag de rollout
(`MONTH_CLOSING_BOARD`) liberada por escritório no paralelo.

### 4.4 Contrato da API

Base `/taxify-service/api/v1`. Datas `AAAA-MM-DD`, competência `AAAA-MM`, dinheiro como string decimal com 2 casas.

| Método | Rota | Quem | Descrição |
|---|---|---|---|
| GET | `/fiscal/month-closing?competence=AAAA-MM` | `TAX_ASSESSMENT_VIEW` | Painel da carteira |
| GET | `/fiscal/month-closing/{companyId}?competence=` | `TAX_ASSESSMENT_VIEW` | Ficha da empresa |
| PUT | `/fiscal/month-closing/{companyId}/obligations/{obligationCode}?competence=` | `TAX_ASSESSMENT_CLOSE` | Marcar |
| GET / PUT | `/companies/{companyId}/obligation-settings` | GET `COMPANIES_VIEW`; PUT ADMIN | Ajuste por empresa |
| GET | `/obligation-types` | logado | Catálogo `CONFIRMED` vigente |
| GET / POST / PUT | `/platform/obligation-types`, `/platform/obligation-types/{id}` | `@PlatformAdminOnly` | Catálogo (todas as versões e status) |
| POST | `/platform/obligation-types/{id}/confirm` | `@PlatformAdminOnly` | `DRAFT` → `CONFIRMED` (grava `confirmed_by/at`) |
| GET / POST / DELETE | `/platform/holidays?year=` | `@PlatformAdminOnly` | Feriados |

**GET `/fiscal/month-closing`** — parâmetros: `competence` (padrão: mês anterior, igual à apuração), `status`
(lista: `OVERDUE,DUE_SOON,PENDING,DONE,NOT_APPLICABLE,NO_DEADLINE`), `obligationCode` (lista), `regime` (lista),
`search` (nome/CNPJ), `page` (0), `size` (20, máx. 100). Paginação **por empresa**. Ordenação: empresas com
`OVERDUE` primeiro, depois pelo menor `dueDate` não feito, depois nome.

```json
{
  "competence": "2026-11",
  "holidaysLoaded": false,
  "summary": { "companies": 42, "overdue": 3, "dueSoon": 7, "pending": 60, "done": 15, "notApplicable": 2, "noDeadline": 1 },
  "page": 0, "size": 20, "totalElements": 42,
  "content": [
    {
      "companyId": 101, "name": "Empresa Exemplo Ltda", "document": "11222333000181",
      "taxRegime": "SIMPLES_NACIONAL", "alerts": ["RBT12_PROPORTIONAL"],
      "closingStatus": "OPEN", "estimatedTotalTaxes": "2966.25",
      "obligations": [
        { "code": "PGDAS_D", "name": "PGDAS-D", "kind": "DECLARATION", "dueDate": "2026-12-21",
          "status": "PENDING", "amount": null, "markedBy": null, "markedAt": null }
      ]
    }
  ]
}
```

**GET `/fiscal/month-closing/{companyId}`**: cabeçalho da empresa, `obligations` (como acima, mais `sourceReference`,
`sourceUrl`, `revenueCode`, `dueRuleText` — ex.: "Dia 20 do mês seguinte; dia não útil: próximo dia útil" — e `notes`),
e `blocks`: `simples` | `retentions` | `presumido` | `fronteira`, cada um com `origin`, `label`, `lines[]`
(`description`, `base`, `rate`, `amount`, `memo`) e `warnings[]`. Bloco ausente = `null`.

**PUT marcar** — corpo `{ "status": "DONE", "amount": "1983.75", "doneAt": "2026-12-18", "notes": "…", "version": 3 }`;
resposta 200 com a obrigação atualizada.

**Codes de erro novos** (formato único `{timestamp, status, code, message, details}`):

| Status | Code | Mensagem (pt) |
|---|---|---|
| 400 | `error.obligation.competence.invalid` | "Competência inválida: use AAAA-MM." |
| 400 | `error.obligation.competence.future` | "Não é possível marcar uma obrigação de competência futura." |
| 400 | `error.obligation.status.invalid` | "Situação inválida para a obrigação." |
| 400 | `error.obligation.amount.invalid` | "Valor inválido: informe um número maior ou igual a zero, com até 2 casas." |
| 404 | `error.obligation.not.applicable` | "Esta obrigação não se aplica à empresa nesta competência." |
| 404 | `error.obligation.type.not.found` | "Obrigação não encontrada." |
| 409 | `error.obligation.conflict` | "A obrigação foi alterada por outra pessoa. Recarregue e tente de novo." (extra: `currentVersion`) |
| 400 | `error.obligation.type.source.required` | "Informe a fonte (norma e artigo) da obrigação." |
| 409 | `error.obligation.type.overlap` | "Já existe uma versão confirmada desta obrigação para essa vigência." |
| 404 | `error.feature.not.available` | "Funcionalidade não disponível no seu plano." (se já existir code equivalente, reaproveitar) |

### 4.5 Modelo de dados (migrations com número provisório; numerar no merge)

| Tabela | Colunas | Índices |
|---|---|---|
| `obligation_types` | `id`, `code` (40), `version`, `name` (120), `kind`, `periodicity`, `annual_month`, `due_rule` (`FIXED_DAY`/`LAST_BUSINESS_DAY`/`FROM_SOURCE`), `due_day`, `due_month_offset`, `non_business_day_rule`, `regimes` (CSV de enum), `uf` (2), `city_code` (7), `requires_state_registration_uf` (2), `default_mode`, `revenue_code` (20), `source_reference` (500, não nulo), `source_url` (500), `valid_from` (date), `valid_to` (date), `status`, `confirmed_by`, `confirmed_at`, auditoria | único `(code, version)`; `(status, valid_from)` |
| `calendar_holidays` | `id`, `holiday_date`, `scope`, `uf`, `city_code`, `name`, `source_reference`, auditoria | único `(holiday_date, scope, uf, city_code)` |
| `company_obligation_settings` | `id`, `accounting_firm_id`, `company_id`, `obligation_code`, `mode` (`ALWAYS`/`NEVER`), `from_competence`, auditoria | único `(company_id, obligation_code, from_competence)` |
| `company_obligations` | `id`, `accounting_firm_id`, `company_id`, `obligation_type_id`, `obligation_version`, `competence` (date, dia 1), `due_date`, `status`, `amount` (19,2), `done_at`, `notes` (500), `version` (otimista), auditoria | único `(company_id, obligation_type_id, competence)`; `(accounting_firm_id, competence, status)` |

Volume: só marcações. 5.000 empresas × ~6 obrigações × 12 meses ≈ 360 mil linhas/ano, com índice por escritório e
competência. **Sem seed** de obrigação nem de feriado na migration: o catálogo inicial é cadastrado pela plataforma
como `DRAFT` (lista proposta na seção 4.11), e só aparece ao escritório depois de `CONFIRMED`.

Desempenho do painel: 1 consulta de empresas paginadas; 1 de regimes em lote; 1 de IEs em lote; 1 de marcações
`IN (companyIds) AND competence = ?`; 1 de extratos e-Fisco da competência em lote; 1 de ajustes por empresa; total da
apuração pelo cache existente. Sem N+1. A ficha usa o detalhe da apuração (uma empresa).

### 4.6 Variáveis de ambiente

| Variável | Padrão | Quem liga |
|---|---|---|
| `TAXIFY_MONTH_CLOSING_ENABLED` | `false` | Tony, para o paralelo da CS Hub |
| `TAXIFY_MONTH_CLOSING_DUE_SOON_BUSINESS_DAYS` | `3` | — |

### 4.7 Logs

- `month-closing.board firm={} competence={} companies={} ms={}` (INFO).
- `month-closing.mark firm={} company={} obligation={} competence={} status={}` (INFO; ids e códigos, sem valor).
- `obligation-type.confirm id={} code={} version={} by={}` (INFO, login da plataforma).
- Nunca: CNPJ, nome, valores, notas.

### 4.8 Critérios de aceite

- **CA-01 (FM-RN-01, RN-16)** Dado uma obrigação `DRAFT`, quando um FISCAL abre o painel, então ela não aparece; quando a plataforma confirma, então aparece na próxima leitura.
- **CA-02 (FM-RN-02)** Dado `PGDAS_D` com `regimes = {SIMPLES_NACIONAL}`, quando a empresa é Simples em nov/2026 e Presumido em dez/2026, então a obrigação aparece em nov e não em dez.
- **CA-03 (FM-RN-02)** Dado `DESTDA_PE` com `requires_state_registration_uf = PE`, quando a empresa Simples de PE não tem IE, então a obrigação não aparece.
- **CA-04 (FM-RN-03)** Dado `DCTFWEB` com `default_mode = OPT_IN`, quando o ADMIN grava `ALWAYS` para a empresa a partir de 2026-11, então ela aparece em nov e dez e não em out.
- **CA-05 (FM-RN-04)** Dado `FIXED_DAY` 20, offset 1, `NEXT`, quando a competência é 2026-11, então o prazo é 21/12/2026 (20/12 é domingo).
- **CA-06 (FM-RN-04)** Dado `LAST_BUSINESS_DAY`, offset 1, quando a competência é 2026-12, então o prazo é 29/01/2027 (31/01 é domingo).
- **CA-07 (FM-RN-05)** Dado feriado nacional cadastrado em 21/12/2026 (fictício para o teste) e `NEXT`, quando a competência é 2026-11, então o prazo é 22/12/2026.
- **CA-08 (FM-RN-07)** Dado prazo 21/12/2026, quando hoje é 21/12/2026 23:59 em Recife (22/12 02:59 UTC), então a situação é `DUE_SOON`, e em 22/12/2026 00:00 Recife é `OVERDUE`.
- **CA-09 (FM-RN-07)** Dado extrato da competência com ICMS a recolher 500,00 e pago 500,00, quando abre a ficha, então a Fronteira aparece como `PAID_AT_SOURCE`.
- **CA-10 (FM-RN-08)** Dado dois usuários com a mesma `version`, quando os dois marcam, então um recebe 200 e o outro 409 `error.obligation.conflict` com `currentVersion`.
- **CA-11 (FM-RN-08)** Quando alguém marca competência 2027-01 em 30/11/2026, então recebe 400 `error.obligation.competence.future`.
- **CA-12 (FM-RN-10)** Dado a empresa do CT-06 da apuração, quando abre a ficha, então o bloco Simples traz DAS_I 1.983,75 e DAS_III 982,50 com as alíquotas e o aviso de prévia.
- **CA-13 (FM-RN-11)** Dado duas NFS-e tomadas com IRRF 15,00 e 30,00, quando abre a ficha de 2026-11, então o bloco retenções traz DARF 1708 = 45,00 com vencimento 18/12/2026.
- **CA-14 (FM-RN-12)** Dado empresa do Presumido, quando abre a ficha, então aparecem PIS e COFINS e não aparecem IRPJ nem CSLL.
- **CA-15 (FM-RN-15)** Dado `PGDAS_D` vencido sem marcação, quando o `PendencyFinder` roda, então existe uma pendência `OBLIGATION_OVERDUE`; quando o usuário marca `DONE`, então ela some na rodada seguinte.
- **CA-16 (FM-RN-16)** Dado um FISCAL do escritório A, quando pede a ficha de uma empresa do escritório B ou fora da sua carteira, então recebe 404.
- **CA-17 (FM-RN-17)** Dado escritório bloqueado, quando abre o painel, então recebe 200; quando marca, então recebe 403 `error.firm.access.blocked`.
- **CA-18 (FM-RN-18)** Dado `TAXIFY_MONTH_CLOSING_ENABLED=false`, quando qualquer rota da F1 é chamada, então responde 404 `error.feature.not.available` e o menu não aparece.
- **CA-19 (FM-RN-06)** Dado a obrigação marcada `DONE` com prazo 21/12/2026, quando a plataforma confirma nova versão com prazo diferente a partir de 2026-11, então a linha marcada mantém `due_date` 21/12/2026 e `obligation_version` antiga. O painel e a ficha continuam exibindo 21/12/2026 (snapshot) para a linha marcada, e uma linha sem marcação da mesma competência exibe o prazo da versão nova; desfeita a marcação, a linha exibe o prazo vigente (25/12/2026 se o dia da v2 for 25).

### 4.9 Casos de teste (dados fictícios; CNPJ 11.222.333/0001-81)

| # | Cenário | Conta | Esperado |
|---|---|---|---|
| CT-01 | `FIXED_DAY` 20, +1, `NEXT`, C = 2026-11 | 20/12/2026 = domingo → 21/12 (segunda) | 21/12/2026 |
| CT-02 | Mesma regra com `PREVIOUS` (como o DARF de retenção) | domingo → sexta 18/12 | 18/12/2026 (bate com `RetentionCalculator`) |
| CT-03 | `FIXED_DAY` 28, +1, `NEXT`, C = 2026-11 | 28/12/2026 = segunda | 28/12/2026 |
| CT-04 | `FIXED_DAY` 28, +1, `NEXT`, C = 2027-01 | 28/02/2027 = domingo → 01/03/2027 | 01/03/2027 (virada de mês) |
| CT-05 | `FIXED_DAY` 31, +1, C = 2027-01 | fevereiro tem 28 dias → 28/02 domingo → `NEXT` 01/03 | 01/03/2027 |
| CT-06 | `LAST_BUSINESS_DAY`, +1, C = 2026-12 | 31/01/2027 domingo, 30 sábado | 29/01/2027 (virada de ano) |
| CT-07 | `QUARTERLY`, C = 2026-11 | não é fim de trimestre | obrigação não aparece |
| CT-08 | `QUARTERLY` `LAST_BUSINESS_DAY` +1, C = 2026-12 | último dia útil de jan/2027 | 29/01/2027 |
| CT-09 | `FROM_SOURCE` Fronteira, extrato com vencimento 28/12/2026 | — | 28/12/2026; sem extrato `NO_DEADLINE` |
| CT-10 | Feriado `CITY` 2611606 (Recife) cadastrado só para o teste em 21/12/2026; empresa de outro município | feriado não vale | prazo 21/12/2026 |
| CT-11 | Mesmo feriado, empresa do município | 21/12 feriado → 22/12 | 22/12/2026 |
| CT-12 | DUE_SOON com 3 dias úteis: hoje 16/12/2026 (quarta), prazo 21/12 | dias úteis 17, 18, 21 = 3 | `DUE_SOON`; em 15/12 = 4 → `PENDING` |
| CT-13 | Marcar `amount` "1983.755" | 3 casas | 400 `error.obligation.amount.invalid` |
| CT-14 | Marcar `PENDING` numa linha `DONE` | apaga a marcação | volta a calculada (`DUE_SOON`/`OVERDUE`...) |
| CT-15 | Duas instâncias inserem a primeira marcação ao mesmo tempo | chave única | uma 200, outra 409; nenhuma linha duplicada |
| CT-16 | Retenções: IRRF 15,00 + 30,00; PCC 4,65 + 9,30 | soma | 1708 = 45,00; 5952 = 13,95; vencimento 18/12/2026 |
| CT-17 | Painel com 300 empresas, page size 100 | contagem de consultas | número de consultas constante (sem N+1) |
| CT-18 | Escritório A × B com o mesmo CNPJ? (não acontece: documento único) — teste com companyId de B | — | 404 |
| CT-19 | Empresa inativa | — | fora do painel |
| CT-20 | Regime nulo na competência | só obrigações sem filtro de regime | alerta `REGIME_MISSING` |

### 4.10 Tarefas

| Id | Agente | Tarefa | Depende |
|---|---|---|---|
| B-FM-01 | backend | Migrations das 4 tabelas, entidades, repositórios, enums (`ObligationKind`, `Periodicity`, `DueRule`, `NonBusinessDayRule`, `ObligationStatus`, `ObligationTypeStatus`) | — |
| B-FM-02 | backend | `DueDateCalculator` (FM-RN-04/05) puro, com testes CT-01 a CT-12 | B-FM-01 |
| B-FM-03 | backend | CRUD da plataforma (catálogo com versão e confirmação; feriados) e `GET /obligation-types` | B-FM-01 |
| B-FM-04 | backend | Aplicabilidade em lote (FM-RN-02/03) e `GET /fiscal/month-closing` com filtros, ordenação, paginação, resumo | B-FM-02 |
| B-FM-05 | backend | Ficha (`blocks`) reaproveitando apuração, retenções e extrato | B-FM-04 |
| B-FM-06 | backend | `PUT` marcar (otimista, chave única, futura), ajustes por empresa | B-FM-04 |
| B-FM-07 | backend | `PlanServiceEnum.MONTH_CLOSING`, flag de rollout, variável, pendências novas no `PendencyFinder` | B-FM-06 |
| F-FM-01 | frontend | Tela `/fechamento` (grupo "Apuração" do menu): cards do resumo, filtros, tabela por empresa com chips de situação e prazo, paginação | B-FM-04 (contrato já definido; pode começar com mock) |
| F-FM-02 | frontend | Ficha `/fechamento/:companyId`: obrigações com fonte e regra em texto, blocos com memória, aviso de prévia e de feriados não cadastrados, marcar (modal) com tratamento de 409 | B-FM-05/06 |
| F-FM-03 | frontend | Console da plataforma: catálogo (lista por status, editar cria versão, confirmar) e feriados por ano | B-FM-03 |
| F-FM-04 | frontend | Ajuste por empresa no cadastro da empresa (ADMIN) | B-FM-06 |
| Q-FM-01 | QA | CA-01 a CA-19 e CT-01 a CT-20, incluindo isolamento, bloqueado, fuso e virada de mês/ano | todas |
| Q-FM-02 | QA | Desempenho: 5.000 empresas fictícias, painel < 2 s por página de 100 | B-FM-04 |

### 4.11 Catálogo inicial proposto (cadastrar como `DRAFT`; o Fiscal confirma, P-FM-01)

| code | Regime / filtro | Regra proposta | Fonte proposta | Situação da fonte |
|---|---|---|---|---|
| `PGDAS_D` | Simples | FIXED_DAY 20, +1, NEXT (dia não útil a confirmar) | Res. CGSN 140/2018, arts. 38 e 40 | A validar no texto consolidado |
| `DAS_SN` | Simples | idem | Res. CGSN 140/2018, art. 40 | A validar |
| `DESTDA_PE` | Simples, IE em PE | FIXED_DAY 28, +1, NEXT | Ajuste SINIEF 12/2015 cl. 11ª (Ajuste SINIEF 15/2016); SEFAZ-PE "Prazos de transmissão do SEDIF-SN" | Confirmada (exclusões: P-FM-04) |
| `FRONTEIRA_PE` | IE em PE | FROM_SOURCE (extrato) | Extrato e-Fisco; Telesefaz (código 058-2) | Prazo vem do dado; código a validar |
| `DARF_RET_IRRF` / `DARF_RET_PCC` | Todos, `OPT_IN` | FIXED_DAY 20, +1, PREVIOUS (igual ao código de retenções) | A ser trazida pelo Fiscal (a regra atual do código não tem fonte na spec de retenções, P-05 dela) | A validar |
| `DCTFWEB` | Todos, `OPT_IN` (Presumido: AUTO) | LAST_BUSINESS_DAY, +1 | IN RFB 2.237/2024, art. 6º, red. IN RFB 2.248/2025 | A validar |
| `EFD_REINF` | `OPT_IN` | a definir | — | P-FM-15 |
| `INFO_ANUAL_SN` | Simples | ANNUAL, março de 2027, LAST_BUSINESS_DAY (a confirmar) | Res. CGSN 190/2026, art. 38-B | A validar (P-FM-16) |
| `EFD_ICMS_IPI_PE` | Regime normal de ICMS (cadastro a definir), IE em PE | a definir | Decreto PE 44.650/2017; Portaria SF 126/2018 | P-FM-03 |
| `DSR_E_RECIFE`, `ISS_RECIFE` | Município 2611606 | a definir | Decreto Recife 28.048/2014; Portaria SEFIN 12/2026 | P-FM-05 |

**Convenção do código de receita do Presumido (FM-RN-12):** a ficha só mostra o `revenue_code` de PIS e COFINS se o catálogo tiver uma obrigação `CONFIRMED` de código `DARF_PIS` / `DARF_COFINS` com `revenue_code` preenchido (o Fiscal cadastra com a norma). Sem ela, a linha sai sem código.

**Pergunta ao Fiscal (obrigação anual, ex.: `INFO_ANUAL_SN`):** o filtro de regime vale o do mês `annual_month` (como está implementado: a obrigação aparece na competência `annual_month` e usa o regime dessa competência) ou o do ano de referência (dezembro do ano anterior)? Confirmar antes de confirmar a obrigação anual.

## 5. Fases seguintes (em especificação; detalhar antes do dev)

### F2. Acessórias: leitura das entregas (esforço M)
- Rotina diária (cron Recife, `TAXIFY_ACESSORIAS_DELIVERIES_ENABLED=false`): `GET /deliveries/ListAll` com `DtLastDH` =
  ontem (páginas de 50) para o incremental; carga inicial por empresa (`/deliveries/{CNPJ}`, janela ≤ 31 dias) espaçada
  para ficar abaixo de 100 req/min (5.000 empresas ≈ 50 min). Lock por escritório (duas instâncias).
- Cache `acessorias_deliveries` (ids do Acessórias, nome da obrigação, prazo, entrega, status, `EntGuiaLida`), sem
  comentários e sem anexos.
- De-para escritório: "nome da obrigação no Acessórias" → `code` do catálogo. Sem de-para, a entrega aparece como
  "outras entregas" na ficha.
- Painel: coluna "Acessórias" ao lado da situação do Taxify; divergência (feito no Taxify e pendente lá, ou o contrário)
  vira filtro.
- Só leitura. Não grava nada no Acessórias.

### F3. SERPRO: só consultas (esforço M/G)
- Pré-requisitos: contrato na Loja SERPRO (modelo P-FM-07), e-CNPJ guardado cifrado, autorização de acesso de cada
  cliente, decisão de LGPD (P-FM-08), D-FM-01 lido.
- Por empresa do Simples e competência, sob demanda e numa rotina depois do dia 20 (Recife): `OBTERPROCURACAO41` (cache
  30 dias), `CONSULTIMADECREC14`, `CONSEXTRATO16`, `PAGAMENTOS71`. Guardar só os números estruturados (receita
  declarada por atividade, valor do DAS, número, pagamento), nunca o texto cru.
- Conferência "declarado × capturado": diferença de receita acima de tolerância (P) vira pendência. Antes da etapa 3, só
  informativo.
- Teto mensal de chamadas por escritório (`TAXIFY_SERPRO_MONTHLY_CALL_LIMIT`), contador por tipo, sem retry automático
  em erro de negócio. Tudo nasce desligado (`TAXIFY_SERPRO_ENABLED=false`).
- Serviço do plano novo `SERPRO_INTEGRATION`, fora do teste grátis (custo real).

### F4. Entrega ao cliente (esforço M)
- PDF do DAS: `GERARDAS12` para período já declarado (pelo analista no portal ou pela F5). Guardado no storage dos XMLs.
- Resumo do mês em PDF gerado pelo Taxify: receita, impostos com memória, guias e prazos, sem dados de outras empresas.
- Canal (P-FM-10, decidida): Acessórias `POST /econtinuo` para a CS Hub (depois do teste D-FM-02); e-mail com link de download com token para os outros escritórios
  (validade curta, uso registrado), sem anexo, sem CNPJ e sem valor no corpo; só com o SES fora do sandbox.
- Registro de envio por empresa e competência (quem, quando, canal, resultado), idempotente.

### F5. Transmissão do PGDAS-D (esforço G)
- Só depois da etapa 3 fiel e de 2 meses de paralelo em que a prévia bate com o PGDAS-D transmitido à mão (medido pela F3).
- Fluxo: o analista revisa, confirma empresa por empresa (sem transmissão em lote silenciosa); o Taxify chama
  `TRANSDECLARACAO11` e depois `GERARDAS12`; guarda recibo e número. Idempotência por (empresa, competência, hash da
  declaração). Retificação é ação separada, com motivo.
- Se a API tiver modo "calcular sem transmitir" / "comparar valores" (a confirmar em D-FM-01), usar antes de transmitir.
- Termos de uso: o escritório é o responsável pela declaração; o Taxify só executa o comando confirmado.

## 6. Riscos, pré-requisitos de go-live e fora do escopo

**Pré-requisitos de go-live da F1:** catálogo confirmado pelo time Fiscal da CS Hub (P-FM-01, decidida), começando
por PGDAS-D/DAS, DeSTDA e Fronteira; P-FM-02 decidida (opção b): feriados de 2026 e 2027
cadastrados; paralelo de 2 meses com a planilha/Acessórias na CS Hub; texto na tela "Os prazos são
apoio; confira no portal oficial".

**Pré-requisitos da F3/F4/F5:** contrato SERPRO, e-CNPJ, autorizações de acesso dos clientes, política de privacidade e
termos atualizados (SERPRO, Acessórias, links de download), SES fora do sandbox (para e-mail).

**Fora do escopo:** apuração fiel do Simples (etapa 3); geração de EFD ICMS/IPI, EFD-Reinf, DeSTDA ou DCTFWeb;
emissão de DAE no e-Fisco; ICMS normal; MEI (DAS-MEI, DASN-SIMEI); WhatsApp; portal do cliente; folha/eSocial.

## 7. Diligências (não são perguntas ao Tony)

- **D-FM-01** Ler, com login, a documentação do Integra Contador (precificação na Loja SERPRO, campos do
  `TRANSDECLARACAO11`, "Autenticar Procurador", validade do token) e a orientação da Receita sobre a autorização de
  acesso que substituiu a procuração. As páginas de documentação responderam 500/403 à ferramenta nesta pesquisa.
- **D-FM-02** Testar o `POST /econtinuo` do Acessórias com um PDF de guia de empresa de teste da CS Hub: baixa a
  entrega? anexa? avisa o cliente? quais guias reconhece?
- **D-FM-03** O Fiscal reúne os textos vigentes: Res. CGSN 140/2018 consolidada (arts. 38, 38-B, 40), IN RFB da
  DCTFWeb e da EFD-Reinf, Decreto PE 44.650/2017 (EFD e prazos do ICMS), Portaria SEFIN 12/2026 e Decreto 28.048/2014
  do Recife.

## 8. Perguntas (decididas e em aberto)

**Decididas pelo Tony em 30/11/2026**

- **P-FM-01. Quem confirma o catálogo: decidida.** O time Fiscal da CS Hub confirma, obrigação por obrigação, com a
  norma em mãos. O primeiro recorte é PGDAS-D/DAS, DeSTDA e Fronteira; o resto da lista da seção 4.11 entra depois.
- **P-FM-09. O Taxify transmite o PGDAS-D: decidida, sim.** Só depois da etapa 3 fiel e de 2 meses de paralelo, com
  confirmação humana por empresa (seção 5, F5).
- **P-FM-10. Canal de entrega ao cliente: decidida.** Acessórias (e-Contínuo) para a CS Hub; e-mail com link para os
  outros escritórios, só depois do SES fora do sandbox. Portal do cliente e WhatsApp ficam fora.
- **Fila:** a F1 entra na fila de dev logo após a completude do painel da captura.

**Decidida (ex-em aberto)**

- **P-FM-02. Feriados: decidida pelo Tony em 30/11 = opção (b)**, tabela de feriados mantida pela plataforma (nacionais + PE + Recife, cadastrada uma vez por ano com a fonte). Opções consideradas: (a) só fim de semana, com aviso; (b) tabela mantida pela plataforma: nacionais + PE + Recife,
  cadastrada uma vez por ano com a fonte; (c) API externa de feriados. Com (a), um prazo em
  véspera de feriado aparece um dia depois do real (risco de multa); (c) cria dependência externa sem garantia.

**Não bloqueiam (recomendação aceitável)**

- **P-FM-03. EFD ICMS/IPI para o Simples em PE.** A SEFAZ-PE fala só do regime normal. (a) dispensado, não entra;
  (b) obrigado; (c) o Fiscal confirma com o Decreto 44.650/2017. **Recomendação: (c), e até lá (a).**
- **P-FM-04. DeSTDA em PE: quem fica de fora** (MEI, impedidos de recolher ICMS no Simples, empresa sem nenhuma
  operação de ST/antecipação/DIFAL — entrega "sem movimento"?). **Recomendação:** aplicar a todo Simples com IE em PE,
  com ajuste `NEVER` por empresa, até o Fiscal confirmar.
- **P-FM-05. ISS e DSR-e do Recife depois do Emissor Nacional.** (a) ficam fora do calendário até o Fiscal trazer a
  norma; (b) entram com prazo informado pelo Fiscal sem norma. **Recomendação: (a).**
- **P-FM-06. Quem é a fonte dos prazos para quem usa o Acessórias?** (a) o Acessórias (Taxify só mostra); (b) o
  Taxify; (c) os dois lado a lado, com a divergência destacada. **Recomendação: (c)** para a CS Hub; para quem não tem
  Acessórias vale o Taxify.
- **P-FM-11. Obrigação vencida: severidade.** (a) MEDIA no paralelo, sem e-mail; (b) ALTA, entrando no aviso por
  e-mail. **Recomendação: (a)** e reavaliar depois do paralelo.
- **P-FM-12. Plano e teste grátis.** (a) `MONTH_CLOSING` incluído no teste e nos planos; (b) só em planos pagos.
  **Recomendação: (a)** (é o que vende o "só o Taxify"); SERPRO (F3+) só em plano pago com repasse.
- **P-FM-13. IRPJ/CSLL do Presumido na ficha.** Depende da pergunta 4 da apuração (adicional mensal × trimestral).
  (a) não mostrar até decidir; (b) mostrar a prévia mensal atual com aviso. **Recomendação: (a).**
- **P-FM-14. Códigos de receita do DAE PE** (058-2 para antecipação, e o do DIFAL do Simples). **Recomendação:** só
  exibir depois de o Fiscal confirmar; até lá a ficha mostra valor e vencimento sem código.
- **P-FM-15. Prazo da EFD-Reinf e regra de dia não útil do DAS.** **Recomendação:** o Fiscal confirma em D-FM-03; a
  obrigação fica `DRAFT` até lá.
- **P-FM-16. Fim da DEFIS (Res. CGSN 190/2026).** Confirmar a norma e o prazo do bloco anual no PGDAS-D.
  **Recomendação:** `INFO_ANUAL_SN` como lembrete único em março/2027 depois da confirmação.
- **P-FM-17. Dois registros da guia do DAS** (`fiscal_period_closings.guide_*` e a marcação da obrigação). (a) manter
  separados na F1; (b) marcar `DAS_SN` como feito preenche a guia do fechamento. **Recomendação: (a)** na F1 e (b)
  depois do paralelo.

**Bloqueiam fases seguintes**

- **P-FM-07 (bloqueia F3). Modelo SERPRO.** (a) cada escritório contrata o SERPRO e sobe o próprio e-CNPJ no Taxify
  (custo direto dele); (b) a CS Hub contrata como software house e usa o Termo de Autorização assinado por cada
  escritório (CS Hub paga e repassa no plano); (c) não integrar agora, ficar na F1. **Recomendação: (a) para o piloto
  da CS Hub** (sem intermediação de cobrança) e avaliar (b) quando houver 10+ escritórios pedindo.
- **P-FM-08 (bloqueia F3/F4). LGPD e sigilo.** Enviar CNPJ e dados fiscais das empresas clientes ao SERPRO e, na F4,
  PDFs ao Acessórias e links por e-mail. (a) autorizar, com política de privacidade e termos atualizados e opção por
  escritório; (b) não autorizar. **Recomendação: (a)**: o SERPRO é o operador oficial da Receita e o dado já é do
  próprio contribuinte; o Acessórias já recebe dados da CS Hub hoje.

## 9. Fontes consultadas

- SERPRO, catálogo de serviços do Integra Contador: https://apicenter.estaleiro.serpro.gov.br/documentacao/api-integra-contador/pt/catalogo_de_servicos/
- SERPRO, notícias do Integra Contador: https://serpro.gov.br/menu/noticias/noticias-2024/novidades-integra-contador
- Valores da faixa 1 (fornecedor, não oficial): https://suporte.dominioatendimento.com/central/faces/solucao.html?codigo=10776
- Autorização de acesso no e-CAC (terceiro): https://www.e-auditoria.com.br/blog/autorizacao-de-acesso-e-cac-como-escale-o-acesso-da-carteira/ ; Receita: https://www.gov.br/receitafederal/pt-br/centrais-de-conteudo/publicacoes/manuais/autorizacoes-de-acesso-guia-do-usuario
- SEFAZ-PE, prazos do SEDIF-SN/DeSTDA: https://www.sefaz.pe.gov.br/Servicos/SEDIF/Paginas/Prazos-de-Transmiss%c3%a3o-do-SEDIF-SN.aspx
- SEFAZ-PE, adesão à EFD-ICMS/IPI: https://www.sefaz.pe.gov.br/Noticias/Paginas/Ades%C3%A3o-de-Pernambuco-%C3%A0-EFD-ICMSIPI.aspx
- SEFAZ-PE, Telesefaz (DAE, código 058-2, vencimento do extrato): https://www.sefaz.pe.gov.br/Servicos/Paginas/Telesefaz-resumo.aspx
- Ajuste SINIEF 15/2016: https://www.legisweb.com.br/legislacao/?id=329123
- IN RFB 2.237/2024 (DCTFWeb): https://www.legisweb.com.br/legislacao?id=469863 ; notícia da alteração: https://www.contabeis.com.br/noticias/69255/dctfweb-receita-federal-amplia-prazo-e-traz-mudancas-no-mit/
- Fim da DEFIS (terceiro): https://jornalcontabil.com.br/noticia/defis-chega-ao-fim-em-2027-veja-o-que-muda-para-o-simples-nacional/
- Recife, Portaria SEFIN 12/2026: https://recifeemdia.recife.pe.gov.br/sites/default/files/Portaria%20N%2012%2C%20de%2029%20de%20abril%20de%202026.pdf ; resumo: https://www.coad.com.br/home/noticias-detalhe/137278/recife-atualiza-regras-para-nfs-e-e-adere-ao-emissor-nacional-apos-reforma-tributaria
- Recife, Decreto 28.048/2014 (DSR-e): https://www.contabeis.com.br/legislacao/67310/decreto-28048-2014/
- API Acessórias: https://api.acessorias.com/documentation
