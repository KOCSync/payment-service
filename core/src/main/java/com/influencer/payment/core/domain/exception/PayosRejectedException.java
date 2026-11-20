package com.influencer.payment.core.domain.exception;

/** PayOS trả lỗi nghiệp vụ rõ ràng (code khác "00") → chắc chắn chưa chi tiền. */
public class PayosRejectedException extends PayosException {

    private final String code;

    public PayosRejectedException(String code, String message) {
        super("PayOS từ chối: " + code + " " + message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
