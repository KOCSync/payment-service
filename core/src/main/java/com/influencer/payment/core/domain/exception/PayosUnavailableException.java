package com.influencer.payment.core.domain.exception;

/** Không chắc PayOS đã xử lý chưa (lỗi mạng, timeout, 5xx, 429, chữ ký phản hồi sai, idempotency key trùng). */
public class PayosUnavailableException extends PayosException {
    public PayosUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
