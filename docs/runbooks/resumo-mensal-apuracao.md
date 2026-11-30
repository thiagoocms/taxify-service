# Runbook: resumo mensal da Apuração

A Apuração (`GET /fiscal/apuracao`) lê somas por empresa, mês e CFOP mantidas ao lado das notas
(`assessment_month_cfop_totals` e `assessment_month_totals`). Cada gravação de nota ou item feita
pela aplicação registra o mês alterado em `assessment_summary_changes` na mesma transação. A leitura
aplica esses meses antes de responder e lê das notas as empresas que ainda têm mudança pendente.

## Quando rodar SQL à mão nas notas (`scripts/sql/`)

SQL direto em `fiscal_documents` ou `fiscal_document_items` não passa pelo registro de mudanças.
**Depois de qualquer script que altere notas ou itens**, marque as empresas afetadas para
reconstrução completa:

```sql
-- empresas afetadas pelo script (troque a lista)
INSERT INTO assessment_summary_changes (company_id, period, created_at)
SELECT id, '1000-01-01', NOW() FROM companies WHERE id IN ('<id-da-empresa>', '<outra>');

-- ou todas as empresas de um escritório
INSERT INTO assessment_summary_changes (company_id, period, created_at)
SELECT id, '1000-01-01', NOW() FROM companies WHERE accounting_firm_id = '<id-do-escritorio>';
```

- `period = '1000-01-01'` significa "a empresa inteira". Basta um mês específico (`'2026-10-01'`)
  quando o script só mexeu em notas daquele mês.
- A partir do commit, a Apuração dessas empresas passa a ser lida das notas (valor sempre correto).
  A rotina reconstrói o resumo em até 1 minuto; depois disso a leitura volta ao resumo.
- Rode na mesma sessão do script (ou logo depois). Não precisa reiniciar a aplicação.

## Rollback para uma imagem anterior a esta funcionalidade

Uma imagem antiga grava notas sem registrar o mês. Ao subir de novo uma versão com o resumo, a
verificação de subida (`MonthlySummaryWatch`) procura as notas gravadas desde o último batimento
(`assessment_summary_state`; índice `idx_fd_last_modified_company`). Ela marca essas empresas para
reconstrução completa antes de liberar a leitura pelo resumo. Não há ação manual, a não ser nos
casos que a verificação não enxerga:

- nota **apagada fisicamente** pela versão antiga;
- item alterado sem que a nota fosse alterada.

Nesses casos, use o comando acima para as empresas envolvidas.

## Desligar

`TAXIFY_ASSESSMENT_SUMMARY_ENABLED=false` volta a somar as notas a cada abertura. O registro de
mudanças continua ativo, e o batimento para enquanto estiver desligado. Ao religar, a verificação
de subida marca as empresas gravadas nesse intervalo.

## Verificação noturna (03:40)

A verificação noturna não reconstrói tudo. Ela compara, nos últimos 3 meses (`reconcile-months`),
as contagens por empresa, mês e direção lidas do índice de cobertura com as do resumo. Só os meses
divergentes, e sem mudança pendente, são marcados e reconstruídos. O log
`assessment.summary.drift company=<id> month=<aaaa-mm>` indica que alguém gravou notas sem passar
pela aplicação.
