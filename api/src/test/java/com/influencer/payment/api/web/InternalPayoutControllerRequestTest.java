package com.influencer.payment.api.web;

import com.influencer.payment.api.security.SecurityConfig;
import com.influencer.payment.core.application.port.in.CreatePayoutCommand;
import com.influencer.payment.core.application.port.in.PayoutUseCase;
import com.influencer.payment.core.domain.exception.PayoutNotFoundException;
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

import java.util.UUID;
import java.util.stream.Stream;

import static com.influencer.payment.api.web.PayoutControllerRequestTest.VALID;
import static com.influencer.payment.api.web.WebTestSupport.BAD_UUIDS;
import static com.influencer.payment.api.web.WebTestSupport.INTERNAL_SECRET;
import static com.influencer.payment.api.web.WebTestSupport.PAYOUT_SECRET;
import static com.influencer.payment.api.web.WebTestSupport.admin;
import static com.influencer.payment.api.web.WebTestSupport.payout;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** /api/v1/internal/payouts: X-Payout-Secret riêng + bắt buộc sourceType (chống chi trùng). */
@WebMvcTest(controllers = InternalPayoutController.class)
@Import(SecurityConfig.class)
class InternalPayoutControllerRequestTest {

    private static final String BASE = "/api/v1/internal/payouts";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private PayoutUseCase useCase;

    private final UUID payoutId = UUID.randomUUID();

    @BeforeEach
    void stub() {
        org.mockito.Mockito.reset(useCase);
        when(useCase.create(any(), any())).thenReturn(payout(payoutId, PayoutStatus.PENDING));
        when(useCase.get(any())).thenReturn(payout(payoutId, PayoutStatus.SUCCEEDED));
    }

    private ResultActions create(String body, String secret, String caller) throws Exception {
        MockHttpServletRequestBuilder request = post(BASE).contentType(MediaType.APPLICATION_JSON).content(body);
        if (secret != null) {
            request.header("X-Payout-Secret", secret);
        }
        if (caller != null) {
            request.header("X-Caller", caller);
        }
        return mvc.perform(request);
    }

    @Nested
    class Create {

        @Test
        void happyNoJwtNeeded() throws Exception {
            create(VALID, PAYOUT_SECRET, "campaign-service").andExpect(status().isCreated())
                    .andExpect(jsonPath("$.id").value(payoutId.toString()))
                    .andExpect(jsonPath("$.status").value("PENDING"));
            ArgumentCaptor<CreatePayoutCommand> command = ArgumentCaptor.forClass(CreatePayoutCommand.class);
            verify(useCase).create(command.capture(), eq("service:campaign-service"));
            assertThat(command.getValue().sourceType()).isEqualTo("CAMPAIGN_TASK");
            assertThat(command.getValue().sourceId()).isEqualTo("task-1");
        }

        @ParameterizedTest
        @ValueSource(strings = {"Campaign-Service", "campaign service", "a/b", "x;drop", ""})
        void invalidCallerLoggedAsUnknown(String caller) throws Exception {
            create(VALID, PAYOUT_SECRET, caller).andExpect(status().isCreated());
            verify(useCase).create(any(), eq("service:unknown"));
        }

        @Test
        void callerLongerThan50IsUnknown() throws Exception {
            create(VALID, PAYOUT_SECRET, "a".repeat(51)).andExpect(status().isCreated());
            verify(useCase).create(any(), eq("service:unknown"));
        }

        @Test
        void missingCallerIsUnknown() throws Exception {
            create(VALID, PAYOUT_SECRET, null).andExpect(status().isCreated());
            verify(useCase).create(any(), eq("service:unknown"));
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"wrong", "TEST-PAYOUT-SECRET-0123456789ABCDEF", "test-payout-secret-0123456789abcde",
                "test-payout-secret-0123456789abcdef ", INTERNAL_SECRET})
        void wrongOrMissingSecretIs403(String secret) throws Exception {
            create(VALID, secret, "campaign-service").andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("AUTH_001"));
            verifyNoInteractions(useCase);
        }

        @Test
        void jwtAdminIsNotEnoughWithoutSecret() throws Exception {
            mvc.perform(post(BASE).with(admin()).contentType(MediaType.APPLICATION_JSON).content(VALID))
                    .andExpect(status().isForbidden());
            verifyNoInteractions(useCase);
        }

        @Test
        void sourceTypeMissingIs400() throws Exception {
            create(VALID.replace("\"sourceType\":\"CAMPAIGN_TASK\",", ""), PAYOUT_SECRET, "campaign-service")
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("REQ_003"));
            verifyNoInteractions(useCase);
        }

        @Test
        void sourceTypeEmptyIs400() throws Exception {
            create(VALID.replace("\"CAMPAIGN_TASK\"", "\"\""), PAYOUT_SECRET, "campaign-service")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_003"));
        }

        @Test
        void sourceTypeWhitespaceIs400() throws Exception {
            // "   " trượt @Pattern ^[A-Z0-9_]*$ → REQ_001 trước khi tới controller
            create(VALID.replace("\"CAMPAIGN_TASK\"", "\"   \""), PAYOUT_SECRET, "campaign-service")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_001"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("com.influencer.payment.api.web.PayoutControllerRequestTest#invalidFields")
        void sameDtoValidationAsAdminApi(String caseName, String body, String field) throws Exception {
            create(body, PAYOUT_SECRET, "campaign-service").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors['" + field + "']").exists());
            verify(useCase, never()).create(any(), any());
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("com.influencer.payment.api.web.PayoutControllerRequestTest#malformedBodies")
        void malformedBodyIs400(String caseName, String body) throws Exception {
            create(body, PAYOUT_SECRET, "campaign-service").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("REQ_002"));
        }

        @Test
        void invalidBodyWithoutSecretIs400BeforeSecretCheck() throws Exception {
            // Hành vi hiện tại: @Valid chạy trước check(header) → lộ lỗi validation cho caller không có secret.
            create("{}", null, null).andExpect(status().isBadRequest());
            verifyNoInteractions(useCase);
        }
    }

    @Nested
    class Get {

        @Test
        void happy() throws Exception {
            mvc.perform(get(BASE + "/" + payoutId).header("X-Payout-Secret", PAYOUT_SECRET))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"));
        }

        @Test
        void missingOrWrongSecret() throws Exception {
            mvc.perform(get(BASE + "/" + payoutId)).andExpect(status().isForbidden());
            mvc.perform(get(BASE + "/" + payoutId).header("X-Payout-Secret", "nope")).andExpect(status().isForbidden());
            mvc.perform(get(BASE + "/" + payoutId).header("X-Internal-Secret", INTERNAL_SECRET))
                    .andExpect(status().isForbidden());
            verifyNoInteractions(useCase);
        }

        @ParameterizedTest
        @MethodSource("com.influencer.payment.api.web.InternalPayoutControllerRequestTest#badUuids")
        void badUuid(String id) throws Exception {
            mvc.perform(get(BASE + "/" + id).header("X-Payout-Secret", PAYOUT_SECRET))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_002"));
        }

        @Test
        void notFound() throws Exception {
            when(useCase.get(any())).thenThrow(new PayoutNotFoundException(payoutId));
            mvc.perform(get(BASE + "/" + payoutId).header("X-Payout-Secret", PAYOUT_SECRET))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PAY_001"));
        }
    }

    @Nested
    class SecretConfiguration {

        @Test
        void secretShorterThan32CharsFailsStartup() {
            PayoutUseCase uc = mock(PayoutUseCase.class);
            assertThatThrownBy(() -> new InternalPayoutController("a".repeat(31), uc))
                    .isInstanceOf(IllegalStateException.class);
        }

        @Test
        void secretOf32CharsAccepted() {
            new InternalPayoutController("a".repeat(32), mock(PayoutUseCase.class));
        }
    }

    static Stream<Arguments> badUuids() {
        return Stream.of(BAD_UUIDS).map(Arguments::of);
    }
}
