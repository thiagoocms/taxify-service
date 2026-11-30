-- Tela de retenções (perf/retencoes-2): medidas SÓ DE LEITURA para confirmar em produção a causa da lentidão
-- (leitura das linhas largas de fiscal_documents vindas do disco) e, depois do deploy, o ganho.
-- Rodar no MySQL da EC2 (schema do Taxify), fora do horário de pico. Nada aqui grava. Troque :firm pelo id do
-- escritório (SELECT id, name FROM accounting_firms) - não cole o resultado com nomes/CNPJ em lugar nenhum.
SET @firm = ':firm';
SET @from = '2026-10-01', @to = '2026-11-01';

-- 1) Tamanho das tabelas x buffer pool: se fiscal_documents (dados) + itens passam do buffer pool, as linhas
--    lidas por chave aleatória (UUID) vêm do disco.
SELECT @@innodb_buffer_pool_size / 1048576 AS buffer_pool_mb;
SELECT table_name, ROUND(data_length / 1048576) AS data_mb, ROUND(index_length / 1048576) AS index_mb, table_rows, avg_row_length
FROM information_schema.tables WHERE table_schema = DATABASE()
  AND table_name IN ('fiscal_documents', 'fiscal_document_items', 'fiscal_document_sources', 'retention_reviews');

-- 2) Quantas notas a tela lê por requisição: antes (toda NFS-e da competência + toda NF-e/NFC-e do mês) x depois
--    (só as que têm retenção). Custo antes ~ (nfse_antes + goods_antes) leituras aleatórias; depois ~ (nfse_depois + goods_depois).
SELECT
  SUM(d.document_type = 'NFSE' AND d.nfse_competence >= @from AND d.nfse_competence < @to) AS nfse_antes,
  SUM(d.document_type = 'NFSE' AND d.nfse_competence >= @from AND d.nfse_competence < @to AND d.deleted = 0
      AND d.status <> 'CANCELED' AND (d.iss_withheld = 1 OR d.nfse_pis_cofins_withheld = 1 OR d.withheld_irrf_amount > 0
      OR d.withheld_csll_amount > 0 OR d.withheld_inss_amount > 0)) AS nfse_depois,
  SUM(d.document_type IN ('NFE', 'NFCE') AND d.issue_date >= @from AND d.issue_date < @to) AS goods_antes,
  SUM(d.document_type IN ('NFE', 'NFCE') AND d.issue_date >= @from AND d.issue_date < @to AND d.deleted = 0
      AND d.status <> 'CANCELED' AND (d.withheld_pis_amount > 0 OR d.withheld_cofins_amount > 0 OR d.withheld_csll_amount > 0
      OR d.withheld_irrf_amount > 0 OR d.withheld_inss_amount > 0 OR (d.company_role <> 'ISSUER' AND d.icms_st_amount > 0))) AS goods_depois
FROM fiscal_documents d JOIN companies c ON c.id = d.company_id
WHERE c.accounting_firm_id = @firm AND c.deleted = 0;
SELECT COUNT(*) AS revisoes_total FROM retention_reviews;

-- 3) Latência real de leitura do disco no arquivo da tabela (ms por leitura): leituras x latência ~ tempo da tela.
SELECT file_name, count_read, ROUND(avg_timer_read / 1000000000, 2) AS avg_read_ms
FROM performance_schema.file_summary_by_instance WHERE file_name LIKE '%fiscal_documents%';

-- 4) Leituras de disco de UMA abertura da tela: anote, abra /retencoes?competencia=2026-10 (carteira) e rode de novo.
--    A diferença de Innodb_buffer_pool_reads são as páginas que vieram do disco (esperado: milhares antes, centenas depois).
SHOW GLOBAL STATUS WHERE variable_name IN ('Innodb_buffer_pool_reads', 'Innodb_buffer_pool_read_requests');

-- 5) Tempo e linhas examinadas por consulta da tela (acumulado desde o último restart do MySQL).
SELECT LEFT(digest_text, 120) AS consulta, count_star AS vezes, ROUND(sum_timer_wait / count_star / 1000000000) AS ms_media,
       ROUND(sum_rows_examined / count_star) AS linhas_examinadas_media
FROM performance_schema.events_statements_summary_by_digest
WHERE schema_name = DATABASE() AND (digest_text LIKE '%nfse_competence%' OR digest_text LIKE '%icms_st_amount%'
      OR digest_text LIKE '%retention_reviews%')
ORDER BY sum_timer_wait DESC LIMIT 10;

-- 6) Depois do deploy: os índices de V91_20 existem (se o log do deploy tiver retention.index.not.created, criar à mão
--    fora do horário com o ALTER do aviso) e o primeiro passo é só índice ("Using index", sem "Using index condition").
SELECT index_name, GROUP_CONCAT(column_name ORDER BY seq_in_index) AS colunas FROM information_schema.statistics
WHERE table_schema = DATABASE() AND table_name = 'fiscal_documents' AND index_name LIKE 'idx_fd_%retention_cover' GROUP BY index_name;
SET @company = (SELECT id FROM companies WHERE accounting_firm_id = @firm AND deleted = 0 ORDER BY name LIMIT 1);
EXPLAIN SELECT d.id FROM fiscal_documents d WHERE d.document_type = 'NFSE' AND d.company_id = @company
  AND d.deleted = 0 AND d.status <> 'CANCELED' AND d.nfse_competence >= @from AND d.nfse_competence < @to
  AND (d.iss_withheld = 1 OR d.nfse_pis_cofins_withheld = 1 OR d.withheld_irrf_amount > 0 OR d.withheld_csll_amount > 0
       OR d.withheld_inss_amount > 0);
