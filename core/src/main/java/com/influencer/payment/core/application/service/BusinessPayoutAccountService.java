package com.influencer.payment.core.application.service;

import com.influencer.payment.core.application.port.in.Actor;
import com.influencer.payment.core.application.port.in.ManageBusinessPayoutAccountUseCase;
import com.influencer.payment.core.application.port.out.BusinessPayoutAccountRepositoryPort;
import com.influencer.payment.core.domain.exception.OperationNotPermittedException;
import com.influencer.payment.core.domain.model.BusinessPayoutAccount;

import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Upsert tài khoản nhận hoàn tiền theo business_profile_id trong JWT. */
public class BusinessPayoutAccountService implements ManageBusinessPayoutAccountUseCase {

    private final BusinessPayoutAccountRepositoryPort repository;
    private final Clock clock;

    public BusinessPayoutAccountService(BusinessPayoutAccountRepositoryPort repository, Clock clock) {
        this.repository = Objects.requireNonNull(repository);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    public Optional<BusinessPayoutAccount> findMine(Actor actor) {
        return repository.findByBusinessId(businessId(actor));
    }

    @Override
    public BusinessPayoutAccount upsertMine(Actor actor, String bankBin, String accountNumber,
                                            String accountHolderName) {
        UUID businessId = businessId(actor);
        BusinessPayoutAccount account = repository.findByBusinessId(businessId)
                .map(existing -> {
                    existing.change(bankBin, accountNumber, accountHolderName, clock.instant());
                    return existing;
                })
                .orElseGet(() -> BusinessPayoutAccount.create(businessId, bankBin, accountNumber, accountHolderName,
                        clock.instant()));
        return repository.save(account, actor.userId().toString());
    }

    private static UUID businessId(Actor actor) {
        if (actor.businessProfileId() == null) {
            throw new OperationNotPermittedException("Chỉ doanh nghiệp đã có hồ sơ");
        }
        return actor.businessProfileId();
    }
}
