package db.migration;

import java.sql.Date;
import java.time.LocalDate;

/**
 * N2-RN-01 a 03 (spec captura NSU fase 2): o paralelo só termina com a aprovação da plataforma. {@code parallel_until}
 * deixa de decidir o modo e vira a data-alvo; o modo {@code NSU} passa a ser "linha ligada com
 * {@code parallel_exit_approved_at}". Colunas novas, todas nulas: a versão anterior, rodando junto no deploy, não as lê
 * e continua decidindo pela data.
 *
 * <p>Migração das linhas existentes (N2-RN-03), só das ligadas no modo NSU e ainda sem aprovação:
 * <ul>
 *   <li>{@code parallel_until} nulo (NSU direto) → {@code DIRECT}, aprovado em {@code valid_from} 00:00 de Recife;</li>
 *   <li>{@code parallel_until} antes de {@link #CUTOFF} (29/11/2026, data fixa: o resultado não depende do dia do
 *       deploy) → {@code DIRECT}, aprovado no dia seguinte ao fim do paralelo
 *       00:00 de Recife (o momento em que a versão anterior já tinha passado a {@code NSU});</li>
 *   <li>as demais (paralelo em andamento, como o do CS Hub) ficam sem aprovação: continuam em {@code PARALLEL} depois
 *       da data-alvo.</li>
 * </ul>
 * {@code parallel_streak_from}: o primeiro dia que conta na sequência do critério de saída depois de uma volta ao
 * paralelo (N2-RN-03, "zera a sequência"); nulo = desde o {@code valid_from}. Tabela pequena (uma linha por escritório).
 */
public class V90_7__ParallelExitApproval extends TableMigration {

    static final String MIGRATION_ACTOR = "migration:V90_7";
    /** Recife has no daylight saving time: 00:00 there is 03:00 UTC. */
    private static final int RECIFE_TO_UTC_HOURS = 3;
    /**
     * Only a parallel already over when this version was written becomes DIRECT; one in progress then - the CS Hub's,
     * target 29/12/2026 - stays PARALLEL whatever the day the migration runs.
     */
    static final LocalDate CUTOFF = LocalDate.of(2026, 11, 29);

    public V90_7__ParallelExitApproval() {
        super("firm_capture_providers");
        lockWaitSeconds(5);

        column("parallel_exit_approved_at", "datetime(6)");
        column("parallel_exit_approved_by", "varchar(100)");
        column("parallel_exit_kind", "varchar(20)");
        column("parallel_exit_reason", "varchar(40)");
        column("parallel_exit_snapshot", "text");
        column("parallel_streak_from", "date");
    }

    @Override
    protected void beforeKeys() {
        LocalDate cutoff = CUTOFF;
        String base = "UPDATE firm_capture_providers SET parallel_exit_kind = 'DIRECT', parallel_exit_approved_by = ?,"
                + " parallel_exit_approved_at = %s WHERE enabled = 1 AND retrieval_mode = 'NSU' AND deleted = 0"
                + " AND parallel_exit_approved_at IS NULL AND %s";
        int direct = jdbc.update(String.format(base,
                "TIMESTAMP(COALESCE(valid_from, CURRENT_DATE)) + INTERVAL " + RECIFE_TO_UTC_HOURS + " HOUR",
                "parallel_until IS NULL"), MIGRATION_ACTOR);
        int ended = jdbc.update(String.format(base,
                "TIMESTAMP(parallel_until) + INTERVAL 1 DAY + INTERVAL " + RECIFE_TO_UTC_HOURS + " HOUR",
                "parallel_until < ?"), MIGRATION_ACTOR, Date.valueOf(cutoff));
        log.info("parallel.exit.migration direct={} ended={}", direct, ended);
    }
}
