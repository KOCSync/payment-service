package com.influencer.payment.core.domain.model;

import java.time.Instant;
import java.util.UUID;

/**
 * 1 dòng nhật ký giao dịch (append-only). Mọi lần gọi PayOS / nhận webhook đều ghi 1 dòng,
 * kể cả webhook sai chữ ký hoặc không khớp payment, để đối soát.
 *
 * @param paymentId     null khi không tìm thấy payment (webhook lạ / sai chữ ký)
 * @param amount        số tiền trong sự kiện (VND). Webhook: số tiền thực nhận
 * @param reference     mã tham chiếu giao dịch ngân hàng (webhook data.reference)
 * @param transactionAt thời điểm giao dịch theo PayOS (webhook data.transactionDateTime)
 * @param rawPayload    JSON gốc PayOS trả / gửi (đối soát; không chứa API key)
 * @param actorId       user thực hiện; null = hệ thống / PayOS
 */
public record PaymentTransaction(
        UUID id,
        UUID paymentId,
        Long orderCode,
        PaymentEventType eventType,
        PaymentStatus statusFrom,
        PaymentStatus statusTo,
        Long amount,
        String reference,
        Instant transactionAt,
        String counterAccountBankId,
        String counterAccountBankName,
        String counterAccountName,
        String counterAccountNumber,
        String gatewayCode,
        String gatewayDesc,
        Boolean signatureValid,
        String rawPayload,
        UUID actorId,
        Instant occurredAt) {

    /** Sự kiện không có thông tin ngân hàng (tạo link, huỷ, đồng bộ). */
    public static PaymentTransaction simple(Payment payment, PaymentEventType type, PaymentStatus from,
                                            String gatewayCode, String gatewayDesc, String rawPayload,
                                            UUID actorId, Instant now) {
        return new PaymentTransaction(UUID.randomUUID(), payment.getId(), payment.getOrderCode(), type, from,
                payment.getStatus(), payment.getAmount(), null, null, null, null, null, null,
                gatewayCode, gatewayDesc, null, rawPayload, actorId, now);
    }
}
