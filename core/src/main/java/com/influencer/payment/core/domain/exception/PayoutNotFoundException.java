package com.influencer.payment.core.domain.exception;

import java.util.UUID;

public class PayoutNotFoundException extends DomainException {
    public PayoutNotFoundException(UUID id) {
        super("Không tìm thấy lệnh chi " + id);
    }
}
