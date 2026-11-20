package com.influencer.payment.api.web.dto;

import com.influencer.payment.core.domain.model.Payment;
import com.influencer.payment.core.domain.model.PaymentStatus;

import java.time.Instant;
import java.util.UUID;

/** checkoutUrl: mở trang thanh toán PayOS; qrCode: chuỗi VietQR để tự vẽ mã QR. */
public record PaymentResponse(
        UUID id,
        long orderCode,
        long amount,
        String currency,
        String description,
        PaymentStatus status,
        String referenceType,
        UUID referenceId,
        String checkoutUrl,
        String qrCode,
        Instant expiredAt,
        Instant paidAt,
        String statusReason,
        Instant createdAt,
        Instant updatedAt) {

    public static PaymentResponse of(Payment p) {
        return new PaymentResponse(p.getId(), p.getOrderCode(), p.getAmount(), p.getCurrency(), p.getDescription(),
                p.getStatus(), p.getReferenceType(), p.getReferenceId(), p.getCheckoutUrl(), p.getQrCode(),
                p.getExpiredAt(), p.getPaidAt(), p.getStatusReason(), p.getCreatedAt(), p.getUpdatedAt());
    }
}
