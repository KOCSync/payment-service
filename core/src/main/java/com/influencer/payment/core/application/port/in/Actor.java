package com.influencer.payment.core.application.port.in;

import java.util.UUID;

/**
 * Người gọi API (lấy từ JWT identity-service).
 *
 * @param userId            claim {@code sub}
 * @param businessProfileId claim {@code business_profile_id} (null nếu không phải doanh nghiệp)
 * @param admin             role admin: xem / huỷ được mọi payment
 */
public record Actor(UUID userId, UUID businessProfileId, boolean admin) {
}
