package com.influencer.payment.infra.persistence.adapter;

import com.influencer.payment.core.application.port.out.PaymentRepositoryPort;
import com.influencer.payment.core.domain.model.Payment;
import com.influencer.payment.infra.persistence.entity.PaymentJpaEntity;
import com.influencer.payment.infra.persistence.repository.PaymentJpaRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
public class PaymentRepositoryAdapter implements PaymentRepositoryPort {

    private final PaymentJpaRepository jpa;

    public PaymentRepositoryAdapter(PaymentJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public Payment save(Payment payment) {
        return jpa.save(PaymentJpaEntity.from(payment)).toDomain();
    }

    @Override
    public Optional<Payment> findById(UUID id) {
        return jpa.findById(id).map(PaymentJpaEntity::toDomain);
    }

    @Override
    public Optional<Payment> findByIdForUpdate(UUID id) {
        return jpa.findByIdForUpdate(id).map(PaymentJpaEntity::toDomain);
    }

    @Override
    public Optional<Payment> findByOrderCodeForUpdate(long orderCode) {
        return jpa.findByOrderCodeForUpdate(orderCode).map(PaymentJpaEntity::toDomain);
    }

    @Override
    public boolean existsByOrderCode(long orderCode) {
        return jpa.existsByOrderCode(orderCode);
    }

    @Override
    public List<Payment> findByPayer(UUID payerUserId, int limit) {
        return jpa.findByPayerUserIdOrderByCreatedAtDesc(payerUserId, PageRequest.of(0, limit)).stream()
                .map(PaymentJpaEntity::toDomain).toList();
    }

    @Override
    public List<Payment> findByReference(String referenceType, UUID referenceId) {
        return jpa.findByReferenceTypeAndReferenceIdOrderByCreatedAtDesc(referenceType, referenceId).stream()
                .map(PaymentJpaEntity::toDomain).toList();
    }

    @Override
    public List<Payment> lockPaidByReference(String referenceType, UUID referenceId) {
        return jpa.lockPaidByReference(referenceType, referenceId).stream().map(PaymentJpaEntity::toDomain).toList();
    }
}
