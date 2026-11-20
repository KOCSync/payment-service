package com.influencer.payment.infra.persistence.adapter;

import com.influencer.payment.core.application.port.out.PaymentTransactionLogPort;
import com.influencer.payment.core.domain.model.PaymentTransaction;
import com.influencer.payment.infra.persistence.entity.PaymentTransactionJpaEntity;
import com.influencer.payment.infra.persistence.repository.PaymentTransactionJpaRepository;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/** Append-only: chỉ insert, không update/delete. */
@Component
public class PaymentTransactionLogAdapter implements PaymentTransactionLogPort {

    private final PaymentTransactionJpaRepository jpa;

    public PaymentTransactionLogAdapter(PaymentTransactionJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public void append(PaymentTransaction transaction) {
        jpa.save(PaymentTransactionJpaEntity.from(transaction));
    }

    @Override
    public List<PaymentTransaction> findByPaymentId(UUID paymentId) {
        return jpa.findByPaymentIdOrderByOccurredAtAsc(paymentId).stream()
                .map(PaymentTransactionJpaEntity::toDomain).toList();
    }
}
