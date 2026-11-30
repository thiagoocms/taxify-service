-- Captura SIEG: etapas por empresa (só leitura, só ids e contagens). Rodar na EC2 depois do deploy do
-- fix/captura-sieg-erro-429 para provar que as etapas em FAILURE (429/504) voltaram a SUCCESS.
-- Horas de capture_stage_status e fiscal_xml_sync_control são de America/Recife (UTC-3, sem horário de verão).
-- MySQL 8.4 (produção): usa funções de janela.

-- 1) Resumo: quantas empresas em cada etapa/resultado/código.
SELECT s.stage, s.last_outcome, s.failure_code, s.warning_code, COUNT(*) AS companies,
       MAX(s.consecutive_failures) AS max_in_a_row, MIN(s.last_success_at) AS oldest_success, MAX(s.last_outcome_at) AS latest_outcome
FROM capture_stage_status s
WHERE s.deleted = 0 AND s.stage LIKE 'SIEG\_%'
GROUP BY s.stage, s.last_outcome, s.failure_code, s.warning_code
ORDER BY s.stage, s.last_outcome, s.failure_code;

-- 2) Por empresa (id): toda etapa SIEG com falha aberta ou com falha desde 27/11, a última volta da fila, o modo NSU do
--    escritório e a próxima tentativa estimada (posição na fila / 2 empresas por rodada x 5 min; é um teto, porque a fila
--    também conta empresas sem direito ao SIEG). "recovered" = 1 quando a etapa já voltou a SUCCESS.
WITH queue AS (
    SELECT x.company_id, x.last_attempt_at, x.service_invoices_checked_on,
           ROW_NUMBER() OVER (ORDER BY x.last_attempt_at IS NOT NULL, x.last_attempt_at, x.id) - 1 AS position
    FROM fiscal_xml_sync_control x
    WHERE x.deleted = 0
), recife AS (
    SELECT DATE_SUB(UTC_TIMESTAMP(), INTERVAL 3 HOUR) AS now_recife
)
SELECT s.company_id,
       c.accounting_firm_id AS firm_id,
       s.stage,
       s.last_outcome,
       (s.last_outcome = 'SUCCESS') AS recovered,
       s.failure_code,
       s.provider_status,
       s.consecutive_failures,
       s.last_failure_at,
       s.last_success_at,
       s.warning_code,
       q.last_attempt_at AS last_queue_turn,
       q.service_invoices_checked_on,
       CASE WHEN p.enabled = 1 AND p.retrieval_mode = 'NSU'
            THEN IF(p.parallel_exit_approved_at IS NULL, 'PARALLEL', 'NSU') ELSE 'PERIOD' END AS nsu_mode,
       CASE WHEN s.last_outcome = 'FAILURE'
            THEN DATE_ADD(r.now_recife, INTERVAL FLOOR(q.position / 2) * 5 MINUTE) END AS next_attempt_estimate,
       TIMESTAMPDIFF(HOUR, s.last_success_at, r.now_recife) AS hours_since_success
FROM capture_stage_status s
JOIN companies c ON c.id = s.company_id
CROSS JOIN recife r
LEFT JOIN queue q ON q.company_id = s.company_id
LEFT JOIN firm_capture_providers p ON p.accounting_firm_id = c.accounting_firm_id AND p.provider_key = 'SIEG'
     AND p.document_type = '*' AND p.side = '*'
WHERE s.deleted = 0
  AND s.stage LIKE 'SIEG\_%'
  AND (s.last_outcome = 'FAILURE' OR s.last_failure_at >= '2026-11-27 00:00:00')
ORDER BY s.last_outcome DESC, s.stage, s.last_failure_at DESC;
