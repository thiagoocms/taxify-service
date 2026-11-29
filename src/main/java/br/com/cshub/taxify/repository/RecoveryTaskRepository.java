package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.firmaccess.RecoveryTask;
import br.com.cshub.taxify.enumerated.RecoveryTaskOrigin;
import br.com.cshub.taxify.enumerated.RecoveryTaskSource;
import br.com.cshub.taxify.enumerated.RecoveryTaskStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The blocked-months recovery and, since V90, the period queue (NSU-RN-28) - the same table and the same runner, told
 * apart by {@code origin}. The queries of the recovery (its banner, its completion, its summary) only see the rows of
 * the recovery itself ({@code origin} null or {@code BLOCKED_RECOVERY}): a manual period never holds a reactivation
 * "in recovery".
 */
@Repository
public interface RecoveryTaskRepository extends AbstractJpaRepository<RecoveryTask, UUID> {

    String BLOCKED_ONLY = " and (t.origin is null or t.origin = br.com.cshub.taxify.enumerated.RecoveryTaskOrigin.BLOCKED_RECOVERY)";

    /**
     * O pedaço de um escopo, fonte e mês. Sem o filtro de {@code deleted} de propósito: espelha a chave única
     * uk_recovery_tasks (scope_id, source, period_start), que vale para todas as linhas - o upsert reabre o existente.
     */
    Optional<RecoveryTask> findByScopeIdAndSourceAndPeriodStart(UUID scopeId, RecoveryTaskSource source, LocalDate periodStart);

    /**
     * O próximo pedaço de uma empresa: pela origem (NSU_GAP, NEW_COMPANY, MANUAL_PERIOD e por fim a recuperação dos
     * meses bloqueados, NSU-RN-28), depois o mais antigo. A recuperação dos meses bloqueados (origem nula) segue a ordem
     * de antes: o mês mais antigo primeiro.
     */
    @Query("select t from RecoveryTask t where t.companyId = :companyId and t.status = :status and t.source in :sources"
            + " and t.deleted = false order by case t.origin"
            + " when br.com.cshub.taxify.enumerated.RecoveryTaskOrigin.NSU_GAP then 1"
            + " when br.com.cshub.taxify.enumerated.RecoveryTaskOrigin.NEW_COMPANY then 2"
            + " when br.com.cshub.taxify.enumerated.RecoveryTaskOrigin.MANUAL_PERIOD then 3 else 4 end,"
            + " case when t.origin is null then t.periodStart else null end asc,"
            + " t.createdDate asc, t.periodStart asc, t.source asc")
    List<RecoveryTask> findNextOfCompany(@Param("companyId") UUID companyId, @Param("status") RecoveryTaskStatus status,
                                         @Param("sources") Collection<RecoveryTaskSource> sources, Pageable page);

    default Optional<RecoveryTask> findFirstByCompanyIdAndStatusAndSourceInAndDeletedIsFalseOrderByPeriodStartAscSourceAsc(
            UUID companyId, RecoveryTaskStatus status, Collection<RecoveryTaskSource> sources) {
        return findNextOfCompany(companyId, status, sources, Pageable.ofSize(1)).stream().findFirst();
    }

    List<RecoveryTask> findByAccountingFirmIdAndStatusAndSourceAndDeletedIsFalse(UUID accountingFirmId, RecoveryTaskStatus status,
                                                                                 RecoveryTaskSource source);

    List<RecoveryTask> findByStatusAndSourceInAndDeletedIsFalse(RecoveryTaskStatus status, Collection<RecoveryTaskSource> sources);

    /** The recovery's pending pieces of the firm (not the period queue). */
    @Query("select t from RecoveryTask t where t.accountingFirmId = :firmId and t.status = :status and t.deleted = false"
            + BLOCKED_ONLY)
    List<RecoveryTask> findByAccountingFirmIdAndStatusAndDeletedIsFalse(@Param("firmId") UUID accountingFirmId,
                                                                       @Param("status") RecoveryTaskStatus status);

    @Query("select t from RecoveryTask t where t.accountingFirmId = :firmId and t.periodStart between :from and :to"
            + " and t.deleted = false" + BLOCKED_ONLY)
    List<RecoveryTask> findByAccountingFirmIdAndPeriodStartBetweenAndDeletedIsFalse(@Param("firmId") UUID accountingFirmId,
                                                                                    @Param("from") LocalDate from,
                                                                                    @Param("to") LocalDate to);

    @Query("select count(t) from RecoveryTask t where t.accountingFirmId = :firmId and t.status = :status and t.deleted = false"
            + BLOCKED_ONLY)
    long countByAccountingFirmIdAndStatusAndDeletedIsFalse(@Param("firmId") UUID accountingFirmId,
                                                           @Param("status") RecoveryTaskStatus status);

    // ------------------------------------------------------------------ period queue (NSU-RN-28)

    /** Open tasks of an origin in the firm - the limit of open manual periods. */
    long countByAccountingFirmIdAndOriginAndStatusAndDeletedIsFalse(UUID accountingFirmId, RecoveryTaskOrigin origin,
                                                                    RecoveryTaskStatus status);

    /** The companies of the firm that already have a task of the origin (the first load of a new company, NSU-RN-13). */
    @Query("select distinct t.companyId from RecoveryTask t where t.accountingFirmId = :firmId and t.origin = :origin"
            + " and t.companyId is not null")
    List<UUID> findCompanyIdsWithOrigin(@Param("firmId") UUID accountingFirmId, @Param("origin") RecoveryTaskOrigin origin);

    /** N2-RN-37: the firms (among {@code firmIds}) with a gap recovery still open that was created before {@code before}. */
    @Query("select distinct t.accountingFirmId from RecoveryTask t where t.accountingFirmId in :firmIds and t.origin = :origin"
            + " and t.status = :pending and t.deleted = false and t.createdDate < :before")
    List<UUID> findFirmsWithOpenTaskBefore(@Param("firmIds") Collection<UUID> firmIds, @Param("origin") RecoveryTaskOrigin origin,
                                           @Param("pending") RecoveryTaskStatus pending, @Param("before") LocalDateTime before);

    /** Open queue tasks of the firm created before {@code task} (its position). */
    @Query("select count(t) from RecoveryTask t where t.accountingFirmId = :firmId and t.status = :pending"
            + " and t.deleted = false and t.origin is not null and t.createdDate < :createdBefore")
    long countOpenQueueAhead(@Param("firmId") UUID accountingFirmId, @Param("pending") RecoveryTaskStatus pending,
                             @Param("createdBefore") LocalDateTime createdBefore);

    /** The queue's tasks of the given companies, newest first (period-requests screen). */
    @Query("select t from RecoveryTask t where t.companyId in :companyIds and t.deleted = false and t.origin is not null"
            + " and (:status is null or t.status = :status) and (:origin is null or t.origin = :origin)")
    Page<RecoveryTask> findQueue(@Param("companyIds") Collection<UUID> companyIds, @Param("status") RecoveryTaskStatus status,
                                 @Param("origin") RecoveryTaskOrigin origin, Pageable pageable);
}
