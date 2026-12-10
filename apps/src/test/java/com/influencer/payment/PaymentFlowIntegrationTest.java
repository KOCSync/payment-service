package com.influencer.payment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.influencer.payment.api.web.ViewCompensationController;
import com.influencer.payment.core.application.port.out.ViewCompensationLedger;
import com.influencer.payment.core.application.service.ViewCompensationService;
import com.influencer.payment.core.domain.util.PayosSignature;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Luồng đầy đủ qua HTTP: tạo link (PayosClientAdapter thật gọi PayOS giả) → webhook → PAID → nhật ký.
 * DB H2 (schema do Hibernate tạo); changelog Postgres kiểm ở database-migration.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PaymentFlowIntegrationTest {

    private static final String CHECKSUM = "test-checksum-key";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final AtomicReference<JsonNode> lastCreateBody = new AtomicReference<>();
    private static final AtomicReference<String> lastClientId = new AtomicReference<>();
    private static final HttpServer payos = startFakePayos();

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ApplicationContext context;

    private final UUID businessUser = UUID.randomUUID();

    @DynamicPropertySource
    static void payosUrl(DynamicPropertyRegistry registry) {
        registry.add("app.payos.base-url", () -> "http://localhost:" + payos.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        payos.stop(0);
    }

    @Test
    void simulationEndpointsAndLedgerAreDisabledByDefault() {
        assertThat(context.getBeansOfType(ViewCompensationController.class)).isEmpty();
        assertThat(context.getBeansOfType(ViewCompensationService.class)).isEmpty();
        assertThat(context.getBeansOfType(ViewCompensationLedger.class)).isEmpty();
    }

    @Test
    void createPayWebhookAndAudit() throws Exception {
        String created = mvc.perform(post("/api/v1/payments").with(user(businessUser, "business"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":50000,\"description\":\"Nap tien chien dich\",\"referenceType\":\"CAMPAIGN\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.checkoutUrl").value("https://pay.payos.vn/web/link123"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode payment = JSON.readTree(created);
        String id = payment.get("id").asText();
        long orderCode = payment.get("orderCode").asLong();

        // Request gửi PayOS: đúng header + chữ ký 5 field
        JsonNode body = lastCreateBody.get();
        assertThat(lastClientId.get()).isEqualTo("test-client");
        Map<String, String> signed = new LinkedHashMap<>();
        for (String f : new String[]{"amount", "cancelUrl", "description", "orderCode", "returnUrl"}) {
            signed.put(f, body.get(f).asText());
        }
        assertThat(PayosSignature.verify(signed, body.get("signature").asText(), CHECKSUM)).isTrue();
        assertThat(body.get("expiredAt").asLong()).isPositive();

        // Webhook hợp lệ → PAID, gửi lại → DUPLICATE
        String hook = webhook(orderCode, 50_000, true);
        mvc.perform(post("/api/v1/payments/webhook/payos").contentType(MediaType.APPLICATION_JSON).content(hook))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result").value("WEBHOOK_PAID"));
        mvc.perform(post("/api/v1/payments/webhook/payos").contentType(MediaType.APPLICATION_JSON).content(hook))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result").value("WEBHOOK_DUPLICATE"));

        // Sai chữ ký → 400, không đổi gì
        mvc.perform(post("/api/v1/payments/webhook/payos").contentType(MediaType.APPLICATION_JSON)
                        .content(webhook(orderCode, 50_000, false)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PAY_004"));

        // Webhook test khi lưu URL ở PayOS (orderCode lạ) → 200
        mvc.perform(post("/api/v1/payments/webhook/payos").contentType(MediaType.APPLICATION_JSON)
                        .content(webhook(123, 3_000, true)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result").value("WEBHOOK_UNKNOWN_ORDER"));

        mvc.perform(get("/api/v1/payments/" + id).with(user(businessUser, "business")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAID"))
                .andExpect(jsonPath("$.paidAt").value("2026-11-20T02:58:00Z"));

        mvc.perform(get("/api/v1/payments/" + id + "/transactions").with(user(businessUser, "business")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].eventType").value("LINK_CREATED"))
                .andExpect(jsonPath("$[1].eventType").value("WEBHOOK_PAID"))
                .andExpect(jsonPath("$[1].reference").value("FT2611200001"))
                .andExpect(jsonPath("$[2].eventType").value("WEBHOOK_DUPLICATE"));

        mvc.perform(get("/api/v1/payments/mine").with(user(businessUser, "business")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(id));

        // Người khác không xem được; internal API cần secret
        mvc.perform(get("/api/v1/payments/" + id).with(user(UUID.randomUUID(), "business")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/internal/payments/" + id).header("X-Internal-Secret", "test-internal-secret"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
        mvc.perform(get("/api/v1/internal/payments/" + id).header("X-Internal-Secret", "wrong"))
                .andExpect(status().isForbidden());
    }

    @Test
    void rolesAndValidation() throws Exception {
        mvc.perform(post("/api/v1/payments").with(user(UUID.randomUUID(), "koc"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":50000}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/payments").with(user(businessUser, "business"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":500,\"description\":\"Nạp tiền có dấu và quá dài 25 ký tự\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.amount").exists())
                .andExpect(jsonPath("$.errors.description").exists());
        mvc.perform(get("/api/v1/payments/mine")).andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------------------------------------

    private static RequestPostProcessor user(UUID userId, String role) {
        return SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(j -> j.subject(userId.toString()).claim("role", role))
                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority(
                        "ROLE_" + role.toUpperCase()));
    }

    /** Body webhook giống PayOS (số là number JSON), ký trên mọi field của data. */
    private static String webhook(long orderCode, long amount, boolean valid) throws IOException {
        ObjectNode data = JSON.createObjectNode();
        data.put("orderCode", orderCode);
        data.put("amount", amount);
        data.put("description", "Nap tien chien dich");
        data.put("accountNumber", "12345678");
        data.put("reference", "FT2611200001");
        data.put("transactionDateTime", "2026-11-20 09:58:00");
        data.put("currency", "VND");
        data.put("paymentLinkId", "link123");
        data.put("code", "00");
        data.put("desc", "success");
        data.put("counterAccountBankId", "970415");
        data.putNull("counterAccountBankName");
        data.put("counterAccountName", "NGUYEN VAN A");
        data.put("counterAccountNumber", "190312345678");
        data.putNull("virtualAccountName");
        data.putNull("virtualAccountNumber");

        Map<String, String> fields = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> e : data.properties()) {
            fields.put(e.getKey(), e.getValue().isNull() ? null : e.getValue().asText());
        }
        ObjectNode root = JSON.createObjectNode();
        root.put("code", "00");
        root.put("desc", "success");
        root.put("success", true);
        root.set("data", data);
        root.put("signature", valid ? PayosSignature.sign(fields, CHECKSUM) : "00".repeat(32));
        return JSON.writeValueAsString(root);
    }

    private static HttpServer startFakePayos() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/v2/payment-requests", exchange -> {
                byte[] in = exchange.getRequestBody().readAllBytes();
                if (in.length > 0) {
                    lastCreateBody.set(JSON.readTree(in));
                }
                lastClientId.set(exchange.getRequestHeaders().getFirst("x-client-id"));
                byte[] out = ("{\"code\":\"00\",\"desc\":\"success\",\"data\":{\"paymentLinkId\":\"link123\","
                        + "\"checkoutUrl\":\"https://pay.payos.vn/web/link123\",\"qrCode\":\"000201010212\","
                        + "\"status\":\"PENDING\"},\"signature\":\"x\"}").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, out.length);
                exchange.getResponseBody().write(out);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
