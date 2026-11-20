package com.influencer.payment.core.domain.model;

/**
 * Trạng thái thanh toán.
 * PENDING  : đã tạo (hoặc đang tạo) link PayOS, chờ người dùng chuyển khoản.
 * PAID     : PayOS báo đã nhận tiền (webhook có chữ ký hợp lệ hoặc đồng bộ trạng thái).
 * CANCELLED: người tạo huỷ link, hoặc PayOS báo đã huỷ.
 * EXPIRED  : link hết hạn mà chưa nhận tiền.
 * FAILED   : không tạo được link PayOS.
 */
public enum PaymentStatus {
    PENDING, PAID, CANCELLED, EXPIRED, FAILED
}
