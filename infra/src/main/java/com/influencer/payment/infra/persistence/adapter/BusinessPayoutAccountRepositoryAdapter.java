package com.influencer.payment.infra.persistence.adapter;

import com.influencer.payment.core.application.port.out.BusinessPayoutAccountRepositoryPort;
import com.influencer.payment.core.domain.model.BusinessPayoutAccount;
import com.influencer.payment.infra.persistence.entity.BusinessPayoutAccountJpaEntity;
import com.influencer.payment.infra.persistence.repository.BusinessPayoutAccountJpaRepository;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

@Component
public class BusinessPayoutAccountRepositoryAdapter implements BusinessPayoutAccountRepositoryPort {

    private final BusinessPayoutAccountJpaRepository jpa;

    public BusinessPayoutAccountRepositoryAdapter(BusinessPayoutAccountJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public Optional<BusinessPayoutAccount> findByBusinessId(UUID businessId) {
        return jpa.findFirstByBusinessIdOrderByUpdatedAtDesc(businessId).map(BusinessPayoutAccountJpaEntity::toDomain);
    }

    @Override
    public BusinessPayoutAccount save(BusinessPayoutAccount account, String actor) {
        String createdBy = jpa.findById(account.getId()).map(BusinessPayoutAccountJpaEntity::getCreatedBy)
                .orElse(actor);
        return jpa.save(BusinessPayoutAccountJpaEntity.from(account, createdBy, actor)).toDomain();
    }
}
