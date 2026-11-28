package db.migration;

/**
 * Fila do modo por período (NSU-RN-28): as tarefas de {@code recovery_tasks} ganham a origem ({@code origin}: nulo ou
 * {@code BLOCKED_RECOVERY} = o uso de hoje, {@code MANUAL_PERIOD}, {@code NEW_COMPANY}, {@code NSU_GAP}), o provedor
 * ({@code provider_key}, nulo = SIEG nas fontes {@code SIEG_*}) e quem pediu ({@code requested_by}, login; nulo = o
 * sistema). O lado e o tipo continuam na {@code source} ({@code SIEG_NFE_RECEIVED}, {@code SIEG_NFE_ISSUED},
 * {@code SIEG_NFSE}), que já está na chave única. Colunas nulas: a versão anterior, rodando junto, não as lê e continua
 * gravando as dela (origem nula). Tabela pequena (uma linha por empresa, fonte e mês).
 */
public class V90_5__RecoveryTasksOrigin extends TableMigration {

    public V90_5__RecoveryTasksOrigin() {
        super("recovery_tasks");
        lockWaitSeconds(5);

        column("origin", "varchar(20)");
        column("provider_key", "varchar(30)");
        column("requested_by", "varchar(50)");

        index("idx_recovery_tasks_origin_status", "origin", "status");
    }
}
