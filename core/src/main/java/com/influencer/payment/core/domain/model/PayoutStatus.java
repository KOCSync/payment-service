package com.influencer.payment.core.domain.model;

/**
 * Trạng thái lệnh chi (của payment-service, suy ra từ trạng thái giao dịch PayOS).
 * <ul>
 *   <li>PENDING — đã lưu, chưa chắc PayOS nhận (chưa gửi / gửi lỗi mạng). Job đối soát sẽ tra theo referenceId
 *       rồi gửi lại với CÙNG idempotency key → không bao giờ chi 2 lần.</li>
 *   <li>PROCESSING — PayOS đã nhận (RECEIVED / PROCESSING / ON_HOLD).</li>
 *   <li>SUCCEEDED / FAILED / CANCELLED — kết thúc. REVERSED — đã chi rồi bị hoàn lại.</li>
 * </ul>
 */
public enum PayoutStatus {
    PENDING, PROCESSING, SUCCEEDED, FAILED, CANCELLED, REVERSED;

    public boolean isFinal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELLED || this == REVERSED;
    }
}
