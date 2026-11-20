package com.influencer.payment.core.application.port.in;

import java.util.Map;

/**
 * Webhook PayOS đã parse: {@code {code, desc, success, data:{...}, signature}}.
 *
 * @param data       mọi field của {@code data}, đã đổi sang chuỗi đúng cách PayOS ký
 *                   (số giữ nguyên dạng, null → null) — dùng cả để verify chữ ký
 * @param rawPayload JSON gốc, lưu vào nhật ký để đối soát
 */
public record PayosWebhook(
        String code,
        String desc,
        Boolean success,
        Map<String, String> data,
        String signature,
        String rawPayload) {
}
