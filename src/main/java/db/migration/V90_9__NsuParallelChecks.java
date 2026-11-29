package db.migration;

/**
 * N2-RN-04 a 09: o critério de saída do paralelo do NSU, uma linha por escritório e dia (Recife) da rodada
 * {@code nsu-parallel-check}. Só contagens: nenhum documento, empresa ou chave. {@code result}: {@code PASSED},
 * {@code FAILED}, {@code SKIPPED} ou {@code QUEUED} (dia ainda sem resultado: a plataforma pediu a rodada). O pedido
 * fica em {@code run_requested_at} (e {@code run_claimed_at}, a instância que o pegou), sem apagar o resultado do dia.
 * {@code failing_checks}: os códigos C1..C5 que reprovaram, separados por vírgula. Tabela nova e vazia; retenção de 400
 * dias.
 */
public class V90_9__NsuParallelChecks extends TableMigration {

    public V90_9__NsuParallelChecks() {
        super("nsu_parallel_checks");

        column("id", "varchar(36) not null");
        column("firm_id", "varchar(36) not null");
        column("check_date", "date not null");
        column("result", "varchar(10) not null");
        column("only_period", "int not null default 0");
        column("only_period_nfe", "int not null default 0");
        column("only_period_nfce", "int not null default 0");
        column("only_period_nfse", "int not null default 0");
        column("count_shortfall", "int not null default 0");
        column("count_shortfall_nfe", "int not null default 0");
        column("count_shortfall_nfce", "int not null default 0");
        column("counts_missing", "int not null default 0");
        column("cte_count_diff", "int not null default 0");
        column("period_events_found", "int not null default 0");
        column("stream_healthy", "bit not null default 0");
        column("up_to_date_ratio", "decimal(5,4)");
        column("pending_read_failures", "int not null default 0");
        column("failing_checks", "varchar(40)");
        // the platform's request of a run (parallel-check/run), apart from the result: the day's result is never lost
        column("run_requested_at", "datetime(6)");
        column("run_claimed_at", "datetime(6)");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        unique("uk_nsu_parallel_checks", "firm_id", "check_date");
        index("idx_nsu_parallel_checks_result", "result", "check_date");
        foreignKey("fk_nsu_parallel_checks_firm", "firm_id", "accounting_firms");
    }
}
