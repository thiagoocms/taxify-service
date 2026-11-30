package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.common.AbstractJpaRepository;
import br.com.cshub.taxify.domain.obligation.ObligationType;
import br.com.cshub.taxify.enumerated.ObligationTypeStatus;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ObligationTypeRepository extends AbstractJpaRepository<ObligationType, UUID> {

    /** Every version of every code, for the platform console: code, then the newest version first. */
    List<ObligationType> findByDeletedIsFalseOrderByCodeAscVersionDesc();

    /** The confirmed entries (any validity): the board keeps the ones in force for its competence. */
    List<ObligationType> findByStatusAndDeletedIsFalseOrderByCodeAscVersionDesc(ObligationTypeStatus status);

    List<ObligationType> findByCodeAndDeletedIsFalseOrderByVersionDesc(String code);

    Optional<ObligationType> findFirstByCodeAndDeletedIsFalseOrderByVersionDesc(String code);
}
