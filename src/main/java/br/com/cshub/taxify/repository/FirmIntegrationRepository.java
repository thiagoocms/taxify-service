package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.billing.FirmIntegration;
import br.com.cshub.taxify.enumerated.ApiKeyValidation;
import br.com.cshub.taxify.enumerated.IntegrationType;
import br.com.cshub.taxify.enumerated.SyncStatus;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FirmIntegrationRepository extends AbstractJpaRepository<FirmIntegration, UUID> {

    Optional<FirmIntegration> findFirstByAccountingFirm_IdAndTypeAndDeletedIsFalse(UUID accountingFirmId, IntegrationType type);

    List<FirmIntegration> findByAccountingFirm_IdAndDeletedIsFalse(UUID accountingFirmId);

    /** Every active firm's integration of one type - what the schedulers iterate over. */
    List<FirmIntegration> findByTypeAndDeletedIsFalseAndAccountingFirm_DeletedIsFalse(IntegrationType type);

    /**
     * N2-RN-16: another firm already has this key - by the fingerprint, or by the text for a row stored before it had
     * one (or without CERT_ENCRYPTION_KEY, when there is no fingerprint at all). A null fingerprint matches nothing.
     */
    @Query("""
            SELECT COUNT(i) > 0 FROM FirmIntegration i
             WHERE i.type = :type AND i.deleted = false AND i.accountingFirm.id <> :firmId
               AND (i.apiKeyFingerprint = :fingerprint OR i.apiKey = :plain)
            """)
    boolean existsKeyInOtherFirm(@Param("type") IntegrationType type, @Param("firmId") UUID firmId,
                                 @Param("fingerprint") String fingerprint, @Param("plain") String plain);

    /**
     * N2-RN-18 (c): the provider refused the key the cycle used - only while it is still that key (a fingerprint that
     * no longer matches = the ADMIN already pasted another one); without a fingerprint, the firm's key whatever it is.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("""
            UPDATE FirmIntegration i SET i.apiKeyValidation = :validation, i.apiKeyValidatedAt = :at
             WHERE i.accountingFirm.id = :firmId AND i.type = :type AND i.deleted = false AND i.apiKey IS NOT NULL
               AND (:fingerprint IS NULL OR i.apiKeyFingerprint IS NULL OR i.apiKeyFingerprint = :fingerprint)
            """)
    int markValidation(@Param("firmId") UUID firmId, @Param("type") IntegrationType type,
                       @Param("fingerprint") String fingerprint,
                       @Param("validation") ApiKeyValidation validation,
                       @Param("at") LocalDateTime at);

    /**
     * Atomically marks the job RUNNING unless another one is alive - the database row is the
     * lock, so two clicks, the scheduler and the button, or two instances can't overlap.
     * A RUNNING job whose heartbeat is older than {@code staleBefore} is considered dead.
     *
     * @return 1 when this caller got the job, 0 when one is already running
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("""
            UPDATE FirmIntegration i
               SET i.syncStatus = br.com.cshub.taxify.enumerated.SyncStatus.RUNNING,
                   i.syncStartedAt = :now, i.syncHeartbeatAt = :now, i.syncFinishedAt = null,
                   i.syncProcessed = 0, i.syncTotal = null, i.syncError = null
             WHERE i.id = :id
               AND (i.syncStatus IS NULL
                    OR i.syncStatus <> br.com.cshub.taxify.enumerated.SyncStatus.RUNNING
                    OR i.syncHeartbeatAt IS NULL OR i.syncHeartbeatAt < :staleBefore)
            """)
    int claimSync(@Param("id") UUID id, @Param("now") LocalDateTime now, @Param("staleBefore") LocalDateTime staleBefore);

    @Modifying
    @Transactional
    @Query("UPDATE FirmIntegration i SET i.syncHeartbeatAt = :now WHERE i.id = :id")
    void touchSync(@Param("id") UUID id, @Param("now") LocalDateTime now);

    @Modifying
    @Transactional
    @Query("UPDATE FirmIntegration i SET i.syncProcessed = :processed, i.syncTotal = :total, i.syncHeartbeatAt = :now WHERE i.id = :id")
    void updateSyncProgress(@Param("id") UUID id, @Param("processed") Integer processed, @Param("total") Integer total,
                            @Param("now") LocalDateTime now);

    /** {@code result} null keeps the previous one (a failed run doesn't erase the last good summary). */
    @Modifying
    @Transactional
    @Query("""
            UPDATE FirmIntegration i
               SET i.syncStatus = :status, i.syncFinishedAt = :now, i.syncHeartbeatAt = :now,
                   i.syncResult = COALESCE(:result, i.syncResult), i.syncError = :error
             WHERE i.id = :id
            """)
    void completeSync(@Param("id") UUID id, @Param("status") SyncStatus status, @Param("result") String result,
                      @Param("error") String error, @Param("now") LocalDateTime now);
}
