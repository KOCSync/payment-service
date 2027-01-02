package com.influencer.payment.api.web;

import com.influencer.payment.api.security.SecurityConfig;
import com.influencer.payment.core.application.port.in.PaymentUseCase;
import com.influencer.payment.core.application.port.in.PayoutUseCase;
import com.influencer.payment.core.domain.exception.PaymentNotFoundException;
import com.influencer.payment.core.domain.model.PaymentStatus;
import com.influencer.payment.core.domain.model.PayoutStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.influencer.payment.api.web.WebTestSupport.BAD_UUIDS;
import static com.influencer.payment.api.web.WebTestSupport.INTERNAL_SECRET;
import static com.influencer.payment.api.web.WebTestSupport.PAYOUT_SECRET;
import static com.influencer.payment.api.web.WebTestSupport.admin;
import static com.influencer.payment.api.web.WebTestSupport.payment;
import static com.influencer.payment.api.web.WebTestSupport.payout;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** /api/v1/internal/payments/{id} và /api/v1/internal/stats/payouts/** (X-Internal-Secret). */
@WebMvcTest(controllers = {InternalPaymentController.class, InternalStatsController.class})
@Import(SecurityConfig.class)
class InternalPaymentAndStatsRequestTest {

    private static final String PAYMENTS = "/api/v1/internal/payments/";
    private static final String BY_SOURCE = "/api/v1/internal/stats/payouts/by-source";
    private static final String BY_KOC = "/api/v1/internal/stats/payouts/koc/";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private PaymentUseCase payments;

    @MockitoBean
    private PayoutUseCase payouts;

    private final UUID id = UUID.randomUUID();

    @BeforeEach
    void stub() {
        org.mockito.Mockito.reset(payments, payouts);
        when(payments.getInternal(any())).thenReturn(payment(id, PaymentStatus.PAID));
        when(payouts.succeededBySource(any(), anyCollection())).thenReturn(List.of(payout(id, PayoutStatus.SUCCEEDED)));
        when(payouts.byRecipientKoc(any())).thenReturn(List.of(payout(id, PayoutStatus.PENDING)));
    }

    @Nested
    class InternalPayment {

        @Test
        void happy() throws Exception {
            mvc.perform(get(PAYMENTS + id).header("X-Internal-Secret", INTERNAL_SECRET))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(id.toString()))
                    .andExpect(jsonPath("$.status").value("PAID"));
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"wrong", "TEST-INTERNAL-SECRET", " test-internal-secret", "test-internal-secret ",
                "test-internal-secre", PAYOUT_SECRET})
        void wrongSecretIs403(String secret) throws Exception {
            MockHttpServletRequestBuilder request = get(PAYMENTS + id);
            if (secret != null) {
                request.header("X-Internal-Secret", secret);
            }
            mvc.perform(request).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_001"));
            verifyNoInteractions(payments);
        }

        @Test
        void jwtAloneIsNotEnough() throws Exception {
            mvc.perform(get(PAYMENTS + id).with(admin())).andExpect(status().isForbidden());
        }

        @ParameterizedTest
        @MethodSource("com.influencer.payment.api.web.InternalPaymentAndStatsRequestTest#badUuids")
        void badUuid(String bad) throws Exception {
            mvc.perform(get(PAYMENTS + bad).header("X-Internal-Secret", INTERNAL_SECRET))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_002"));
        }

        @Test
        void notFound() throws Exception {
            when(payments.getInternal(any())).thenThrow(new PaymentNotFoundException("not found"));
            mvc.perform(get(PAYMENTS + id).header("X-Internal-Secret", INTERNAL_SECRET))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PAY_001"));
        }

        @Test
        void emptySecretConfigFailsStartup() {
            assertThatThrownBy(() -> new InternalPaymentController("", mock(PaymentUseCase.class)))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> new InternalPaymentController(null, mock(PaymentUseCase.class)))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> new InternalStatsController("", mock(PayoutUseCase.class)))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Nested
    class BySource {

        private ResultActions send(String body) throws Exception {
            return mvc.perform(post(BY_SOURCE).header("X-Internal-Secret", INTERNAL_SECRET)
                    .contentType(MediaType.APPLICATION_JSON).content(body));
        }

        private static String ids(int count, int length) {
            return IntStream.range(0, count)
                    .mapToObj(i -> "\"" + String.format("%0" + length + "d", i) + "\"")
                    .collect(Collectors.joining(",", "[", "]"));
        }

        @Test
        void happyReturnsStatsWithoutBankInfo() throws Exception {
            send("{\"sourceType\":\"CAMPAIGN_TASK\",\"sourceIds\":[\"t1\",\"t2\"]}")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].id").value(id.toString()))
                    .andExpect(jsonPath("$[0].status").value("SUCCEEDED"))
                    .andExpect(jsonPath("$[0].toAccountNumber").doesNotExist())
                    .andExpect(jsonPath("$[0].toBin").doesNotExist());
            @SuppressWarnings("unchecked")
            ArgumentCaptor<Collection<String>> captor = ArgumentCaptor.forClass(Collection.class);
            verify(payouts).succeededBySource(eq("CAMPAIGN_TASK"), captor.capture());
            assertThat(captor.getValue()).containsExactly("t1", "t2");
        }

        @Test
        void emptyListAllowed() throws Exception {
            send("{\"sourceType\":\"CAMPAIGN_TASK\",\"sourceIds\":[]}").andExpect(status().isOk());
        }

        @Test
        void maxSizeBoundary() throws Exception {
            send("{\"sourceType\":\"T\",\"sourceIds\":" + ids(5000, 5) + "}").andExpect(status().isOk());
            send("{\"sourceType\":\"T\",\"sourceIds\":" + ids(5001, 5) + "}")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.sourceIds").exists());
        }

        @Test
        void itemLengthBoundary() throws Exception {
            send("{\"sourceType\":\"T\",\"sourceIds\":" + ids(1, 128) + "}").andExpect(status().isOk());
            send("{\"sourceType\":\"T\",\"sourceIds\":" + ids(1, 129) + "}").andExpect(status().isBadRequest());
        }

        @Test
        void sourceTypeLengthBoundary() throws Exception {
            send("{\"sourceType\":\"" + "A".repeat(64) + "\",\"sourceIds\":[]}").andExpect(status().isOk());
            send("{\"sourceType\":\"" + "A".repeat(65) + "\",\"sourceIds\":[]}")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.sourceType").exists());
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("com.influencer.payment.api.web.InternalPaymentAndStatsRequestTest#invalidBySource")
        void invalidIs400(String caseName, String body, String code) throws Exception {
            send(body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(code));
            verifyNoInteractions(payouts);
        }

        @Test
        void noBody() throws Exception {
            mvc.perform(post(BY_SOURCE).header("X-Internal-Secret", INTERNAL_SECRET)
                            .contentType(MediaType.APPLICATION_JSON))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_002"));
        }

        @Test
        void wrongSecretIs403() throws Exception {
            mvc.perform(post(BY_SOURCE).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"sourceType\":\"T\",\"sourceIds\":[]}"))
                    .andExpect(status().isForbidden());
            mvc.perform(post(BY_SOURCE).header("X-Internal-Secret", "x").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"sourceType\":\"T\",\"sourceIds\":[]}"))
                    .andExpect(status().isForbidden());
            verifyNoInteractions(payouts);
        }
    }

    @Nested
    class ByKoc {

        @Test
        void happy() throws Exception {
            mvc.perform(get(BY_KOC + id).header("X-Internal-Secret", INTERNAL_SECRET))
                    .andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value("PENDING"))
                    .andExpect(jsonPath("$[0].platformFee").value(0));
            verify(payouts).byRecipientKoc(id);
        }

        @Test
        void emptyList() throws Exception {
            when(payouts.byRecipientKoc(any())).thenReturn(List.of());
            mvc.perform(get(BY_KOC + id).header("X-Internal-Secret", INTERNAL_SECRET))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        }

        @ParameterizedTest
        @MethodSource("com.influencer.payment.api.web.InternalPaymentAndStatsRequestTest#badUuids")
        void badUuid(String bad) throws Exception {
            mvc.perform(get(BY_KOC + bad).header("X-Internal-Secret", INTERNAL_SECRET))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_002"));
        }

        @Test
        void missingSecret() throws Exception {
            mvc.perform(get(BY_KOC + id)).andExpect(status().isForbidden());
            verifyNoInteractions(payouts);
        }
    }

    static Stream<Arguments> badUuids() {
        return Stream.of(BAD_UUIDS).map(Arguments::of);
    }

    static Stream<Arguments> invalidBySource() {
        return Stream.of(
                Arguments.of("object rỗng", "{}", "REQ_001"),
                Arguments.of("thiếu sourceType", "{\"sourceIds\":[\"t1\"]}", "REQ_001"),
                Arguments.of("sourceType rỗng", "{\"sourceType\":\"\",\"sourceIds\":[\"t1\"]}", "REQ_001"),
                Arguments.of("sourceType khoảng trắng", "{\"sourceType\":\"  \",\"sourceIds\":[\"t1\"]}", "REQ_001"),
                Arguments.of("sourceType null", "{\"sourceType\":null,\"sourceIds\":[\"t1\"]}", "REQ_001"),
                Arguments.of("thiếu sourceIds", "{\"sourceType\":\"T\"}", "REQ_001"),
                Arguments.of("sourceIds null", "{\"sourceType\":\"T\",\"sourceIds\":null}", "REQ_001"),
                Arguments.of("phần tử null", "{\"sourceType\":\"T\",\"sourceIds\":[null]}", "REQ_001"),
                Arguments.of("phần tử rỗng", "{\"sourceType\":\"T\",\"sourceIds\":[\"\"]}", "REQ_001"),
                Arguments.of("phần tử khoảng trắng", "{\"sourceType\":\"T\",\"sourceIds\":[\" \"]}", "REQ_001"),
                Arguments.of("sourceIds là chuỗi", "{\"sourceType\":\"T\",\"sourceIds\":\"t1\"}", "REQ_002"),
                Arguments.of("sourceIds là object", "{\"sourceType\":\"T\",\"sourceIds\":{}}", "REQ_002"),
                Arguments.of("sourceType là mảng", "{\"sourceType\":[\"T\"],\"sourceIds\":[]}", "REQ_002"),
                Arguments.of("sourceType là số", "{\"sourceType\":1,\"sourceIds\":[]}", "REQ_002"),
                Arguments.of("sourceType là boolean", "{\"sourceType\":true,\"sourceIds\":[]}", "REQ_002"),
                Arguments.of("phần tử là số", "{\"sourceType\":\"T\",\"sourceIds\":[123]}", "REQ_002"),
                Arguments.of("phần tử là số thập phân", "{\"sourceType\":\"T\",\"sourceIds\":[1.5]}", "REQ_002"),
                Arguments.of("JSON hỏng", "{\"sourceType\":\"T\",", "REQ_002"),
                Arguments.of("body là mảng", "[]", "REQ_002"));
    }
}
