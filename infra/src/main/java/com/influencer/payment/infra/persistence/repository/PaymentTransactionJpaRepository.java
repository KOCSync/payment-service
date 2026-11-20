package com.influencer.payment.infra.persistence.repository;

import com.influencer.payment.infra.persistence.entity.PaymentTransactionJpaEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface PaymentTransactionJpaRepository extends JpaRepository<PaymentTransactionJpaEntity, UUID> {

    List<PaymentTransactionJpaEntity> findByPaymentIdOrderByOccurredAtAsc(UUID paymentId);
}
