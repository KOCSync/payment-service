package com.influencer.payment.infra.payos;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencer.payment.core.application.port.out.PayosPayoutGatewayPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Kênh chi PayOS — TUỲ CHỌN. 3 key trống = tắt chi hộ (API chi trả 503), phần nhận tiền vẫn chạy.
 * Điền thiếu (1–2 key) = cấu hình sai → dừng lúc khởi động.
 */
@Configuration
public class PayosPayoutConfig {

    private static final Logger log = LoggerFactory.getLogger(PayosPayoutConfig.class);

    @Bean
    PayosPayoutGatewayPort payosPayoutGateway(@Value("${app.payos.base-url}") String baseUrl,
                                              @Value("${app.payos.payout.client-id:}") String clientId,
                                              @Value("${app.payos.payout.api-key:}") String apiKey,
                                              @Value("${app.payos.payout.checksum-key:}") String checksumKey,
                                              @Value("${app.payos.payout.verify-response-signature:true}") boolean verify,
                                              ObjectMapper mapper) {
        int set = (blank(clientId) ? 0 : 1) + (blank(apiKey) ? 0 : 1) + (blank(checksumKey) ? 0 : 1);
        if (set == 0) {
            log.warn("PAYOS_PAYOUT_* trống — TẮT chi hộ PayOS");
            return PayosPayoutGatewayPort.NOT_CONFIGURED;
        }
        if (set < 3) {
            throw new IllegalStateException(
                    "Kênh chi PayOS cần đủ PAYOS_PAYOUT_CLIENT_ID, PAYOS_PAYOUT_API_KEY, PAYOS_PAYOUT_CHECKSUM_KEY");
        }
        if (!verify) {
            log.warn("PAYOS_PAYOUT_VERIFY_RESPONSE=false — KHÔNG kiểm tra chữ ký phản hồi kênh chi");
        }
        return new PayosPayoutClientAdapter(baseUrl, clientId, apiKey, checksumKey, verify, mapper);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
