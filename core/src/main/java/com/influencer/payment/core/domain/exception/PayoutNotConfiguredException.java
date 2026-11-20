package com.influencer.payment.core.domain.exception;

/** Chưa cấu hình kênh chi PayOS (PAYOS_PAYOUT_*) → tính năng chi tắt. */
public class PayoutNotConfiguredException extends DomainException {
    public PayoutNotConfiguredException() {
        super("Chưa cấu hình kênh chi PayOS (PAYOS_PAYOUT_CLIENT_ID / API_KEY / CHECKSUM_KEY)");
    }
}
