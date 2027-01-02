package com.influencer.payment.infra.persistence.adapter;

import com.influencer.payment.core.application.port.out.PayoutRepositoryPort;
import com.influencer.payment.core.domain.model.Payout;
import com.influencer.payment.core.domain.model.PayoutStatus;
import com.influencer.payment.infra.persistence.entity.PayoutJpaEntity;
import com.influencer.payment.infra.persistence.repository.PayoutJpaRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
public class PayoutRepositoryAdapter implements PayoutRepositoryPort {

    /** Lệnh chi ở các trạng thái này không chặn tạo lệnh chi mới cho cùng đối tượng (xem PayoutStatus#releasesFunds). */
    private static final EnumSet<PayoutStatus> CLOSED = EnumSet.copyOf(
            java.util.Arrays.stream(PayoutStatus.values()).filter(PayoutStatus::releasesFunds).toList());

    private final PayoutJpaRepository jpa;

    public PayoutRepositoryAdapter(PayoutJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public Payout save(Payout payout) {
        return jpa.save(PayoutJpaEntity.from(payout, payout.getRequestedBy())).toDomain();
    }

    @Override
    public Optional<Payout> findById(UUID id) {
        return jpa.findById(id).map(PayoutJpaEntity::toDomain);
    }

    @Override
    public Optional<Payout> findByIdForUpdate(UUID id) {
        return jpa.findByIdForUpdate(id).map(PayoutJpaEntity::toDomain);
    }

    @Override
    public boolean existsActiveBySource(String sourceType, String sourceId) {
        return jpa.existsBySourceAndStatusNotIn(sourceType, sourceId, CLOSED);
    }

    @Override
    public List<Payout> findDueForReconcile(Instant attemptBefore, Instant syncBefore, int limit) {
        return jpa.findDue(attemptBefore, syncBefore, PageRequest.of(0, limit)).stream()
                .map(PayoutJpaEntity::toDomain).toList();
    }

    @Override
    public List<Payout> findRecent(PayoutStatus status, int limit) {
        return jpa.findRecent(status, PageRequest.of(0, limit)).stream().map(PayoutJpaEntity::toDomain).toList();
    }

    @Override
    public List<Payout> findBySource(String sourceType, java.util.Collection<String> sourceIds, PayoutStatus status) {
        return jpa.findBySource(sourceType, sourceIds, status).stream().map(PayoutJpaEntity::toDomain).toList();
    }

    @Override
    public List<Payout> findAllBySource(String sourceType, java.util.Collection<String> sourceIds) {
        return jpa.findAllBySource(sourceType, sourceIds).stream().map(PayoutJpaEntity::toDomain).toList();
    }

    @Override
    public List<Payout> findAllBySourceFamily(String sourceType, String baseId) {
        return jpa.findAllBySourceFamily(sourceType, baseId, baseId + ":%").stream()
                .map(PayoutJpaEntity::toDomain).toList();
    }

    @Override
    public List<Payout> findByRecipientKoc(UUID kocId) {
        return jpa.findByRecipientKocIdOrderByCreatedAtDesc(kocId).stream().map(PayoutJpaEntity::toDomain).toList();
    }
}
