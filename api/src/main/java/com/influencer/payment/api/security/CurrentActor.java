package com.influencer.payment.api.security;

import com.influencer.payment.core.application.port.in.Actor;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

/** Đổi JWT identity-service → Actor (sub, business_profile_id, role). */
public final class CurrentActor {

    private CurrentActor() {
    }

    public static Actor from(Jwt jwt) {
        return new Actor(UUID.fromString(jwt.getSubject()),
                uuidOrNull(jwt.getClaimAsString("business_profile_id")),
                "admin".equalsIgnoreCase(jwt.getClaimAsString("role")));
    }

    private static UUID uuidOrNull(String value) {
        try {
            return value == null || value.isBlank() ? null : UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
