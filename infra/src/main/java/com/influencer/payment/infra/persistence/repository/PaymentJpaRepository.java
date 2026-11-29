package com.influencer.payment.infra.persistence.repository;

import com.influencer.payment.infra.persistence.entity.PaymentJpaEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentJpaRepository extends JpaRepository<PaymentJpaEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from PaymentJpaEntity p where p.id = :id")
    Optional<PaymentJpaEntity> findByIdForUpdate(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from PaymentJpaEntity p where p.orderCode = :orderCode")
    Optional<PaymentJpaEntity> findByOrderCodeForUpdate(@Param("orderCode") Long orderCode);

    boolean existsByOrderCode(Long orderCode);

    List<PaymentJpaEntity> findByPayerUserIdOrderByCreatedAtDesc(UUID payerUserId, Pageable pageable);

    List<PaymentJpaEntity> findByReferenceTypeAndReferenceIdOrderByCreatedAtDesc(String referenceType, UUID referenceId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from PaymentJpaEntity p where p.referenceType = :type and p.referenceId = :rid "
            + "and p.status = com.influencer.payment.core.domain.model.PaymentStatus.PAID order by p.id")
    List<PaymentJpaEntity> lockPaidByReference(@Param("type") String referenceType, @Param("rid") UUID referenceId);
}
