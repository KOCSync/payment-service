package com.influencer.payment.infra.persistence.repository;

import com.influencer.payment.core.domain.model.PayoutStatus;
import com.influencer.payment.infra.persistence.entity.PayoutJpaEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PayoutJpaRepository extends JpaRepository<PayoutJpaEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from PayoutJpaEntity p where p.id = :id")
    Optional<PayoutJpaEntity> findByIdForUpdate(@Param("id") UUID id);

    @Query("select count(p) > 0 from PayoutJpaEntity p where p.sourceType = :type and p.sourceId = :sid "
            + "and p.status not in :closed")
    boolean existsBySourceAndStatusNotIn(@Param("type") String type, @Param("sid") String sourceId,
                                         @Param("closed") Collection<PayoutStatus> closed);

    @Query("select p from PayoutJpaEntity p where "
            + "(p.status = com.influencer.payment.core.domain.model.PayoutStatus.PENDING "
            + "  and (p.lastAttemptAt is null or p.lastAttemptAt < :attemptBefore)) "
            + "or (p.status = com.influencer.payment.core.domain.model.PayoutStatus.PROCESSING "
            + "  and (p.lastSyncedAt is null or p.lastSyncedAt < :syncBefore)) "
            + "order by p.createdAt")
    List<PayoutJpaEntity> findDue(@Param("attemptBefore") Instant attemptBefore,
                                  @Param("syncBefore") Instant syncBefore, Pageable page);

    /**
     * sourceId thuộc :ids, hoặc có dạng {@code id:n} với id (UUID 36 ký tự) thuộc :ids — phần của lệnh chia nhiều phần.
     * Dùng độ dài cố định để substring không bao giờ nhận độ dài âm (PostgreSQL không bảo đảm thứ tự điều kiện).
     */
    String SOURCE_OR_PART = "(p.sourceId in :ids or (locate(':', p.sourceId) = 37"
            + " and substring(p.sourceId, 1, 36) in :ids))";

    /** sourceId thuộc {@code ids}, hoặc là phần {@code id:n} của một id trong {@code ids} (lệnh chia nhiều phần). */
    @Query("select p from PayoutJpaEntity p where p.sourceType = :type and p.status = :status and " + SOURCE_OR_PART)
    List<PayoutJpaEntity> findBySource(@Param("type") String type, @Param("ids") Collection<String> sourceIds,
                                       @Param("status") PayoutStatus status);

    /** Như {@link #findBySource}: gồm cả các phần {@code id:n}. */
    @Query("select p from PayoutJpaEntity p where p.sourceType = :type and " + SOURCE_OR_PART
            + " order by p.createdAt desc")
    List<PayoutJpaEntity> findAllBySource(@Param("type") String type, @Param("ids") Collection<String> sourceIds);

    /** baseId là UUID (không có ký tự đại diện của LIKE) — prefix = baseId + ":%". */
    @Query("select p from PayoutJpaEntity p where p.sourceType = :type and (p.sourceId = :base or p.sourceId like :prefix)"
            + " order by p.createdAt desc")
    List<PayoutJpaEntity> findAllBySourceFamily(@Param("type") String type, @Param("base") String baseId,
                                                @Param("prefix") String prefix);

    List<PayoutJpaEntity> findByRecipientKocIdOrderByCreatedAtDesc(UUID recipientKocId);

    @Query("select p from PayoutJpaEntity p where (:status is null or p.status = :status) order by p.createdAt desc")
    List<PayoutJpaEntity> findRecent(@Param("status") PayoutStatus status, Pageable page);
}
