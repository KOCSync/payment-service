package com.influencer.payment.core.application.port.in;

import com.influencer.payment.core.domain.model.BusinessPayoutAccount;

import java.util.Optional;

/** Tài khoản ngân hàng nhận lại tiền dư của doanh nghiệp khi chiến dịch kết thúc. */
public interface ManageBusinessPayoutAccountUseCase {

    Optional<BusinessPayoutAccount> findMine(Actor actor);

    BusinessPayoutAccount upsertMine(Actor actor, String bankBin, String accountNumber, String accountHolderName);
}
