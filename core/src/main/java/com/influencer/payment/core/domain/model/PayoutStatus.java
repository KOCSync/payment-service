package com.influencer.payment.core.domain.model;

/**
 * Trạng thái lệnh chi (của payment-service, suy ra từ trạng thái giao dịch PayOS).
 * <ul>
 *   <li>PENDING — đã lưu, chưa chắc PayOS nhận (chưa gửi / gửi lỗi mạng). Job đối soát sẽ tra theo referenceId
 *       rồi gửi lại với CÙNG idempotency key → không bao giờ chi 2 lần.</li>
 *   <li>PROCESSING — PayOS đã nhận (RECEIVED / PROCESSING / ON_HOLD).</li>
 *   <li>SUCCEEDED / FAILED / CANCELLED — kết thúc. REVERSED — đã chi rồi bị ngân hàng trả lại.</li>
 * </ul>
 * FAILED / CANCELLED / REVERSED = tiền không tới người nhận: không còn giữ kinh phí và được tạo lệnh chi mới cho cùng
 * đối tượng ({@link #releasesFunds()}).
 */
public enum PayoutStatus {
    PENDING, PROCESSING, SUCCEEDED, FAILED, CANCELLED, REVERSED;

    public boolean isFinal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELLED || this == REVERSED;
    }

    /** Lệnh chi coi như thất bại (người nhận không giữ tiền): không giữ kinh phí, không chặn lệnh chi mới. */
    public boolean releasesFunds() {
        return this == FAILED || this == CANCELLED || this == REVERSED;
    }
}
