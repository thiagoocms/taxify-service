package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.taxifybilling.BillingContactRequest;
import br.com.cshub.taxify.enumerated.ContactRequestStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface BillingContactRequestRepository extends AbstractJpaRepository<BillingContactRequest, UUID> {

    String ROW = "select new br.com.cshub.taxify.repository.ContactRequestRow(r.id, r.accountingFirmId, f.name, p.name,"
            + " r.cycle, r.firmStatus, u.name, r.requestedAt, r.status, r.handledBy, r.handledAt, r.note,"
            + " r.planId, r.planVersionId, v.number, r.quotedAmount)"
            + " from BillingContactRequest r join AccountingFirm f on f.id = r.accountingFirmId"
            + " left join PlatformPlan p on p.id = r.planId left join PlatformPlanVersion v on v.id = r.planVersionId"
            + " left join User u on u.id = r.userId";

    /** The firm of a request (never changes): read before taking the firm's lock. */
    @Query("select r.accountingFirmId from BillingContactRequest r where r.id = :id and r.deleted = false")
    Optional<UUID> findFirmIdOf(@Param("id") UUID id);

    /** The firm's OPEN request (unique key uk_billing_contact_requests_open_firm). */
    Optional<BillingContactRequest> findByOpenFirmId(UUID openFirmId);

    /** The console (CC-RN-22): paged in the database, newest first; one query for the page and one for the count. */
    @Query(value = ROW + " where r.deleted = false and (:status is null or r.status = :status)"
            + " order by r.requestedAt desc, r.id",
            countQuery = "select count(r) from BillingContactRequest r where r.deleted = false"
                    + " and (:status is null or r.status = :status)")
    Page<ContactRequestRow> console(@Param("status") ContactRequestStatus status, Pageable pageable);

    @Query(ROW + " where r.id = :id and r.deleted = false")
    Optional<ContactRequestRow> consoleRow(@Param("id") UUID id);

    /** CC-RN-04: releasing the firm closes its open request (in the release's transaction). */
    @Modifying(flushAutomatically = true)
    @Query("update BillingContactRequest r set r.status = br.com.cshub.taxify.enumerated.ContactRequestStatus.HANDLED,"
            + " r.openFirmId = null, r.handledBy = :actor, r.handledAt = :at, r.note = :note"
            + " where r.openFirmId = :firmId")
    int closeOpen(@Param("firmId") UUID firmId, @Param("actor") String actor, @Param("at") LocalDateTime at,
                  @Param("note") String note);

    /** VP-RN-17: assigning the plan from a request closes that request, when it is still the firm's open one. */
    @Modifying(flushAutomatically = true)
    @Query("update BillingContactRequest r set r.status = br.com.cshub.taxify.enumerated.ContactRequestStatus.HANDLED,"
            + " r.openFirmId = null, r.handledBy = :actor, r.handledAt = :at, r.note = :note"
            + " where r.id = :id and r.openFirmId = :firmId")
    int closeOpenById(@Param("id") UUID id, @Param("firmId") UUID firmId, @Param("actor") String actor,
                      @Param("at") LocalDateTime at, @Param("note") String note);
}
