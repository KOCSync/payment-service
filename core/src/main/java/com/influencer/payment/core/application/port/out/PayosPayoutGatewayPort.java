package com.influencer.payment.core.application.port.out;

import com.influencer.payment.core.domain.model.Payout;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Kênh chi hộ PayOS (https://payos.vn/docs/api/ — "Lệnh chi", "Tài khoản chi").
 * Lỗi rõ ràng → {@code PayosRejectedException}; không chắc kết quả → {@code PayosUnavailableException}.
 */
public interface PayosPayoutGatewayPort {

    boolean isConfigured();

    /** POST /v1/payouts (header x-idempotency-key, x-signature). */
    Payout.Remote submit(PayoutRequest request, String idempotencyKey);

    /** GET /v1/payouts/{payoutId}. */
    Payout.Remote get(String payosPayoutId);

    /** GET /v1/payouts?referenceId= — tra lệnh chi khi không biết PayOS đã nhận chưa. */
    Optional<Payout.Remote> findByReferenceId(String referenceId);

    /** GET /v1/payouts-account/balance — trả nguyên data của PayOS. */
    Map<String, Object> balance();

    record PayoutRequest(String referenceId, long amount, String description, String toBin,
                         String toAccountNumber, List<String> category) {
    }

    PayosPayoutGatewayPort NOT_CONFIGURED = new PayosPayoutGatewayPort() {
        @Override public boolean isConfigured() { return false; }
        @Override public Payout.Remote submit(PayoutRequest request, String key) { throw new IllegalStateException(); }
        @Override public Payout.Remote get(String id) { throw new IllegalStateException(); }
        @Override public Optional<Payout.Remote> findByReferenceId(String ref) { throw new IllegalStateException(); }
        @Override public Map<String, Object> balance() { throw new IllegalStateException(); }
    };
}
