package com.influencer.payment.infra.persistence.adapter;

import com.influencer.payment.core.application.port.out.PayoutEventLogPort;
import com.influencer.payment.core.domain.model.PayoutEvent;
import com.influencer.payment.infra.persistence.entity.PayoutEventJpaEntity;
import com.influencer.payment.infra.persistence.repository.PayoutEventJpaRepository;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Component
public class PayoutEventLogAdapter implements PayoutEventLogPort {

    private final PayoutEventJpaRepository jpa;

    public PayoutEventLogAdapter(PayoutEventJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public void append(PayoutEvent event) {
        jpa.save(PayoutEventJpaEntity.from(event));
    }

    @Override
    public List<PayoutEvent> findByPayoutId(UUID payoutId) {
        return jpa.findByPayoutIdOrderByOccurredAtAsc(payoutId).stream().map(PayoutEventJpaEntity::toDomain).toList();
    }
}
