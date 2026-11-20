package com.influencer.payment.api.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param jwkSetUri      JWKS của identity-service (verify RS256)
 * @param allowedOrigins CORS origins, phân cách bằng dấu phẩy
 */
@ConfigurationProperties(prefix = "app.security")
public record WebSecurityProperties(String jwkSetUri, String allowedOrigins) {
}
