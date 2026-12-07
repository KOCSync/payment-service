package com.influencer.payment.core.application.port.out;

import com.influencer.payment.core.domain.model.BusinessPayoutAccount;

import java.util.Optional;
import java.util.UUID;

public interface BusinessPayoutAccountRepositoryPort {

    Optional<BusinessPayoutAccount> findByBusinessId(UUID businessId);

    BusinessPayoutAccount save(BusinessPayoutAccount account, String actor);
}
