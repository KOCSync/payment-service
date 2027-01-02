package com.influencer.payment.core.domain.model;

/** Loại sự kiện ghi vào nhật ký giao dịch (payment_transactions). */
public enum PaymentEventType {
    /** Tạo link PayOS thành công. */
    LINK_CREATED,
    /** Gọi PayOS tạo link thất bại → payment FAILED. */
    LINK_CREATE_FAILED,
    /** Webhook hợp lệ, đã nhận tiền → PAID. */
    WEBHOOK_PAID,
    /**
     * Webhook hợp lệ, đã nhận tiền nhưng về trễ (hoá đơn đã CANCELLED / EXPIRED, hoặc giờ chuyển khoản sau hạn link)
     * → PAID, đánh dấu {@code late_from_status}. Tính vào số đã nạp một lần; dư thì hoàn cho Business khi quyết toán.
     */
    WEBHOOK_LATE_PAID,
    /** Webhook hợp lệ nhưng payment đã PAID trước đó (PayOS gửi lại). */
    WEBHOOK_DUPLICATE,
    /** Webhook hợp lệ nhưng code khác "00" (giao dịch không thành công). */
    WEBHOOK_FAILED,
    /** Webhook hợp lệ nhưng số tiền nhận nhỏ hơn số tiền cần thanh toán. */
    WEBHOOK_AMOUNT_MISMATCH,
    /** Webhook hợp lệ nhưng không có payment với orderCode này (vd webhook test khi xác nhận URL). */
    WEBHOOK_UNKNOWN_ORDER,
    /** Webhook sai chữ ký → bỏ qua, không đổi trạng thái. */
    WEBHOOK_INVALID_SIGNATURE,
    /** Người tạo / admin huỷ link. */
    CANCELLED,
    /** Đồng bộ trạng thái chủ động từ PayOS (GET payment-requests). */
    STATUS_SYNCED
}
