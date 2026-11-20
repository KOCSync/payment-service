package com.influencer.payment.api.web.dto;

import com.influencer.payment.core.domain.model.PayoutEvent;
import com.influencer.payment.core.domain.model.PayoutEventType;
import com.influencer.payment.core.domain.model.PayoutStatus;

import java.time.Instant;

/** Không trả raw_payload. */
public record PayoutEventResponse(PayoutEventType eventType, PayoutStatus statusFrom, PayoutStatus statusTo,
                                  Long amount, String payosCode, String payosDesc, String approvalState,
                                  String transactionState, String actor, Instant occurredAt) {

    public static PayoutEventResponse of(PayoutEvent e) {
        return new PayoutEventResponse(e.eventType(), e.statusFrom(), e.statusTo(), e.amount(), e.payosCode(),
                e.payosDesc(), e.approvalState(), e.transactionState(), e.actor(), e.occurredAt());
    }
}
