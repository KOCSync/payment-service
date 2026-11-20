package com.influencer.payment.api.web.dto;

import com.influencer.payment.core.domain.model.PaymentEventType;
import com.influencer.payment.core.domain.model.PaymentStatus;
import com.influencer.payment.core.domain.model.PaymentTransaction;

import java.time.Instant;
import java.util.UUID;

/** 1 dòng nhật ký — không trả raw payload và số tài khoản người chuyển ra API công khai. */
public record PaymentTransactionResponse(
        UUID id,
        PaymentEventType eventType,
        PaymentStatus statusFrom,
        PaymentStatus statusTo,
        Long amount,
        String reference,
        Instant transactionAt,
        String counterAccountBankName,
        String gatewayCode,
        String gatewayDesc,
        Instant occurredAt) {

    public static PaymentTransactionResponse of(PaymentTransaction t) {
        return new PaymentTransactionResponse(t.id(), t.eventType(), t.statusFrom(), t.statusTo(), t.amount(),
                t.reference(), t.transactionAt(), t.counterAccountBankName(), t.gatewayCode(), t.gatewayDesc(),
                t.occurredAt());
    }
}
