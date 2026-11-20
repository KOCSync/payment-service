package com.influencer.payment.core.application.port.out;

import com.influencer.payment.core.domain.model.PaymentStatus;

import java.time.Instant;
import java.util.Map;

/**
 * PayOS merchant API. Lỗi mạng / PayOS trả code khác "00" → {@code PayosException}.
 */
public interface PayosGatewayPort {

    CreatedLink createLink(LinkRequest request);

    LinkInfo getLink(long orderCode);

    LinkInfo cancelLink(long orderCode, String reason);

    /** Verify chữ ký webhook bằng checksum key. */
    boolean isValidWebhookSignature(Map<String, String> data, String signature);

    record LinkRequest(long orderCode, long amount, String description, String returnUrl,
                       String cancelUrl, Instant expiredAt, String buyerName) {
    }

    /**
     * @param rawPayload JSON PayOS trả về (ghi nhật ký)
     */
    record CreatedLink(String paymentLinkId, String checkoutUrl, String qrCode, String gatewayCode,
                       String gatewayDesc, String rawPayload) {
    }

    /**
     * @param status     trạng thái PayOS đã quy về PaymentStatus; null = trạng thái trung gian
     *                   (vd PROCESSING) → không đổi
     * @param amountPaid số tiền PayOS ghi nhận đã nhận
     */
    record LinkInfo(PaymentStatus status, String gatewayStatus, long amountPaid, String gatewayCode,
                    String gatewayDesc, String rawPayload) {
    }
}
