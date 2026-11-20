package com.influencer.payment.infra.payos;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.influencer.payment.core.application.port.out.PayosPayoutGatewayPort;
import com.influencer.payment.core.domain.exception.PayosRejectedException;
import com.influencer.payment.core.domain.exception.PayosUnavailableException;
import com.influencer.payment.core.domain.model.Payout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Kênh chi PayOS (theo docs https://payos.vn/docs/api/ + SDK payos-lib-node):
 * <ul>
 *   <li>POST /v1/payouts/ — header x-idempotency-key, x-signature (ký body); phản hồi ký ở header x-signature (ký data)</li>
 *   <li>GET  /v1/payouts/{id}, GET /v1/payouts?referenceId= — phản hồi ký header x-signature</li>
 *   <li>GET  /v1/payouts-account/balance</li>
 * </ul>
 * Kênh chi có client id / api key / checksum key RIÊNG (tạo ở my.payos.vn → Kênh chuyển tiền).
 * IP gọi đi (IP VPS BE) phải có trong danh sách IP của kênh.
 */
public class PayosPayoutClientAdapter implements PayosPayoutGatewayPort {

    private static final Logger log = LoggerFactory.getLogger(PayosPayoutClientAdapter.class);
    private static final String SUCCESS = "00";

    private final RestClient client;
    private final String checksumKey;
    private final boolean verifyResponse;
    private final ObjectMapper mapper;

    public PayosPayoutClientAdapter(String baseUrl, String clientId, String apiKey, String checksumKey,
                                    boolean verifyResponse, ObjectMapper mapper) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5_000);
        factory.setReadTimeout(20_000);
        this.client = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .defaultHeader("x-client-id", clientId)
                .defaultHeader("x-api-key", apiKey)
                .build();
        this.checksumKey = checksumKey;
        this.verifyResponse = verifyResponse;
        this.mapper = mapper;
    }

    @Override
    public boolean isConfigured() {
        return true;
    }

    @Override
    public Payout.Remote submit(PayoutRequest request, String idempotencyKey) {
        ObjectNode body = mapper.createObjectNode();
        body.put("referenceId", request.referenceId());
        body.put("amount", request.amount());
        body.put("description", request.description());
        body.put("toBin", request.toBin());
        body.put("toAccountNumber", request.toAccountNumber());
        if (request.category() != null && !request.category().isEmpty()) {
            body.set("category", mapper.valueToTree(request.category()));
        }
        String signature = PayosPayoutSignature.sign(body, checksumKey, mapper);
        String json = body.toString(); // gửi đúng chuỗi đã ký
        ResponseEntity<String> resp = call("tạo lệnh chi", () -> client.post().uri("/v1/payouts/")
                .contentType(MediaType.APPLICATION_JSON)
                .header("x-idempotency-key", idempotencyKey)
                .header("x-signature", signature)
                .body(json)
                .retrieve().toEntity(String.class));
        return toRemote(dataOf(resp, "tạo lệnh chi"), resp.getBody());
    }

    @Override
    public Payout.Remote get(String payosPayoutId) {
        ResponseEntity<String> resp = call("đọc lệnh chi", () -> client.get().uri("/v1/payouts/{id}", payosPayoutId)
                .retrieve().toEntity(String.class));
        return toRemote(dataOf(resp, "đọc lệnh chi"), resp.getBody());
    }

    @Override
    public Optional<Payout.Remote> findByReferenceId(String referenceId) {
        ResponseEntity<String> resp = call("tra lệnh chi", () -> client.get()
                .uri(u -> u.path("/v1/payouts").queryParam("referenceId", referenceId).queryParam("limit", 1).build())
                .retrieve().toEntity(String.class));
        JsonNode data = dataOf(resp, "tra lệnh chi");
        for (JsonNode p : data.path("payouts")) {
            if (referenceId.equals(text(p, "referenceId"))) {
                return Optional.of(toRemote(p, resp.getBody()));
            }
        }
        return Optional.empty();
    }

    @Override
    public Map<String, Object> balance() {
        ResponseEntity<String> resp = call("đọc số dư", () -> client.get().uri("/v1/payouts-account/balance")
                .retrieve().toEntity(String.class));
        JsonNode root = parse(resp.getBody());
        requireSuccessCode(root, "đọc số dư");
        return mapper.convertValue(root.path("data"), new com.fasterxml.jackson.core.type.TypeReference<>() { });
    }

    // ------------------------------------------------------------------------------------------

    private JsonNode dataOf(ResponseEntity<String> resp, String action) {
        JsonNode root = parse(resp.getBody());
        requireSuccessCode(root, action);
        JsonNode data = root.path("data");
        if (data.isMissingNode() || data.isNull()) {
            throw new PayosUnavailableException("PayOS " + action + ": thiếu data", null);
        }
        if (verifyResponse) {
            String sig = resp.getHeaders().getFirst("x-signature");
            if (!PayosPayoutSignature.verify(data, sig, checksumKey, mapper)) {
                // Không tin dữ liệu → coi như chưa biết kết quả, KHÔNG đánh dấu thất bại
                log.warn("PayOS {}: chữ ký phản hồi không hợp lệ", action);
                throw new PayosUnavailableException("PayOS " + action + ": chữ ký phản hồi không hợp lệ", null);
            }
        }
        return data;
    }

    private void requireSuccessCode(JsonNode root, String action) {
        String code = text(root, "code");
        if (!SUCCESS.equals(code)) {
            throw rejectedOrUnknown(code, text(root, "desc"), action);
        }
    }

    /**
     * Lỗi nghiệp vụ → từ chối (chưa chi). Riêng idempotency key trùng = PayOS ĐÃ nhận trước đó → chưa biết, đối soát.
     */
    private RuntimeException rejectedOrUnknown(String code, String desc, String action) {
        String d = desc == null ? "" : desc;
        if (d.toLowerCase(java.util.Locale.ROOT).contains("idempotency")) {
            return new PayosUnavailableException("PayOS " + action + ": " + code + " " + d, null);
        }
        return new PayosRejectedException(code, d);
    }

    private ResponseEntity<String> call(String action, Supplier<ResponseEntity<String>> request) {
        try {
            return request.get();
        } catch (RestClientResponseException e) {
            HttpStatusCode status = e.getStatusCode();
            JsonNode body = parseQuietly(e.getResponseBodyAsString());
            String code = body == null ? null : text(body, "code");
            String desc = body == null ? null : text(body, "desc");
            log.warn("PayOS {} lỗi HTTP {} code={} desc={}", action, status.value(), code, desc);
            if (status.is5xxServerError() || status.value() == 429 || code == null) {
                throw new PayosUnavailableException("PayOS " + action + " lỗi HTTP " + status.value(), e);
            }
            throw rejectedOrUnknown(code, desc, action);
        } catch (RestClientException e) {
            log.warn("PayOS {} không kết nối được: {}", action, e.getMessage());
            throw new PayosUnavailableException("Không kết nối được PayOS (" + action + ")", e);
        }
    }

    private Payout.Remote toRemote(JsonNode payout, String raw) {
        JsonNode tx = payout.path("transactions");
        JsonNode first = tx.isArray() && !tx.isEmpty() ? tx.get(0)
                : tx.isObject() && tx.size() > 0 ? tx.elements().next() : null;
        return new Payout.Remote(text(payout, "id"), text(payout, "referenceId"), text(payout, "approvalState"),
                first == null ? null : text(first, "state"),
                first == null ? null : text(first, "toAccountName"),
                first == null ? null : text(first, "reference"),
                first == null ? null : text(first, "errorCode"),
                first == null ? null : text(first, "errorMessage"),
                raw);
    }

    private JsonNode parse(String raw) {
        JsonNode node = parseQuietly(raw);
        if (node == null) {
            throw new PayosUnavailableException("PayOS trả về JSON không hợp lệ", null);
        }
        return node;
    }

    private JsonNode parseQuietly(String raw) {
        try {
            return raw == null || raw.isBlank() ? null : mapper.readTree(raw);
        } catch (Exception e) {
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isMissingNode() || v.isNull() ? null : v.asText();
    }
}
