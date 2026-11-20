package com.influencer.payment.core.domain.model;

import java.time.Instant;
import java.util.UUID;

/**
 * Một dòng nhật ký lệnh chi. {@code rawPayload} = JSON PayOS trả về (đối soát), không trả ra API.
 */
public record PayoutEvent(UUID id, UUID payoutId, PayoutEventType eventType, PayoutStatus statusFrom,
                          PayoutStatus statusTo, Long amount, String payosCode, String payosDesc,
                          String approvalState, String transactionState, String rawPayload, String actor,
                          Instant occurredAt) {

    public static PayoutEvent of(Payout payout, PayoutEventType type, PayoutStatus from, String payosCode,
                                 String payosDesc, String rawPayload, String actor, Instant now) {
        return new PayoutEvent(UUID.randomUUID(), payout.getId(), type, from, payout.getStatus(),
                payout.getAmount(), payosCode, truncate(payosDesc, 500), payout.getPayosApprovalState(),
                payout.getPayosTransactionState(), rawPayload, actor, now);
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
