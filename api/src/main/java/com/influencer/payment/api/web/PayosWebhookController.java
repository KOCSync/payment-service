package com.influencer.payment.api.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencer.payment.core.application.port.in.PaymentUseCase;
import com.influencer.payment.core.application.port.in.PayosWebhook;
import com.influencer.payment.core.domain.model.PaymentEventType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Webhook PayOS — khai URL ở my.payos.vn → Kênh thanh toán → Webhook:
 * {@code https://api-ko-sync.io.vn/payment/api/v1/payments/webhook/payos}.
 * <p>
 * Không có JWT: xác thực bằng chữ ký HMAC (checksum key). Sai chữ ký → 400 (PAY_004).
 * Chữ ký đúng → luôn 200, kể cả orderCode lạ (PayOS gửi webhook test khi lưu URL), để PayOS không gửi lại.
 * Đọc body dạng chuỗi gốc để ghi nhật ký đúng như PayOS gửi. JSON hỏng → 400 REQ_002 (chỉ log độ dài, không log body).
 */
@RestController
@RequestMapping("/api/v1/payments/webhook")
public class PayosWebhookController {

    private static final Logger log = LoggerFactory.getLogger(PayosWebhookController.class);

    private final PaymentUseCase useCase;
    private final ObjectMapper mapper;

    public PayosWebhookController(PaymentUseCase useCase, ObjectMapper mapper) {
        this.useCase = useCase;
        this.mapper = mapper;
    }

    @PostMapping("/payos")
    public Map<String, Object> receive(@RequestBody String body) throws IOException {
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (JsonProcessingException e) {
            log.warn("PayOS webhook: body không phải JSON hợp lệ (length={})", body.length());
            throw new HttpMessageNotReadableException("Malformed PayOS webhook JSON", null, null);
        }
        Map<String, String> data = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> e : root.path("data").properties()) {
            data.put(e.getKey(), signValue(e.getValue()));
        }

        PaymentEventType result = useCase.handleWebhook(new PayosWebhook(
                text(root, "code"), text(root, "desc"),
                root.path("success").isBoolean() ? root.path("success").asBoolean() : null,
                data, text(root, "signature"), body));
        log.info("PayOS webhook orderCode={} → {}", data.get("orderCode"), result);
        return Map.of("success", true, "result", result.name());
    }

    /** Giá trị dùng để ký: chuỗi giữ nguyên, số giữ dạng gốc, null → null (ký thành ""). */
    private static String signValue(JsonNode value) {
        if (value == null || value.isNull() || value.isMissingNode()) {
            return null;
        }
        return value.isValueNode() ? value.asText() : value.toString();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }
}
