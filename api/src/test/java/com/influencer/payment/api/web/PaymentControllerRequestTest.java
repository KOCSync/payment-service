package com.influencer.payment.api.web;

import com.influencer.payment.api.security.SecurityConfig;
import com.influencer.payment.core.application.port.in.Actor;
import com.influencer.payment.core.application.port.in.CreatePaymentCommand;
import com.influencer.payment.core.application.port.in.PaymentUseCase;
import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;
import com.influencer.payment.core.domain.exception.OperationNotPermittedException;
import com.influencer.payment.core.domain.exception.PaymentNotFoundException;
import com.influencer.payment.core.domain.exception.PayosUnavailableException;
import com.influencer.payment.core.domain.model.PaymentEventType;
import com.influencer.payment.core.domain.model.PaymentStatus;
import com.influencer.payment.core.domain.model.PaymentTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static com.influencer.payment.api.web.WebTestSupport.BAD_UUIDS;
import static com.influencer.payment.api.web.WebTestSupport.NOW;
import static com.influencer.payment.api.web.WebTestSupport.USER_ID;
import static com.influencer.payment.api.web.WebTestSupport.admin;
import static com.influencer.payment.api.web.WebTestSupport.business;
import static com.influencer.payment.api.web.WebTestSupport.koc;
import static com.influencer.payment.api.web.WebTestSupport.noRole;
import static com.influencer.payment.api.web.WebTestSupport.payment;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** /api/v1/payments (JWT BUSINESS/ADMIN): dữ liệu request đầu vào → status + body lỗi. */
@WebMvcTest(controllers = PaymentController.class)
@Import(SecurityConfig.class)
class PaymentControllerRequestTest {

    private static final String BASE = "/api/v1/payments";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private PaymentUseCase useCase;

    private final UUID paymentId = UUID.randomUUID();

    @BeforeEach
    void stubHappy() {
        org.mockito.Mockito.reset(useCase);
        when(useCase.create(any(), any())).thenReturn(payment(paymentId, PaymentStatus.PENDING));
        when(useCase.get(any(), any())).thenReturn(payment(paymentId, PaymentStatus.PENDING));
        when(useCase.cancel(any(), any(), any())).thenReturn(payment(paymentId, PaymentStatus.CANCELLED));
        when(useCase.sync(any(), any())).thenReturn(payment(paymentId, PaymentStatus.PAID));
        when(useCase.listMine(any())).thenReturn(List.of(payment(paymentId, PaymentStatus.PENDING)));
    }

    private ResultActions createPayment(String json) throws Exception {
        return mvc.perform(post(BASE).with(business()).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private static ResultActions expectValidation(ResultActions actions, String field) throws Exception {
        return actions.andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("REQ_001"))
                .andExpect(jsonPath("$.errors." + field).exists());
    }

    private static ResultActions expectMalformed(ResultActions actions) throws Exception {
        return actions.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_002"));
    }

    @Nested
    class CreateHappy {

        @Test
        void fullRequestReturns201AndMapsCommand() throws Exception {
            UUID referenceId = UUID.randomUUID();
            createPayment("""
                    {"amount":50000,"description":"KOSYNC 01","referenceType":"CAMPAIGN",
                     "referenceId":"%s","returnUrl":"https://ko-sync.io.vn/ok",
                     "cancelUrl":"http://localhost:3000/cancel","buyerName":"Nguyễn Văn A"}
                    """.formatted(referenceId))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.id").value(paymentId.toString()))
                    .andExpect(jsonPath("$.status").value("PENDING"))
                    .andExpect(jsonPath("$.checkoutUrl").isNotEmpty())
                    .andExpect(jsonPath("$.amount").value(50000));

            ArgumentCaptor<CreatePaymentCommand> command = ArgumentCaptor.forClass(CreatePaymentCommand.class);
            ArgumentCaptor<Actor> actor = ArgumentCaptor.forClass(Actor.class);
            verify(useCase).create(command.capture(), actor.capture());
            assertThat(command.getValue().amount()).isEqualTo(50_000L);
            assertThat(command.getValue().referenceId()).isEqualTo(referenceId);
            assertThat(command.getValue().referenceType()).isEqualTo("CAMPAIGN");
            assertThat(actor.getValue().userId()).isEqualTo(USER_ID);
            assertThat(actor.getValue().admin()).isFalse();
        }

        @Test
        void onlyAmountIsRequired() throws Exception {
            createPayment("{\"amount\":1000}").andExpect(status().isCreated());
        }

        @Test
        void adminMayCreateToo() throws Exception {
            mvc.perform(post(BASE).with(admin()).contentType(MediaType.APPLICATION_JSON).content("{\"amount\":1000}"))
                    .andExpect(status().isCreated());
            ArgumentCaptor<Actor> actor = ArgumentCaptor.forClass(Actor.class);
            verify(useCase).create(any(), actor.capture());
            assertThat(actor.getValue().admin()).isTrue();
        }

        @Test
        void blankOptionalStringsBecomeNull() throws Exception {
            createPayment("{\"amount\":1000,\"description\":\"\",\"referenceType\":\"\",\"returnUrl\":\"\",\"cancelUrl\":\"\"}")
                    .andExpect(status().isCreated());
            ArgumentCaptor<CreatePaymentCommand> command = ArgumentCaptor.forClass(CreatePaymentCommand.class);
            verify(useCase).create(command.capture(), any());
            assertThat(command.getValue().referenceType()).isNull();
            assertThat(command.getValue().returnUrl()).isNull();
            assertThat(command.getValue().cancelUrl()).isNull();
        }

        @Test
        void unknownFieldsAreIgnored() throws Exception {
            createPayment("{\"amount\":1000,\"status\":\"PAID\",\"foo\":1}").andExpect(status().isCreated());
        }
    }

    @Nested
    class CreateMissingData {

        @Test
        void noBody() throws Exception {
            expectMalformed(mvc.perform(post(BASE).with(business()).contentType(MediaType.APPLICATION_JSON)));
            verifyNoInteractions(useCase);
        }

        @Test
        void emptyObject() throws Exception {
            expectValidation(createPayment("{}"), "amount");
            verifyNoInteractions(useCase);
        }

        @Test
        void amountNull() throws Exception {
            expectValidation(createPayment("{\"amount\":null,\"description\":\"abc\"}"), "amount");
        }

        @Test
        void bodyIsJsonNull() throws Exception {
            expectMalformed(createPayment("null"));
        }

        @Test
        void amountEmptyString() throws Exception {
            // Jackson coi "" là null cho Long → lỗi validation
            createPayment("{\"amount\":\"\"}").andExpect(status().isBadRequest());
        }
    }

    @Nested
    class CreateWrongFormat {

        @ParameterizedTest
        @ValueSource(strings = {"{", "{\"amount\":", "{\"amount\":1000,}", "amount=1000", "[1000]", "\"text\""})
        void malformedJson(String body) throws Exception {
            expectMalformed(createPayment(body));
            verifyNoInteractions(useCase);
        }

        @ParameterizedTest
        @ValueSource(strings = {"\"abc\"", "true", "{}", "[]", "\"1e3x\""})
        void amountWrongType(String amount) throws Exception {
            expectMalformed(createPayment("{\"amount\":" + amount + "}"));
        }

        @ParameterizedTest
        @MethodSource("com.influencer.payment.api.web.PaymentControllerRequestTest#badUuidJson")
        void referenceIdNotUuid(String referenceId) throws Exception {
            expectMalformed(createPayment("{\"amount\":1000,\"referenceId\":" + referenceId + "}"));
        }

        @ParameterizedTest
        @ValueSource(strings = {"Thanh toán", "abc@def", "a/b", "xin chào!", "tab\\tx"})
        void descriptionNotAsciiSafe(String description) throws Exception {
            expectValidation(createPayment("{\"amount\":1000,\"description\":\"" + description + "\"}"), "description");
        }

        @ParameterizedTest
        @ValueSource(strings = {"campaign", "Campaign", "CAMPAIGN-1", "CAMPAIGN 1", "CAMPAIGN1"})
        void referenceTypeWrongFormat(String type) throws Exception {
            expectValidation(createPayment("{\"amount\":1000,\"referenceType\":\"" + type + "\"}"), "referenceType");
        }

        @ParameterizedTest
        @ValueSource(strings = {"ftp://x.vn", "javascript:alert(1)", "ko-sync.io.vn", "//evil.com", " https://a.vn"})
        void urlWrongFormat(String url) throws Exception {
            expectValidation(createPayment("{\"amount\":1000,\"returnUrl\":\"" + url + "\"}"), "returnUrl");
            expectValidation(createPayment("{\"amount\":1000,\"cancelUrl\":\"" + url + "\"}"), "cancelUrl");
        }

        @Test
        void textPlainContentTypeIs415() throws Exception {
            mvc.perform(post(BASE).with(business()).contentType(MediaType.TEXT_PLAIN).content("{\"amount\":1000}"))
                    .andExpect(status().isUnsupportedMediaType());
        }

        @Test
        void decimalAmountIsRejected() throws Exception {
            createPayment("{\"amount\":1000.9}").andExpect(status().isBadRequest());
            verify(useCase, never()).create(any(), any());
        }

        @Test
        void numericStringAmountIsCoerced() throws Exception {
            // Hành vi hiện tại: Jackson nhận "5000" → 5000 (coercion scalar mặc định của Spring Boot)
            createPayment("{\"amount\":\"5000\"}").andExpect(status().isCreated());
        }
    }

    /** Số / boolean vào field String → 400 REQ_002, không bị ép thành chuỗi (chiều chuỗi → số vẫn nhận). */
    @Nested
    class NoScalarToStringCoercion {

        @ParameterizedTest
        @ValueSource(strings = {"description", "referenceType", "returnUrl", "cancelUrl", "buyerName"})
        void numberIntoStringFieldIs400(String field) throws Exception {
            expectMalformed(createPayment("{\"amount\":1000,\"" + field + "\":12345678}"));
            verifyNoInteractions(useCase);
        }

        @ParameterizedTest
        @ValueSource(strings = {"true", "false", "1.5", "-1", "0"})
        void nonStringScalarIntoDescriptionIs400(String value) throws Exception {
            expectMalformed(createPayment("{\"amount\":1000,\"description\":" + value + "}"));
            verifyNoInteractions(useCase);
        }

        @Test
        void quotedDigitsStillAcceptedAsString() throws Exception {
            createPayment("{\"amount\":1000,\"description\":\"12345678\"}").andExpect(status().isCreated());
        }

        @Test
        void nullStringFieldStillAllowed() throws Exception {
            createPayment("{\"amount\":1000,\"description\":null}").andExpect(status().isCreated());
        }
    }

    @Nested
    class CreateBoundaries {

        @ParameterizedTest
        @ValueSource(longs = {Long.MIN_VALUE, -1, 0, 1, 999, 10_000_000_001L, Long.MAX_VALUE})
        void amountOutOfRange(long amount) throws Exception {
            expectValidation(createPayment("{\"amount\":" + amount + "}"), "amount");
            verifyNoInteractions(useCase);
        }

        @ParameterizedTest
        @ValueSource(longs = {1000, 1001, 9_999_999_999L, 10_000_000_000L})
        void amountInRange(long amount) throws Exception {
            createPayment("{\"amount\":" + amount + "}").andExpect(status().isCreated());
        }

        @ParameterizedTest
        @ValueSource(strings = {"9223372036854775808", "99999999999999999999999"})
        void amountOverflowsLong(String amount) throws Exception {
            expectMalformed(createPayment("{\"amount\":" + amount + "}"));
        }

        @Test
        void descriptionLength() throws Exception {
            createPayment("{\"amount\":1000,\"description\":\"" + "a".repeat(25) + "\"}").andExpect(status().isCreated());
            expectValidation(createPayment("{\"amount\":1000,\"description\":\"" + "a".repeat(26) + "\"}"), "description");
        }

        @Test
        void referenceTypeLength() throws Exception {
            createPayment("{\"amount\":1000,\"referenceType\":\"" + "A".repeat(32) + "\"}").andExpect(status().isCreated());
            expectValidation(createPayment("{\"amount\":1000,\"referenceType\":\"" + "A".repeat(33) + "\"}"),
                    "referenceType");
        }

        @Test
        void urlLength() throws Exception {
            String ok = "https://a.vn/" + "x".repeat(500 - 13);
            String tooLong = ok + "x";
            createPayment("{\"amount\":1000,\"returnUrl\":\"" + ok + "\"}").andExpect(status().isCreated());
            expectValidation(createPayment("{\"amount\":1000,\"returnUrl\":\"" + tooLong + "\"}"), "returnUrl");
            expectValidation(createPayment("{\"amount\":1000,\"cancelUrl\":\"" + tooLong + "\"}"), "cancelUrl");
        }

        @Test
        void buyerNameLength() throws Exception {
            createPayment("{\"amount\":1000,\"buyerName\":\"" + "a".repeat(100) + "\"}").andExpect(status().isCreated());
            expectValidation(createPayment("{\"amount\":1000,\"buyerName\":\"" + "a".repeat(101) + "\"}"), "buyerName");
        }

        @Test
        void manyErrorsReportedTogether() throws Exception {
            createPayment("{\"amount\":1,\"description\":\"" + "é".repeat(30) + "\",\"referenceType\":\"x\"}")
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.amount").exists())
                    .andExpect(jsonPath("$.errors.description").exists())
                    .andExpect(jsonPath("$.errors.referenceType").exists());
        }
    }

    @Nested
    class CreateBusinessRules {

        @ParameterizedTest
        @ValueSource(strings = {"CAMPAIGN_INVOICE", " CAMPAIGN_INVOICE"})
        void campaignInvoiceReferenceIsReserved(String type) throws Exception {
            // " CAMPAIGN_INVOICE" bị @Pattern chặn trước (REQ_001); "CAMPAIGN_INVOICE" bị controller chặn (REQ_003)
            createPayment("{\"amount\":1000,\"referenceType\":\"" + type + "\"}")
                    .andExpect(status().isBadRequest());
            verifyNoInteractions(useCase);
        }

        @Test
        void campaignInvoiceReferenceMessage() throws Exception {
            createPayment("{\"amount\":1000,\"referenceType\":\"CAMPAIGN_INVOICE\"}")
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("REQ_003"))
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("CAMPAIGN_INVOICE")));
        }

        @Test
        void payosDownMapsTo502() throws Exception {
            when(useCase.create(any(), any())).thenThrow(new PayosUnavailableException("PayOS timeout", null));
            createPayment("{\"amount\":1000}").andExpect(status().isBadGateway())
                    .andExpect(jsonPath("$.code").value("PAY_003"));
        }

        @Test
        void serviceRejectsArgument() throws Exception {
            when(useCase.create(any(), any())).thenThrow(new IllegalArgumentException("amount phải > 0"));
            createPayment("{\"amount\":1000}").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("REQ_003"))
                    .andExpect(jsonPath("$.message").value("amount phải > 0"));
        }
    }

    @Nested
    class Auth {

        @Test
        void noTokenIs401() throws Exception {
            mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content("{\"amount\":1000}"))
                    .andExpect(status().isUnauthorized());
            mvc.perform(get(BASE + "/mine")).andExpect(status().isUnauthorized());
            mvc.perform(get(BASE + "/" + UUID.randomUUID())).andExpect(status().isUnauthorized());
            mvc.perform(post(BASE + "/" + UUID.randomUUID() + "/cancel")).andExpect(status().isUnauthorized());
            mvc.perform(post(BASE + "/" + UUID.randomUUID() + "/sync")).andExpect(status().isUnauthorized());
            verifyNoInteractions(useCase);
        }

        @ParameterizedTest
        @ValueSource(strings = {"Bearer abc", "Bearer ", "Basic dXNlcjpwYXNz", "abc.def.ghi"})
        void malformedTokenIs401(String header) throws Exception {
            mvc.perform(get(BASE + "/mine").header("Authorization", header))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void wrongRoleCannotCreate() throws Exception {
            mvc.perform(post(BASE).with(koc()).contentType(MediaType.APPLICATION_JSON).content("{\"amount\":1000}"))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_001"));
            mvc.perform(post(BASE).with(noRole()).contentType(MediaType.APPLICATION_JSON).content("{\"amount\":1000}"))
                    .andExpect(status().isForbidden());
            verifyNoInteractions(useCase);
        }

        @Test
        void subjectNotUuidIsRejected() throws Exception {
            mvc.perform(get(BASE + "/mine").with(org.springframework.security.test.web.servlet.request
                            .SecurityMockMvcRequestPostProcessors.jwt().jwt(j -> j.subject("not-a-uuid"))))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_003"));
        }
    }

    @Nested
    class ReadAndActions {

        @Test
        void mineReturnsList() throws Exception {
            mvc.perform(get(BASE + "/mine").with(koc()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].id").value(paymentId.toString()));
        }

        @Test
        void mineEmpty() throws Exception {
            when(useCase.listMine(any())).thenReturn(List.of());
            mvc.perform(get(BASE + "/mine").with(business())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(0));
        }

        @Test
        void getHappy() throws Exception {
            mvc.perform(get(BASE + "/" + paymentId).with(business()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(paymentId.toString()));
        }

        @Test
        void xmlAcceptIs406() throws Exception {
            mvc.perform(get(BASE + "/" + paymentId).with(business()).accept(MediaType.APPLICATION_XML))
                    .andExpect(status().isNotAcceptable());
        }

        @Test
        void transactionsHappy() throws Exception {
            PaymentTransaction tx = new PaymentTransaction(UUID.randomUUID(), paymentId, 123456L,
                    PaymentEventType.LINK_CREATED, null, PaymentStatus.PENDING, 50_000L, null, null, null, null,
                    null, null, "00", "success", null, "{}", USER_ID, NOW);
            when(useCase.transactions(any(), any())).thenReturn(List.of(tx));
            mvc.perform(get(BASE + "/" + paymentId + "/transactions").with(business()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$[0].eventType").value("LINK_CREATED"));
        }

        @Test
        void cancelWithAndWithoutReason() throws Exception {
            mvc.perform(post(BASE + "/" + paymentId + "/cancel").param("reason", "doi y").with(business()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
            verify(useCase).cancel(eq(paymentId), eq("doi y"), any());
            mvc.perform(post(BASE + "/" + paymentId + "/cancel").with(business())).andExpect(status().isOk());
            verify(useCase).cancel(eq(paymentId), isNull(), any());
        }

        @Test
        void syncHappy() throws Exception {
            mvc.perform(post(BASE + "/" + paymentId + "/sync").with(business()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
        }

        @ParameterizedTest
        @MethodSource("com.influencer.payment.api.web.PaymentControllerRequestTest#badUuidPaths")
        void badUuidInPath(String path, String method) throws Exception {
            var request = "GET".equals(method) ? get(path) : post(path);
            expectMalformed(mvc.perform(request.with(business())));
            verifyNoInteractions(useCase);
        }

        @Test
        void notFoundIs404() throws Exception {
            when(useCase.get(any(), any())).thenThrow(new PaymentNotFoundException("Payment not found"));
            when(useCase.transactions(any(), any())).thenThrow(new PaymentNotFoundException("Payment not found"));
            when(useCase.cancel(any(), any(), any())).thenThrow(new PaymentNotFoundException("Payment not found"));
            when(useCase.sync(any(), any())).thenThrow(new PaymentNotFoundException("Payment not found"));
            mvc.perform(get(BASE + "/" + paymentId).with(business()))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PAY_001"));
            mvc.perform(get(BASE + "/" + paymentId + "/transactions").with(business())).andExpect(status().isNotFound());
            mvc.perform(post(BASE + "/" + paymentId + "/cancel").with(business())).andExpect(status().isNotFound());
            mvc.perform(post(BASE + "/" + paymentId + "/sync").with(business())).andExpect(status().isNotFound());
        }

        @Test
        void notOwnerIs403() throws Exception {
            when(useCase.get(any(), any())).thenThrow(new OperationNotPermittedException("not owner"));
            mvc.perform(get(BASE + "/" + paymentId).with(business()))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_001"));
        }

        @Test
        void cancelNonPendingIs409() throws Exception {
            when(useCase.cancel(any(), any(), any())).thenThrow(new InvalidPaymentStateException("đã PAID"));
            mvc.perform(post(BASE + "/" + paymentId + "/cancel").with(business()))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PAY_002"));
        }

        @Test
        void wrongMethodIs405() throws Exception {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .delete(BASE + "/" + paymentId).with(business()))
                    .andExpect(status().isMethodNotAllowed());
        }
    }

    static Stream<String> badUuidJson() {
        return Stream.concat(Stream.of(BAD_UUIDS).map(s -> "\"" + s + "\""), Stream.of("123", "true", "{}"));
    }

    static Stream<Arguments> badUuidPaths() {
        return Stream.of(BAD_UUIDS).flatMap(id -> Stream.of(
                Arguments.of(BASE + "/" + id, "GET"),
                Arguments.of(BASE + "/" + id + "/transactions", "GET"),
                Arguments.of(BASE + "/" + id + "/cancel", "POST"),
                Arguments.of(BASE + "/" + id + "/sync", "POST")));
    }
}
