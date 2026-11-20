package com.influencer.payment.infra.payos;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Cấu hình PayOS ({@code app.payos.*}). Thiếu key → app không khởi động (fail-fast):
 * thiếu checksum key thì không verify được webhook, ai cũng giả được "đã thanh toán".
 * Lấy 3 key ở my.payos.vn → Kênh thanh toán → Thông tin tích hợp.
 *
 * @param baseUrl     https://api-merchant.payos.vn
 * @param clientId    header x-client-id
 * @param apiKey      header x-api-key
 * @param checksumKey ký request tạo link + verify webhook (HMAC-SHA256)
 */
@Validated
@ConfigurationProperties(prefix = "app.payos")
public record PayosProperties(
        @NotBlank String baseUrl,
        @NotBlank(message = "PAYOS_CLIENT_ID là bắt buộc") String clientId,
        @NotBlank(message = "PAYOS_API_KEY là bắt buộc") String apiKey,
        @NotBlank(message = "PAYOS_CHECKSUM_KEY là bắt buộc") String checksumKey) {
}
