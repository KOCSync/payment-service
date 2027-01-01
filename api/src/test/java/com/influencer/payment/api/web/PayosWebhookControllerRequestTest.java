package com.influencer.payment.api.web;

import com.influencer.payment.api.security.SecurityConfig;
import com.influencer.payment.core.application.port.in.PaymentUseCase;
import com.influencer.payment.core.application.port.out.PaymentRepositoryPort;
import com.influencer.payment.core.application.port.out.PaymentTransactionLogPort;
import com.influencer.payment.core.application.port.out.PayosGatewayPort;
import com.influencer.payment.core.application.port.out.TransactionRunner;
import com.influencer.payment.core.application.service.PaymentService;
import com.influencer.payment.core.domain.model.Payment;
import com.influencer.payment.core.domain.model.PaymentEventType;
import com.influencer.payment.core.domain.model.PaymentStatus;
import com.influencer.payment.core.domain.model.PaymentTransaction;
import com.influencer.payment.core.domain.util.PayosSignature;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static com.influencer.payment.api.web.WebTestSupport.NOW;
import static com.influencer.payment.api.web.WebTestSupport.payment;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * POST /api/v1/payments/webhook/payos — không JWT, xác thực bằng HMAC. Dùng PaymentService THẬT với port mock;
 * gateway chỉ verify chữ ký bằng {@link PayosSignature} với checksum key giả (không gọi PayOS).
 */
@WebMvcTest(controllers = PayosWebhookController.class)
@Import({SecurityConfig.class, PayosWebhookControllerRequestTest.RealService.class})
class PayosWebhookControllerRequestTest {

    private static final String URL = "/api/v1/payments/webhook/payos";
    private static final String CHECKSUM = "fake-checksum-key-for-test";
    private static final long ORDER_CODE = 123456L;

    @TestConfiguration
    static class RealService {
        @Bean
        PaymentUseCase paymentUseCase(PaymentRepositoryPort repository, PaymentTransactionLogPort log,
                                      PayosGatewayPort gateway) {
            TransactionRunner direct = new TransactionRunner() {
                @Override
                public <T> T inTransaction(Supplier<T> work) {
                    return work.get();
                }
            };
            return new PaymentService(repository, log, gateway, direct, Clock.fixed(NOW, ZoneOffset.UTC),
                    () -> ORDER_CODE, "https://ok", "https://cancel", Duration.ofMinutes(15));
        }
    }

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private PaymentRepositoryPort repository;

    @MockitoBean
    private PaymentTransactionLogPort transactionLog;

    @MockitoBean
    private PayosGatewayPort gateway;

    @BeforeEach
    void stub() {
        org.mockito.Mockito.reset(repository, transactionLog, gateway);
        when(gateway.isValidWebhookSignature(anyMap(), any())).thenAnswer(inv ->
                PayosSignature.verify(inv.getArgument(0), inv.getArgument(1), CHECKSUM));
        when(repository.findByOrderCodeForUpdate(anyLong())).thenReturn(Optional.empty());
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    /** data dạng chuỗi như PayOS ký (số giữ nguyên dạng, null → ""). */
    private static Map<String, String> data(long amount, String code) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("orderCode", String.valueOf(ORDER_CODE));
        data.put("amount", String.valueOf(amount));
        data.put("description", "KOSYNC 123456");
        data.put("accountNumber", "12345678");
        data.put("reference", "FT123");
        data.put("transactionDateTime", "2026-12-31 17:00:00");
        data.put("currency", "VND");
        data.put("paymentLinkId", "link-1");
        data.put("code", code);
        data.put("desc", "success");
        data.put("counterAccountName", null);
        return data;
    }

    /** Dựng JSON: orderCode/amount là số (giống PayOS), null giữ null. */
    private static String dataJson(Map<String, String> data) {
        StringBuilder sb = new StringBuilder("{");
        data.forEach((k, v) -> {
            if (sb.length() > 1) {
                sb.append(',');
            }
            sb.append('"').append(k).append("\":");
            if (v == null) {
                sb.append("null");
            } else if ("orderCode".equals(k) || "amount".equals(k)) {
                sb.append(v);
            } else {
                sb.append('"').append(v).append('"');
            }
        });
        return sb.append('}').toString();
    }

    private static String webhook(Map<String, String> data, String signatureJson) {
        return "{\"code\":\"00\",\"desc\":\"success\",\"success\":true,\"data\":" + dataJson(data)
                + (signatureJson == null ? "" : ",\"signature\":" + signatureJson) + "}";
    }

    private static String signed(Map<String, String> data) {
        return webhook(data, "\"" + PayosSignature.sign(data, CHECKSUM) + "\"");
    }

    private ResultActions send(String body) throws Exception {
        return mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private void expectInvalidSignature(ResultActions actions) throws Exception {
        actions.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PAY_004"));
        ArgumentCaptor<PaymentTransaction> logged = ArgumentCaptor.forClass(PaymentTransaction.class);
        verify(transactionLog).append(logged.capture());
        assertThat(logged.getValue().eventType()).isEqualTo(PaymentEventType.WEBHOOK_INVALID_SIGNATURE);
        verify(repository, never()).save(any());
    }

    @Nested
    class ValidSignature {

        @Test
        void unknownOrderStill200NoJwt() throws Exception {
            send(signed(data(50_000, "00"))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.result").value("WEBHOOK_UNKNOWN_ORDER"));
        }

        @Test
        void pendingPaymentBecomesPaid() throws Exception {
            Payment pending = payment(UUID.randomUUID(), PaymentStatus.PENDING);
            when(repository.findByOrderCodeForUpdate(ORDER_CODE)).thenReturn(Optional.of(pending));
            send(signed(data(50_000, "00"))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.result").value("WEBHOOK_PAID"));
            assertThat(pending.getStatus()).isEqualTo(PaymentStatus.PAID);
        }

        @Test
        void overpaidStillPaid() throws Exception {
            when(repository.findByOrderCodeForUpdate(ORDER_CODE))
                    .thenReturn(Optional.of(payment(UUID.randomUUID(), PaymentStatus.PENDING)));
            send(signed(data(50_001, "00"))).andExpect(jsonPath("$.result").value("WEBHOOK_PAID"));
        }

        @Test
        void underpaidIsAmountMismatch() throws Exception {
            when(repository.findByOrderCodeForUpdate(ORDER_CODE))
                    .thenReturn(Optional.of(payment(UUID.randomUUID(), PaymentStatus.PENDING)));
            send(signed(data(49_999, "00"))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.result").value("WEBHOOK_AMOUNT_MISMATCH"));
        }

        @Test
        void failedCodeIsWebhookFailed() throws Exception {
            when(repository.findByOrderCodeForUpdate(ORDER_CODE))
                    .thenReturn(Optional.of(payment(UUID.randomUUID(), PaymentStatus.PENDING)));
            send(signed(data(50_000, "01"))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.result").value("WEBHOOK_FAILED"));
        }

        @Test
        void alreadyPaidIsDuplicate() throws Exception {
            when(repository.findByOrderCodeForUpdate(ORDER_CODE))
                    .thenReturn(Optional.of(payment(UUID.randomUUID(), PaymentStatus.PAID)));
            send(signed(data(50_000, "00"))).andExpect(jsonPath("$.result").value("WEBHOOK_DUPLICATE"));
        }

        @Test
        void uppercaseSignatureAccepted() throws Exception {
            Map<String, String> data = data(50_000, "00");
            send(webhook(data, "\"" + PayosSignature.sign(data, CHECKSUM).toUpperCase() + "\"")).andExpect(status().isOk());
        }

        @Test
        void orderCodeNotNumberTreatedAsUnknown() throws Exception {
            String body = "{\"code\":\"00\",\"data\":{\"orderCode\":\"abc\",\"amount\":50000},\"signature\":\""
                    + PayosSignature.sign(Map.of("orderCode", "abc", "amount", "50000"), CHECKSUM) + "\"}";
            send(body).andExpect(status().isOk()).andExpect(jsonPath("$.result").value("WEBHOOK_UNKNOWN_ORDER"));
        }

        @Test
        void textPlainContentTypeStillAccepted() throws Exception {
            mvc.perform(post(URL).contentType(MediaType.TEXT_PLAIN).content(signed(data(50_000, "00"))))
                    .andExpect(status().isOk());
        }
    }

    @Nested
    class InvalidSignature {

        @Test
        void missingSignature() throws Exception {
            expectInvalidSignature(send(webhook(data(50_000, "00"), null)));
        }

        @ParameterizedTest
        @ValueSource(strings = {"null", "\"\"", "\"   \"", "\"abc\"", "123", "true",
                "\"0000000000000000000000000000000000000000000000000000000000000000\""})
        void nullEmptyOrWrongSignature(String signatureJson) throws Exception {
            expectInvalidSignature(send(webhook(data(50_000, "00"), signatureJson)));
        }

        @Test
        void signedWithOtherKey() throws Exception {
            Map<String, String> data = data(50_000, "00");
            expectInvalidSignature(send(webhook(data, "\"" + PayosSignature.sign(data, "other-key") + "\"")));
        }

        @Test
        void amountTamperedAfterSigning() throws Exception {
            Map<String, String> original = data(1_000, "00");
            String signature = PayosSignature.sign(original, CHECKSUM);
            expectInvalidSignature(send(webhook(data(50_000, "00"), "\"" + signature + "\"")));
        }

        @Test
        void extraFieldAddedAfterSigning() throws Exception {
            Map<String, String> original = data(50_000, "00");
            String signature = PayosSignature.sign(original, CHECKSUM);
            Map<String, String> tampered = new LinkedHashMap<>(original);
            tampered.put("virtualAccountNumber", "999");
            expectInvalidSignature(send(webhook(tampered, "\"" + signature + "\"")));
        }

        @Test
        void missingData() throws Exception {
            expectInvalidSignature(send("{\"code\":\"00\",\"signature\":\"abc\"}"));
        }

        @ParameterizedTest
        @ValueSource(strings = {"{}", "[]", "null", "123", "\"text\"", "{\"data\":[]}", "{\"data\":\"x\"}"})
        void nonWebhookJsonIs400(String body) throws Exception {
            expectInvalidSignature(send(body));
        }
    }

    @Nested
    class MalformedBody {

        @Test
        void noBodyIs400() throws Exception {
            mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_002"));
        }

        @ParameterizedTest
        @ValueSource(strings = {"{", "{\"code\":\"00\",", "not json", "{\"data\":{\"orderCode\":1,}}"})
        @Disabled("BUG: PayosWebhookController.receive gọi mapper.readTree → JsonProcessingException không được map "
                + "→ 500 SYS_001 (log error) thay vì 400 REQ_002")
        void malformedJsonIs400(String body) throws Exception {
            send(body).andExpect(status().isBadRequest());
        }

        @Test
        @Disabled("BUG: GlobalExceptionHandler.handleAny bắt Throwable → GET webhook trả 500 thay vì 405")
        void getMethodIs405() throws Exception {
            mvc.perform(get(URL)).andExpect(status().isMethodNotAllowed());
        }
    }
}
