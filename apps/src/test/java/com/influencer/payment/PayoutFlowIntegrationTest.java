package com.influencer.payment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.influencer.payment.core.application.port.in.PayoutUseCase;
import com.influencer.payment.infra.payos.PayosPayoutSignature;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Chi hộ qua HTTP: PayosPayoutClientAdapter thật ↔ PayOS giả (kiểm chữ ký request, ký phản hồi). */
@SpringBootTest(properties = {
        "app.payos.payout.client-id=payout-client",
        "app.payos.payout.api-key=payout-api-key",
        "app.payos.payout.checksum-key=" + PayoutFlowIntegrationTest.PAYOUT_KEY,
        "app.payout.internal-secret=" + PayoutFlowIntegrationTest.PAYOUT_SECRET,
        "app.payout.reconcile-enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PayoutFlowIntegrationTest {

    static final String PAYOUT_KEY = "payout-checksum-key";
    static final String PAYOUT_SECRET = "payout-secret-0123456789abcdef0123456789";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, ObjectNode> payouts = new ConcurrentHashMap<>();
    private static final List<String> idempotencyKeys = new CopyOnWriteArrayList<>();
    private static final List<String> badSignatures = new CopyOnWriteArrayList<>();
    private static volatile String nextState = "PROCESSING";
    private static volatile boolean signResponses = true;
    private static final HttpServer payos = startFakePayos();

    @Autowired
    private MockMvc mvc;
    @Autowired
    private PayoutUseCase payoutUseCase;

    @DynamicPropertySource
    static void payosUrl(DynamicPropertyRegistry registry) {
        registry.add("app.payos.base-url", () -> "http://localhost:" + payos.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        payos.stop(0);
    }

    @Test
    void adminCreatesPayoutThenSyncsToSucceeded() throws Exception {
        nextState = "PROCESSING";
        String body = mvc.perform(post("/api/v1/payouts").with(role("admin"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"amount":150000,"description":"Chi tra KOC T11","toBin":"970415",
                                 "toAccountNumber":"0123456789","category":["koc_payout"],
                                 "sourceType":"CAMPAIGN_TASK","sourceId":"task-1"}"""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PROCESSING"))
                .andExpect(jsonPath("$.toAccountNumberMasked").value("******6789"))
                .andExpect(jsonPath("$.toAccountName").value("NGUYEN VAN A"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String id = JSON.readTree(body).get("id").asText();
        assertThat(badSignatures).isEmpty();
        assertThat(idempotencyKeys).contains(id);

        // Cùng việc chi lần 2 → 409
        mvc.perform(post("/api/v1/payouts").with(role("admin")).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"amount":150000,"description":"Chi tra KOC T11","toBin":"970415",
                                 "toAccountNumber":"0123456789","sourceType":"CAMPAIGN_TASK","sourceId":"task-1"}"""))
                .andExpect(status().isConflict());

        nextState = "SUCCEEDED";
        mvc.perform(post("/api/v1/payouts/" + id + "/sync").with(role("admin")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.bankReference").value("FT26112000001"));

        mvc.perform(get("/api/v1/payouts/" + id + "/events").with(role("admin")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].eventType").value("CREATED"))
                .andExpect(jsonPath("$[1].eventType").value("SUBMITTED"))
                .andExpect(jsonPath("$[2].eventType").value("STATUS_SYNCED"))
                .andExpect(jsonPath("$[2].statusTo").value("SUCCEEDED"));

        mvc.perform(get("/api/v1/payouts").param("status", "SUCCEEDED").with(role("admin")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(id));
        mvc.perform(get("/api/v1/payouts/balance").with(role("admin")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.balance").value(5000000));
    }

    @Test
    void badResponseSignatureKeepsPendingThenReconcileRecovers() throws Exception {
        nextState = "PROCESSING";
        signResponses = false;
        String body = mvc.perform(post("/api/v1/payouts").with(role("admin")).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"amount":20000,"description":"Chi thu","toBin":"970436","toAccountNumber":"99998888"}"""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String id = JSON.readTree(body).get("id").asText();
        int before = payouts.size();

        signResponses = true;
        mvc.perform(post("/api/v1/payouts/" + id + "/sync").with(role("admin")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PROCESSING"));
        assertThat(payouts).hasSize(before); // tra theo referenceId, không tạo lệnh chi thứ 2
    }

    @Test
    void permissionsAndInternalApi() throws Exception {
        String req = """
                {"amount":30000,"description":"Chi KOC","toBin":"970415","toAccountNumber":"11112222",
                 "sourceType":"CAMPAIGN_TASK","sourceId":"task-9"}""";
        mvc.perform(post("/api/v1/payouts").with(role("business")).contentType(MediaType.APPLICATION_JSON).content(req))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/internal/payouts").contentType(MediaType.APPLICATION_JSON).content(req)
                        .header("X-Payout-Secret", "wrong"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/internal/payouts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":30000,\"description\":\"x\",\"toBin\":\"970415\",\"toAccountNumber\":\"11112222\"}")
                        .header("X-Payout-Secret", PAYOUT_SECRET))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/internal/payouts").contentType(MediaType.APPLICATION_JSON).content(req)
                        .header("X-Payout-Secret", PAYOUT_SECRET).header("X-Caller", "campaign-service"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.requestedBy").value("service:campaign-service"));
        mvc.perform(post("/api/v1/payouts").with(role("admin")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":30000,\"description\":\"Chi có dấu\",\"toBin\":\"97\",\"toAccountNumber\":\"1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.description").exists())
                .andExpect(jsonPath("$.errors.toBin").exists());
        assertThat(payoutUseCase.reconcileDue()).isGreaterThanOrEqualTo(0);
    }

    @Test
    void sourceLookupsIncludeSplitPartsOfTheAskedIdsOnly() throws Exception {
        nextState = "SUCCEEDED";
        String base = UUID.randomUUID().toString();
        String other = UUID.randomUUID().toString();
        for (String sid : List.of(base, base + ":2", base + ":3", other + ":2", base + "x", base + "x:2")) {
            payoutUseCase.create(new com.influencer.payment.core.application.port.in.CreatePayoutCommand(30000,
                    "Chi KOC", "970415", "0123456789", List.of(), "CAMPAIGN_INVITATION", sid, null, 0), "test");
        }
        assertThat(payoutUseCase.allBySource("CAMPAIGN_INVITATION", List.of(base)))
                .extracting(com.influencer.payment.core.domain.model.Payout::getSourceId)
                .containsExactlyInAnyOrder(base, base + ":2", base + ":3");
        assertThat(payoutUseCase.allBySource("CAMPAIGN_TASK", List.of(base))).isEmpty();
        assertThat(payoutUseCase.succeededBySource("CAMPAIGN_INVITATION", List.of(base, other))).hasSize(4);

        // Analytics: phần n trả về sourceId gốc để gom đúng theo id đã hỏi
        mvc.perform(post("/api/v1/internal/stats/payouts/by-source").header("X-Internal-Secret", "test-internal-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sourceType\":\"CAMPAIGN_INVITATION\",\"sourceIds\":[\"" + base + "\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[?(@.sourceId != '" + base + "')]").isEmpty());
    }

    // ------------------------------------------------------------------------------------------

    private static RequestPostProcessor role(String role) {
        return SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(j -> j.subject(UUID.randomUUID().toString()).claim("role", role))
                .authorities(new SimpleGrantedAuthority("ROLE_" + role.toUpperCase()));
    }

    private static ObjectNode payoutData(String payosId, JsonNode req) {
        ObjectNode d = JSON.createObjectNode();
        d.put("id", payosId);
        d.put("referenceId", req.get("referenceId").asText());
        d.set("category", req.has("category") ? req.get("category") : JSON.nullNode());
        d.put("approvalState", "SUCCEEDED".equals(nextState) ? "COMPLETED" : "PROCESSING");
        d.put("createdAt", "2026-11-20T10:00:00+07:00");
        ArrayNode txs = d.putArray("transactions");
        ObjectNode t = txs.addObject();
        t.put("id", payosId + "-tx");
        t.put("referenceId", req.get("referenceId").asText());
        t.put("amount", req.get("amount").asLong());
        t.put("description", req.get("description").asText());
        t.put("toBin", req.get("toBin").asText());
        t.put("toAccountNumber", req.get("toAccountNumber").asText());
        t.put("toAccountName", "NGUYEN VAN A");
        if ("SUCCEEDED".equals(nextState)) {
            t.put("reference", "FT26112000001");
            t.put("transactionDatetime", "2026-11-20T10:01:00+07:00");
        } else {
            t.putNull("reference");
            t.putNull("transactionDatetime");
        }
        t.putNull("errorMessage");
        t.putNull("errorCode");
        t.put("state", nextState);
        return d;
    }

    private static void reply(HttpExchange ex, JsonNode data) throws IOException {
        ObjectNode root = JSON.createObjectNode();
        root.put("code", "00");
        root.put("desc", "success");
        root.set("data", data);
        byte[] out = JSON.writeValueAsBytes(root);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.getResponseHeaders().add("x-signature",
                signResponses ? PayosPayoutSignature.sign(data, PAYOUT_KEY, JSON) : "00".repeat(32));
        ex.sendResponseHeaders(200, out.length);
        ex.getResponseBody().write(out);
        ex.close();
    }

    private static HttpServer startFakePayos() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/v1/payouts", ex -> {
                String path = ex.getRequestURI().getPath();
                if (!"payout-client".equals(ex.getRequestHeaders().getFirst("x-client-id"))) {
                    ex.sendResponseHeaders(401, -1);
                    ex.close();
                    return;
                }
                if ("POST".equals(ex.getRequestMethod())) {
                    JsonNode req = JSON.readTree(ex.getRequestBody().readAllBytes());
                    String sig = ex.getRequestHeaders().getFirst("x-signature");
                    if (!PayosPayoutSignature.verify(req, sig, PAYOUT_KEY, JSON)) {
                        badSignatures.add(sig);
                    }
                    String key = ex.getRequestHeaders().getFirst("x-idempotency-key");
                    idempotencyKeys.add(key);
                    ObjectNode data = payoutData("po_" + key, req);
                    payouts.put(data.get("id").asText(), data.deepCopy().put("_req", req.toString()));
                    reply(ex, data);
                    return;
                }
                String query = ex.getRequestURI().getQuery();
                if (path.equals("/v1/payouts") && query != null && query.contains("referenceId=")) {
                    String ref = query.replaceAll(".*referenceId=([^&]+).*", "$1");
                    ObjectNode data = JSON.createObjectNode();
                    ArrayNode list = data.putArray("payouts");
                    payouts.values().stream().filter(p -> ref.equals(p.get("referenceId").asText()))
                            .forEach(p -> {
                                try {
                                    list.add(payoutData(p.get("id").asText(), JSON.readTree(p.get("_req").asText())));
                                } catch (IOException e) {
                                    throw new IllegalStateException(e);
                                }
                            });
                    data.putObject("pagination").put("total", list.size());
                    reply(ex, data);
                    return;
                }
                String payosId = path.substring("/v1/payouts/".length());
                ObjectNode stored = payouts.get(payosId);
                reply(ex, payoutData(payosId, JSON.readTree(stored.get("_req").asText())));
            });
            server.createContext("/v1/payouts-account/balance", ex -> {
                ObjectNode data = JSON.createObjectNode();
                data.put("accountNumber", "BK0001");
                data.put("balance", 5000000);
                data.put("currency", "VND");
                reply(ex, data);
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
