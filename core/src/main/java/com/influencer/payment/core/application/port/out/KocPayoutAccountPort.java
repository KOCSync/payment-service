package com.influencer.payment.core.application.port.out;

import java.util.Optional;
import java.util.UUID;

/** Tài khoản ngân hàng nhận tiền của KOC (koc-service, API nội bộ). Không log số tài khoản. */
public interface KocPayoutAccountPort {

    Optional<PayoutAccount> find(UUID kocId);

    record PayoutAccount(String bankBin, String accountNumber, String accountHolderName) {
    }
}
