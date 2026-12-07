package com.influencer.payment.infra.persistence.repository;

import com.influencer.payment.infra.persistence.entity.BusinessPayoutAccountJpaEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface BusinessPayoutAccountJpaRepository extends JpaRepository<BusinessPayoutAccountJpaEntity, UUID> {

    /** Mỗi doanh nghiệp một dòng (service upsert theo businessId; bảng không có unique constraint). */
    Optional<BusinessPayoutAccountJpaEntity> findFirstByBusinessIdOrderByUpdatedAtDesc(UUID businessId);
}
