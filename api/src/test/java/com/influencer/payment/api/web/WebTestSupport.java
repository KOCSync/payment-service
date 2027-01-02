package com.influencer.payment.api.web;

import com.influencer.payment.core.domain.model.BusinessPayoutAccount;
import com.influencer.payment.core.domain.model.Payment;
import com.influencer.payment.core.domain.model.PaymentStatus;
import com.influencer.payment.core.domain.model.Payout;
import com.influencer.payment.core.domain.model.PayoutStatus;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

/** JWT giả (không gọi JWKS) + dữ liệu mẫu cho test request đầu vào. */
final class WebTestSupport {

    static final UUID USER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    static final UUID BUSINESS_PROFILE_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    static final Instant NOW = Instant.parse("2026-12-31T10:00:00Z");
    static final String INTERNAL_SECRET = "test-internal-secret";
    static final String PAYOUT_SECRET = "test-payout-secret-0123456789abcdef";

    /** Các giá trị UUID sai định dạng cho path / body. */
    static final String[] BAD_UUIDS = {"abc", "123", "11111111-1111-1111-1111", "zzzzzzzz-zzzz-zzzz-zzzz-zzzzzzzzzzzz"};

    private WebTestSupport() {
    }

    static RequestPostProcessor asRole(String role) {
        return jwt().jwt(j -> j.subject(USER_ID.toString()).claim("role", role)
                        .claim("business_profile_id", BUSINESS_PROFILE_ID.toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_" + role.toUpperCase()));
    }

    static RequestPostProcessor business() {
        return asRole("business");
    }

    static RequestPostProcessor admin() {
        return asRole("admin");
    }

    static RequestPostProcessor koc() {
        return asRole("koc");
    }

    /** JWT hợp lệ nhưng không có claim role → không có authority nào. */
    static RequestPostProcessor noRole() {
        return jwt().jwt(j -> j.subject(USER_ID.toString())).authorities(List.of());
    }

    static Payment payment(UUID id, PaymentStatus status) {
        return Payment.restore(id, 123456L, USER_ID, BUSINESS_PROFILE_ID, "CAMPAIGN", UUID.randomUUID(), 50_000L,
                "VND", "KOSYNC 123456", status, "link-1", "https://pay.payos.vn/web/link-1", "qr-data",
                NOW.plusSeconds(900), null, null, null, null, NOW, USER_ID, NOW, USER_ID);
    }

    static Payout payout(UUID id, PayoutStatus status) {
        return Payout.restore(id, "ref-" + id, 100_000L, "Chi KOC", "970415", "0123456789",
                List.of("koc"), "CAMPAIGN_TASK", "task-1", UUID.randomUUID(), "admin:" + USER_ID, NOW, status,
                null, null, null, "NGUYEN VAN A", null, null, null, 1, NOW, NOW, null, NOW);
    }

    static BusinessPayoutAccount businessAccount() {
        return BusinessPayoutAccount.restore(UUID.randomUUID(), BUSINESS_PROFILE_ID, "970415", "0123456789",
                "CONG TY A", NOW, NOW);
    }
}
