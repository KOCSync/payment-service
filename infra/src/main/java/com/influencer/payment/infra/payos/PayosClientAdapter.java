package com.influencer.payment.infra.payos;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencer.payment.core.application.port.out.PayosGatewayPort;
import com.influencer.payment.core.domain.exception.PayosException;
import com.influencer.payment.core.domain.model.PaymentStatus;
import com.influencer.payment.core.domain.util.PayosSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * PayOS merchant API v2 (https://payos.vn/docs/api/):
 * <ul>
 *   <li>POST /v2/payment-requests — tạo link (body ký HMAC 5 field)</li>
 *   <li>GET  /v2/payment-requests/{orderCode} — đọc trạng thái</li>
 *   <li>POST /v2/payment-requests/{orderCode}/cancel — huỷ link</li>
 * </ul>
 * Mọi response dạng {@code {code, desc, data, signature}}; code "00" = thành công.
 */
@Component
public class PayosClientAdapter implements PayosGatewayPort {

    private static final Logger log = LoggerFactory.getLogger(PayosClientAdapter.class);
    private static final String SUCCESS = "00";

    private final RestClient client;
    private final String checksumKey;
    private final ObjectMapper mapper;

    public PayosClientAdapter(PayosProperties properties, ObjectMapper mapper) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5_000);
        factory.setReadTimeout(15_000);
        this.client = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(factory)
                .defaultHeader("x-client-id", properties.clientId())
                .defaultHeader("x-api-key", properties.apiKey())
                .build();
        this.checksumKey = properties.checksumKey();
        this.mapper = mapper;
    }

    @Override
    public CreatedLink createLink(LinkRequest request) {
        Map<String, String> signed = new LinkedHashMap<>();
        signed.put("amount", String.valueOf(request.amount()));
        signed.put("cancelUrl", request.cancelUrl());
        signed.put("description", request.description());
        signed.put("orderCode", String.valueOf(request.orderCode()));
        signed.put("returnUrl", request.returnUrl());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("orderCode", request.orderCode());
        body.put("amount", request.amount());
        body.put("description", request.description());
        body.put("cancelUrl", request.cancelUrl());
        body.put("returnUrl", request.returnUrl());
        if (request.expiredAt() != null) {
            body.put("expiredAt", request.expiredAt().getEpochSecond());
        }
        if (request.buyerName() != null && !request.buyerName().isBlank()) {
            body.put("buyerName", request.buyerName());
        }
        body.put("signature", PayosSignature.sign(signed, checksumKey));

        String raw = call("tạo link", () -> client.post().uri("/v2/payment-requests")
                .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(String.class));
        JsonNode data = requireSuccess(raw, "tạo link");
        return new CreatedLink(text(data, "paymentLinkId"), text(data, "checkoutUrl"), text(data, "qrCode"),
                SUCCESS, text(parse(raw), "desc"), raw);
    }

    @Override
    public LinkInfo getLink(long orderCode) {
        String raw = call("đọc link", () -> client.get().uri("/v2/payment-requests/{id}", orderCode)
                .retrieve().body(String.class));
        return toInfo(raw, requireSuccess(raw, "đọc link"));
    }

    @Override
    public LinkInfo cancelLink(long orderCode, String reason) {
        String raw = call("huỷ link", () -> client.post().uri("/v2/payment-requests/{id}/cancel", orderCode)
                .contentType(MediaType.APPLICATION_JSON).body(Map.of("cancellationReason", reason))
                .retrieve().body(String.class));
        return toInfo(raw, requireSuccess(raw, "huỷ link"));
    }

    @Override
    public boolean isValidWebhookSignature(Map<String, String> data, String signature) {
        return PayosSignature.verify(data, signature, checksumKey);
    }

    // ------------------------------------------------------------------------------------------

    private LinkInfo toInfo(String raw, JsonNode data) {
        String status = text(data, "status");
        long amountPaid = data.path("amountPaid").asLong(0);
        return new LinkInfo(mapStatus(status), status, amountPaid, SUCCESS, text(parse(raw), "desc"), raw);
    }

    /** PayOS: PENDING / PROCESSING / PAID / CANCELLED / EXPIRED ... — trạng thái khác giữ nguyên. */
    static PaymentStatus mapStatus(String status) {
        if (status == null) {
            return null;
        }
        return switch (status) {
            case "PAID" -> PaymentStatus.PAID;
            case "CANCELLED" -> PaymentStatus.CANCELLED;
            case "EXPIRED" -> PaymentStatus.EXPIRED;
            case "PENDING" -> PaymentStatus.PENDING;
            default -> null;
        };
    }

    private String call(String action, Supplier<String> request) {
        try {
            return request.get();
        } catch (RestClientResponseException e) {
            log.warn("PayOS {} lỗi HTTP {}: {}", action, e.getStatusCode().value(), e.getResponseBodyAsString());
            throw new PayosException("PayOS " + action + " lỗi HTTP " + e.getStatusCode().value(), e);
        } catch (RestClientException e) {
            log.warn("PayOS {} không kết nối được: {}", action, e.getMessage());
            throw new PayosException("Không kết nối được PayOS (" + action + ")", e);
        }
    }

    private JsonNode requireSuccess(String raw, String action) {
        JsonNode root = parse(raw);
        String code = text(root, "code");
        if (!SUCCESS.equals(code) || root.path("data").isMissingNode() || root.path("data").isNull()) {
            throw new PayosException("PayOS " + action + " thất bại: " + code + " " + text(root, "desc"));
        }
        return root.path("data");
    }

    private JsonNode parse(String raw) {
        try {
            return raw == null ? mapper.createObjectNode() : mapper.readTree(raw);
        } catch (Exception e) {
            throw new PayosException("PayOS trả về JSON không hợp lệ", e);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }
}
