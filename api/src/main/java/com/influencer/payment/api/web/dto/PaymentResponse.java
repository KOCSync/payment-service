package com.influencer.payment.api.web.dto;

import com.influencer.payment.core.domain.model.Payment;
import com.influencer.payment.core.domain.model.PaymentStatus;

import java.time.Instant;
import java.util.UUID;

/**
 * checkoutUrl: mở trang thanh toán PayOS; qrCode: chuỗi VietQR để tự vẽ mã QR. latePaid / lateFromStatus: tiền về sau khi
 * hoá đơn đã huỷ / hết hạn (vẫn PAID, tính vào số đã nạp; dư thì hoàn khi quyết toán).
 */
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
        boolean latePaid,
        PaymentStatus lateFromStatus,
        Instant createdAt,
        Instant updatedAt) {

    public static PaymentResponse of(Payment p) {
        return new PaymentResponse(p.getId(), p.getOrderCode(), p.getAmount(), p.getCurrency(), p.getDescription(),
                p.getStatus(), p.getReferenceType(), p.getReferenceId(), p.getCheckoutUrl(), p.getQrCode(),
                p.getExpiredAt(), p.getPaidAt(), p.getStatusReason(), p.isLatePaid(), p.getLateFromStatus(),
                p.getCreatedAt(), p.getUpdatedAt());
    }
}
