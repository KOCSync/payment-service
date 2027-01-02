package com.influencer.payment.api.web;

import com.influencer.payment.api.security.SecurityConfig;
import com.influencer.payment.core.application.port.in.CreatePayoutCommand;
import com.influencer.payment.core.application.port.in.PayoutUseCase;
import com.influencer.payment.core.domain.exception.PayoutNotConfiguredException;
import com.influencer.payment.core.domain.exception.PayoutNotFoundException;
import com.influencer.payment.core.domain.exception.PayosRejectedException;
import com.influencer.payment.core.domain.model.PayoutEvent;
import com.influencer.payment.core.domain.model.PayoutEventType;
import com.influencer.payment.core.domain.model.PayoutStatus;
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
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static com.influencer.payment.api.web.WebTestSupport.BAD_UUIDS;
import static com.influencer.payment.api.web.WebTestSupport.NOW;
import static com.influencer.payment.api.web.WebTestSupport.USER_ID;
import static com.influencer.payment.api.web.WebTestSupport.admin;
import static com.influencer.payment.api.web.WebTestSupport.business;
import static com.influencer.payment.api.web.WebTestSupport.payout;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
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

/** /api/v1/payouts (chỉ ADMIN): dữ liệu request đầu vào của lệnh chi hộ. */
@WebMvcTest(controllers = PayoutController.class)
@Import(SecurityConfig.class)
class PayoutControllerRequestTest {

    private static final String BASE = "/api/v1/payouts";
    /** Body hợp lệ tối thiểu; các case sai format thay từng field. */
    static final String VALID = """
            {"amount":100000,"description":"Chi KOC task 1","toBin":"970415","toAccountNumber":"0123456789",
             "category":["koc_fee"],"sourceType":"CAMPAIGN_TASK","sourceId":"task-1",
             "recipientKocId":"33333333-3333-3333-3333-333333333333"}""";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private PayoutUseCase useCase;

    private final UUID payoutId = UUID.randomUUID();

    @BeforeEach
    void stubHappy() {
        org.mockito.Mockito.reset(useCase);
        when(useCase.create(any(), any())).thenReturn(payout(payoutId, PayoutStatus.PROCESSING));
        when(useCase.get(any())).thenReturn(payout(payoutId, PayoutStatus.SUCCEEDED));
        when(useCase.sync(any(), any())).thenReturn(payout(payoutId, PayoutStatus.SUCCEEDED));
        when(useCase.list(any(), anyInt())).thenReturn(List.of(payout(payoutId, PayoutStatus.PENDING)));
    }

    private ResultActions create(String json) throws Exception {
        return mvc.perform(post(BASE).with(admin()).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Nested
    class CreateHappy {

        @Test
        void fullRequestReturns201MaskedAccount() throws Exception {
            create(VALID).andExpect(status().isCreated())
                    .andExpect(jsonPath("$.id").value(payoutId.toString()))
                    .andExpect(jsonPath("$.status").value("PROCESSING"))
                    .andExpect(jsonPath("$.toAccountNumberMasked").value("******6789"))
                    .andExpect(jsonPath("$.toAccountNumber").doesNotExist());
            ArgumentCaptor<CreatePayoutCommand> command = ArgumentCaptor.forClass(CreatePayoutCommand.class);
            verify(useCase).create(command.capture(), eq("admin:" + USER_ID));
            assertThat(command.getValue().amount()).isEqualTo(100_000L);
            assertThat(command.getValue().toBin()).isEqualTo("970415");
            assertThat(command.getValue().category()).containsExactly("koc_fee");
            assertThat(command.getValue().platformFee()).isZero();
        }

        @Test
        void minimalRequest() throws Exception {
            create("{\"amount\":1000,\"description\":\"a\",\"toBin\":\"970415\",\"toAccountNumber\":\"1234\"}")
                    .andExpect(status().isCreated());
            ArgumentCaptor<CreatePayoutCommand> command = ArgumentCaptor.forClass(CreatePayoutCommand.class);
            verify(useCase).create(command.capture(), any());
            assertThat(command.getValue().sourceType()).isNull();
            assertThat(command.getValue().category()).isNull();
        }

        @Test
        void blankSourceBecomesNull() throws Exception {
            create(VALID.replace("\"CAMPAIGN_TASK\"", "\"\"").replace("\"task-1\"", "\"   \""))
                    .andExpect(status().isCreated());
            ArgumentCaptor<CreatePayoutCommand> command = ArgumentCaptor.forClass(CreatePayoutCommand.class);
            verify(useCase).create(command.capture(), any());
            assertThat(command.getValue().sourceType()).isNull();
            assertThat(command.getValue().sourceId()).isNull();
        }

        @Test
        void emptyCategoryListAllowed() throws Exception {
            create(VALID.replace("[\"koc_fee\"]", "[]")).andExpect(status().isCreated());
        }
    }

    @Nested
    class CreateInvalid {

        @Test
        void noBody() throws Exception {
            mvc.perform(post(BASE).with(admin()).contentType(MediaType.APPLICATION_JSON))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_002"));
        }

        @Test
        void emptyObjectListsAllRequiredFields() throws Exception {
            create("{}").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("REQ_001"))
                    .andExpect(jsonPath("$.errors.amount").exists())
                    .andExpect(jsonPath("$.errors.description").exists())
                    .andExpect(jsonPath("$.errors.toBin").exists())
                    .andExpect(jsonPath("$.errors.toAccountNumber").exists());
            verifyNoInteractions(useCase);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("com.influencer.payment.api.web.PayoutControllerRequestTest#invalidFields")
        void invalidFieldIs400(String caseName, String body, String field) throws Exception {
            create(body).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("REQ_001"))
                    .andExpect(jsonPath("$.errors['" + field + "']").exists());
            verify(useCase, never()).create(any(), any());
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("com.influencer.payment.api.web.PayoutControllerRequestTest#malformedBodies")
        void malformedIs400(String caseName, String body) throws Exception {
            create(body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_002"));
            verify(useCase, never()).create(any(), any());
        }

        @ParameterizedTest
        @ValueSource(longs = {1000, 10_000_000_000L})
        void amountEdgesAccepted(long amount) throws Exception {
            create(VALID.replace("100000", String.valueOf(amount))).andExpect(status().isCreated());
        }

        @Test
        void accountNumberBoundaries() throws Exception {
            create(VALID.replace("0123456789", "1234")).andExpect(status().isCreated());
            create(VALID.replace("0123456789", "A".repeat(30))).andExpect(status().isCreated());
        }

        @Test
        void categoryBoundaries() throws Exception {
            create(VALID.replace("[\"koc_fee\"]", "[\"a\",\"b\",\"c\",\"d\",\"e\"]")).andExpect(status().isCreated());
            create(VALID.replace("[\"koc_fee\"]", "[\"" + "a".repeat(50) + "\"]")).andExpect(status().isCreated());
        }

        @Test
        void numericStringAmountStillAccepted() throws Exception {
            // Chiều chuỗi → số giữ nguyên (không vỡ FE/mobile)
            create(VALID.replace("100000", "\"100000\"")).andExpect(status().isCreated());
        }

        @Test
        void decimalAmountRejected() throws Exception {
            create(VALID.replace("100000", "100000.7")).andExpect(status().isBadRequest());
        }

        @Test
        void payosRejectionMapsTo502() throws Exception {
            when(useCase.create(any(), any())).thenThrow(new PayosRejectedException("214", "Số dư không đủ"));
            create(VALID).andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value("PAY_003"));
        }

        @Test
        void payoutChannelNotConfiguredIs503() throws Exception {
            when(useCase.create(any(), any())).thenThrow(new PayoutNotConfiguredException());
            create(VALID).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("PAY_005"));
        }

        @Test
        void serviceLimitIs400() throws Exception {
            when(useCase.create(any(), any())).thenThrow(new IllegalArgumentException("Vượt PAYOUT_MAX_AMOUNT"));
            create(VALID).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_003"));
        }
    }

    @Nested
    class Auth {

        @Test
        void noTokenIs401() throws Exception {
            mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content(VALID))
                    .andExpect(status().isUnauthorized());
            mvc.perform(get(BASE)).andExpect(status().isUnauthorized());
            mvc.perform(get(BASE + "/balance")).andExpect(status().isUnauthorized());
            mvc.perform(get(BASE + "/" + UUID.randomUUID())).andExpect(status().isUnauthorized());
            mvc.perform(get(BASE + "/" + UUID.randomUUID() + "/events")).andExpect(status().isUnauthorized());
            mvc.perform(post(BASE + "/" + UUID.randomUUID() + "/sync")).andExpect(status().isUnauthorized());
        }

        @Test
        void businessIs403OnEveryEndpoint() throws Exception {
            mvc.perform(post(BASE).with(business()).contentType(MediaType.APPLICATION_JSON).content(VALID))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_001"));
            mvc.perform(get(BASE).with(business())).andExpect(status().isForbidden());
            mvc.perform(get(BASE + "/balance").with(business())).andExpect(status().isForbidden());
            mvc.perform(get(BASE + "/" + payoutId).with(business())).andExpect(status().isForbidden());
            mvc.perform(get(BASE + "/" + payoutId + "/events").with(business())).andExpect(status().isForbidden());
            mvc.perform(post(BASE + "/" + payoutId + "/sync").with(business())).andExpect(status().isForbidden());
            verifyNoInteractions(useCase);
        }

        @Test
        void invalidBodyFromBusinessIs400BeforeRoleCheck() throws Exception {
            // Hành vi hiện tại: @Valid (resolve tham số) chạy trước proxy @PreAuthorize → body sai nhận 400, không phải 403.
            mvc.perform(post(BASE).with(business()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isBadRequest());
            verifyNoInteractions(useCase);
        }
    }

    @Nested
    class Cancel {

        @Test
        void cancelIsAlways409AndNeverTouchesUseCase() throws Exception {
            // Lệnh đã gửi payOS thì không huỷ được; lệnh chưa gửi do job tự gửi lại / tự đánh dấu FAILED.
            mvc.perform(post(BASE + "/" + payoutId + "/cancel").with(admin()))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("PAY_002"))
                    .andExpect(jsonPath("$.message").value("Lệnh đã gửi payOS, không huỷ được"));
            verifyNoInteractions(useCase);
        }

        @Test
        void cancelNeedsAdmin() throws Exception {
            mvc.perform(post(BASE + "/" + payoutId + "/cancel")).andExpect(status().isUnauthorized());
            mvc.perform(post(BASE + "/" + payoutId + "/cancel").with(business())).andExpect(status().isForbidden());
        }
    }

    @Nested
    class ListAndRead {

        @Test
        void listDefaultLimit50() throws Exception {
            mvc.perform(get(BASE).with(admin())).andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].id").value(payoutId.toString()));
            verify(useCase).list(isNull(), eq(50));
        }

        @ParameterizedTest
        @ValueSource(strings = {"PENDING", "PROCESSING", "SUCCEEDED", "FAILED", "CANCELLED", "REVERSED"})
        void listByEveryStatus(String status) throws Exception {
            mvc.perform(get(BASE).param("status", status).with(admin())).andExpect(status().isOk());
            verify(useCase).list(eq(PayoutStatus.valueOf(status)), eq(50));
        }

        @ParameterizedTest
        @ValueSource(strings = {"DONE", "succeeded", "1", "SUCCEEDED,FAILED"})
        void listUnknownStatusIs400(String status) throws Exception {
            mvc.perform(get(BASE).param("status", status).with(admin()))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_002"));
            verifyNoInteractions(useCase);
        }

        @ParameterizedTest
        @ValueSource(strings = {"abc", "1.5", "2147483648", "-2147483649", "1e2"})
        void listLimitNotIntIs400(String limit) throws Exception {
            mvc.perform(get(BASE).param("limit", limit).with(admin()))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_002"));
        }

        @Test
        void blankStatusAndLimitFallBackToDefaults() throws Exception {
            // Spring coi "" / " " là không truyền: status → null, limit → 50
            mvc.perform(get(BASE).param("status", " ").param("limit", "").with(admin())).andExpect(status().isOk());
            verify(useCase).list(isNull(), eq(50));
        }

        @ParameterizedTest
        @ValueSource(ints = {-1, 0, 1, 200, 201, Integer.MAX_VALUE})
        void listLimitPassedToServiceWhichClamps(int limit) throws Exception {
            mvc.perform(get(BASE).param("limit", String.valueOf(limit)).with(admin())).andExpect(status().isOk());
            verify(useCase).list(isNull(), eq(limit));
        }

        @Test
        void balance() throws Exception {
            when(useCase.balance()).thenReturn(Map.of("balance", "5000000"));
            mvc.perform(get(BASE + "/balance").with(admin())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.balance").value("5000000"));
        }

        @Test
        void balanceWhenChannelNotConfigured() throws Exception {
            when(useCase.balance()).thenThrow(new PayoutNotConfiguredException());
            mvc.perform(get(BASE + "/balance").with(admin())).andExpect(status().isServiceUnavailable());
        }

        @Test
        void getAndEventsAndSync() throws Exception {
            when(useCase.events(any())).thenReturn(List.of(new PayoutEvent(UUID.randomUUID(), payoutId,
                    PayoutEventType.CREATED, null, PayoutStatus.PENDING, 100_000L, null, null, null, null, "{}",
                    "admin:x", NOW)));
            mvc.perform(get(BASE + "/" + payoutId).with(admin())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("SUCCEEDED"));
            mvc.perform(get(BASE + "/" + payoutId + "/events").with(admin())).andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].eventType").value("CREATED"));
            mvc.perform(post(BASE + "/" + payoutId + "/sync").with(admin())).andExpect(status().isOk());
            verify(useCase).sync(payoutId, "admin:" + USER_ID);
        }

        @ParameterizedTest
        @MethodSource("com.influencer.payment.api.web.PayoutControllerRequestTest#badUuidPaths")
        void badUuidInPath(String path, String method) throws Exception {
            var request = "GET".equals(method) ? get(path) : post(path);
            mvc.perform(request.with(admin()))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_002"));
            verifyNoInteractions(useCase);
        }

        @Test
        void notFoundIs404() throws Exception {
            when(useCase.get(any())).thenThrow(new PayoutNotFoundException(payoutId));
            when(useCase.events(any())).thenThrow(new PayoutNotFoundException(payoutId));
            when(useCase.sync(any(), any())).thenThrow(new PayoutNotFoundException(payoutId));
            mvc.perform(get(BASE + "/" + payoutId).with(admin()))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PAY_001"));
            mvc.perform(get(BASE + "/" + payoutId + "/events").with(admin())).andExpect(status().isNotFound());
            mvc.perform(post(BASE + "/" + payoutId + "/sync").with(admin())).andExpect(status().isNotFound());
        }
    }

    /** (tên case, body, field lỗi) — dùng chung cho /internal/payouts. */
    static Stream<Arguments> invalidFields() {
        return Stream.of(
                Arguments.of("amount thiếu (primitive → 0)", VALID.replace("\"amount\":100000,", ""), "amount"),
                Arguments.of("amount null (→ 0)", VALID.replace("100000", "null"), "amount"),
                Arguments.of("amount âm", VALID.replace("100000", "-1"), "amount"),
                Arguments.of("amount 0", VALID.replace("100000", "0"), "amount"),
                Arguments.of("amount 999 (min-1)", VALID.replace("100000", "999"), "amount"),
                Arguments.of("amount max+1", VALID.replace("100000", "10000000001"), "amount"),
                Arguments.of("amount Long.MAX", VALID.replace("100000", String.valueOf(Long.MAX_VALUE)), "amount"),
                Arguments.of("description thiếu", VALID.replace("\"description\":\"Chi KOC task 1\",", ""), "description"),
                Arguments.of("description null", VALID.replace("\"Chi KOC task 1\"", "null"), "description"),
                Arguments.of("description rỗng", VALID.replace("\"Chi KOC task 1\"", "\"\""), "description"),
                Arguments.of("description khoảng trắng", VALID.replace("\"Chi KOC task 1\"", "\"   \""), "description"),
                Arguments.of("description có dấu", VALID.replace("Chi KOC task 1", "Chi tiền KOC"), "description"),
                Arguments.of("description 26 ký tự", VALID.replace("Chi KOC task 1", "a".repeat(26)), "description"),
                Arguments.of("toBin thiếu", VALID.replace("\"toBin\":\"970415\",", ""), "toBin"),
                Arguments.of("toBin rỗng", VALID.replace("\"970415\"", "\"\""), "toBin"),
                Arguments.of("toBin 5 số", VALID.replace("\"970415\"", "\"97041\""), "toBin"),
                Arguments.of("toBin 7 số", VALID.replace("\"970415\"", "\"9704150\""), "toBin"),
                Arguments.of("toBin có chữ", VALID.replace("\"970415\"", "\"97041a\""), "toBin"),
                Arguments.of("toBin có khoảng trắng", VALID.replace("\"970415\"", "\" 970415\""), "toBin"),
                Arguments.of("toAccountNumber thiếu", VALID.replace("\"toAccountNumber\":\"0123456789\",", ""),
                        "toAccountNumber"),
                Arguments.of("toAccountNumber 3 ký tự", VALID.replace("0123456789", "123"), "toAccountNumber"),
                Arguments.of("toAccountNumber 31 ký tự", VALID.replace("0123456789", "1".repeat(31)), "toAccountNumber"),
                Arguments.of("toAccountNumber có dấu gạch", VALID.replace("0123456789", "0123-456"), "toAccountNumber"),
                Arguments.of("toAccountNumber có khoảng trắng", VALID.replace("0123456789", "0123 4567"),
                        "toAccountNumber"),
                Arguments.of("category 6 phần tử", VALID.replace("[\"koc_fee\"]",
                        "[\"a\",\"b\",\"c\",\"d\",\"e\",\"f\"]"), "category"),
                Arguments.of("category chữ hoa", VALID.replace("koc_fee", "KOC"), "category[0]"),
                Arguments.of("category rỗng", VALID.replace("koc_fee", ""), "category[0]"),
                Arguments.of("category 51 ký tự", VALID.replace("koc_fee", "a".repeat(51)), "category[0]"),
                Arguments.of("sourceType chữ thường", VALID.replace("CAMPAIGN_TASK", "campaign_task"), "sourceType"),
                Arguments.of("sourceType 51 ký tự", VALID.replace("CAMPAIGN_TASK", "A".repeat(51)), "sourceType"),
                Arguments.of("sourceId 101 ký tự", VALID.replace("task-1", "x".repeat(101)), "sourceId"));
    }

    static Stream<Arguments> malformedBodies() {
        return Stream.of(
                Arguments.of("JSON hỏng", "{\"amount\":1000"),
                Arguments.of("dấu phẩy thừa", VALID.replace("}", ",}")),
                Arguments.of("mảng thay object", "[" + VALID + "]"),
                Arguments.of("amount là chữ", VALID.replace("100000", "\"abc\"")),
                Arguments.of("amount là boolean", VALID.replace("100000", "true")),
                Arguments.of("amount tràn long", VALID.replace("100000", "9223372036854775808")),
                Arguments.of("recipientKocId sai UUID", VALID.replace("33333333-3333-3333-3333-333333333333", "abc")),
                Arguments.of("recipientKocId là số", VALID.replace("\"33333333-3333-3333-3333-333333333333\"", "1")),
                Arguments.of("category là chuỗi", VALID.replace("[\"koc_fee\"]", "\"koc_fee\"")),
                Arguments.of("category là object", VALID.replace("[\"koc_fee\"]", "{}")),
                Arguments.of("description là object", VALID.replace("\"Chi KOC task 1\"", "{}")),
                // Số / boolean vào field String → 400, không ép thành chuỗi
                Arguments.of("toBin là số", VALID.replace("\"970415\"", "970415")),
                Arguments.of("toAccountNumber là số", VALID.replace("\"0123456789\"", "123456789")),
                Arguments.of("description là số", VALID.replace("\"Chi KOC task 1\"", "12345")),
                Arguments.of("description là boolean", VALID.replace("\"Chi KOC task 1\"", "true")),
                Arguments.of("sourceId là số thập phân", VALID.replace("\"task-1\"", "1.5")),
                Arguments.of("category có phần tử số", VALID.replace("[\"koc_fee\"]", "[123]")),
                Arguments.of("category có phần tử boolean", VALID.replace("[\"koc_fee\"]", "[false]")));
    }

    static Stream<Arguments> badUuidPaths() {
        return Stream.of(BAD_UUIDS).flatMap(id -> Stream.of(
                Arguments.of(BASE + "/" + id, "GET"),
                Arguments.of(BASE + "/" + id + "/events", "GET"),
                Arguments.of(BASE + "/" + id + "/sync", "POST")));
    }
}
