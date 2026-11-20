package com.influencer.payment.core.application.port.out;

import com.influencer.payment.core.domain.model.PayoutEvent;

import java.util.List;
import java.util.UUID;

/** Nhật ký lệnh chi append-only. */
public interface PayoutEventLogPort {

    void append(PayoutEvent event);

    List<PayoutEvent> findByPayoutId(UUID payoutId);
}
