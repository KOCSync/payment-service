package com.influencer.payment.infra.persistence.repository;

import com.influencer.payment.infra.persistence.entity.PayoutEventJpaEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface PayoutEventJpaRepository extends JpaRepository<PayoutEventJpaEntity, UUID> {

    List<PayoutEventJpaEntity> findByPayoutIdOrderByOccurredAtAsc(UUID payoutId);
}
