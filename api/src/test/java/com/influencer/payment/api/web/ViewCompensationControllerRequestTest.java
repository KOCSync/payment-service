package com.influencer.payment.api.web;

import com.influencer.payment.api.security.SecurityConfig;
import com.influencer.payment.core.application.service.ViewCompensationService;
import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;
import com.influencer.payment.core.domain.model.ViewCompensation;
import com.influencer.payment.core.domain.model.ViewCompensation.Agreement;
import com.influencer.payment.core.domain.model.ViewCompensation.HistoricalPost;
import com.influencer.payment.core.domain.model.ViewCompensation.Post;
import com.influencer.payment.core.domain.model.ViewCompensation.Snapshot;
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

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.influencer.payment.api.web.WebTestSupport.BAD_UUIDS;
import static com.influencer.payment.api.web.WebTestSupport.INTERNAL_SECRET;
import static com.influencer.payment.api.web.WebTestSupport.NOW;
import static com.influencer.payment.api.web.WebTestSupport.USER_ID;
import static com.influencer.payment.api.web.WebTestSupport.asRole;
import static com.influencer.payment.api.web.WebTestSupport.business;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Mô phỏng tính tiền theo lượt xem (bật bằng app.view-compensation.enabled): internal + quyết định moderator. */
@WebMvcTest(controllers = ViewCompensationController.class, properties = "app.view-compensation.enabled=true")
@Import(SecurityConfig.class)
class ViewCompensationControllerRequestTest {

    private static final String INTERNAL = "/api/v1/internal/view-compensation";
    private static final UUID TASK = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID KOC = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final UUID POST_ID = UUID.fromString("66666666-6666-6666-6666-666666666666");

    static final String AGREEMENT = "{\"taskId\":\"" + TASK + "\",\"kocId\":\"" + KOC
            + "\",\"platform\":\"tiktok\",\"agreedFee\":1000000,\"taskPercent\":40}";
    static final String POST = "{\"id\":\"" + POST_ID + "\",\"taskId\":\"" + TASK + "\",\"kocId\":\"" + KOC
            + "\",\"platform\":\"TIKTOK\",\"publishedAt\":\"2026-12-01T10:00:00Z\"}";
    static final String SNAPSHOT = "{\"id\":\"" + UUID.randomUUID() + "\",\"postId\":\"" + POST_ID
            + "\",\"views\":12000,\"observedAt\":\"2026-12-08T10:00:00Z\",\"eligible\":true}";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private ViewCompensationService service;

    private final ViewCompensation simulation = mock(ViewCompensation.class);

    @BeforeEach
    void stub() {
        org.mockito.Mockito.reset(service);
        when(simulation.status()).thenReturn(ViewCompensation.Status.RESERVED);
        when(service.reserve(any(), anyList())).thenReturn(simulation);
        when(service.get(any())).thenReturn(simulation);
        when(service.complete(any(), any())).thenReturn(simulation);
        when(service.closeViews(any(), anyList(), anyBoolean())).thenReturn(simulation);
        when(service.decide(any(), any(), anyBoolean())).thenReturn(simulation);
        when(service.settledByTasks(anyList())).thenReturn(List.of(
                new ViewCompensationService.SettlementStat(TASK, new BigDecimal("800000"), 12_000L, NOW)));
    }

    private ResultActions internalPost(String path, String body) throws Exception {
        return mvc.perform(post(INTERNAL + path).header("X-Internal-Secret", INTERNAL_SECRET)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static ResultActions expect400(ResultActions actions) throws Exception {
        return actions.andExpect(status().isBadRequest());
    }

    @Nested
    class Reserve {

        @Test
        void happyWithHistory() throws Exception {
            internalPost("", "{\"agreement\":" + AGREEMENT + ",\"history\":[{\"post\":" + POST
                    + ",\"eligible\":true,\"snapshots\":[" + SNAPSHOT + "]}]}")
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RESERVED"));
            ArgumentCaptor<Agreement> agreement = ArgumentCaptor.forClass(Agreement.class);
            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<HistoricalPost>> history = ArgumentCaptor.forClass(List.class);
            verify(service).reserve(agreement.capture(), history.capture());
            assertThat(agreement.getValue().platform()).isEqualTo("TIKTOK");
            assertThat(history.getValue()).hasSize(1);
            assertThat(history.getValue().get(0).snapshots().get(0).views()).isEqualTo(12_000L);
        }

        @Test
        void historyMissingOrNullBecomesEmpty() throws Exception {
            internalPost("", "{\"agreement\":" + AGREEMENT + "}").andExpect(status().isOk());
            internalPost("", "{\"agreement\":" + AGREEMENT + ",\"history\":null}").andExpect(status().isOk());
            internalPost("", "{\"agreement\":" + AGREEMENT + ",\"history\":[]}").andExpect(status().isOk());
        }

        @Test
        void percentBoundaries() throws Exception {
            internalPost("", "{\"agreement\":" + AGREEMENT.replace("\"taskPercent\":40", "\"taskPercent\":100") + "}")
                    .andExpect(status().isOk());
            internalPost("", "{\"agreement\":" + AGREEMENT.replace("\"taskPercent\":40", "\"taskPercent\":0.01") + "}")
                    .andExpect(status().isOk());
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("com.influencer.payment.api.web.ViewCompensationControllerRequestTest#invalidReserve")
        void invalidIs400(String caseName, String body) throws Exception {
            expect400(internalPost("", body));
            verifyNoInteractions(service);
        }

        @Test
        void lockedAgreementChangedIs409() throws Exception {
            when(service.reserve(any(), anyList()))
                    .thenThrow(new InvalidPaymentStateException("Task compensation agreement is already locked"));
            internalPost("", "{\"agreement\":" + AGREEMENT + "}")
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PAY_002"));
        }
    }

    @Nested
    class Secret {

        @ParameterizedTest
        @ValueSource(strings = {"", "wrong", "TEST-INTERNAL-SECRET"})
        void wrongSecretIs403(String secret) throws Exception {
            mvc.perform(post(INTERNAL).header("X-Internal-Secret", secret).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"agreement\":" + AGREEMENT + "}"))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_001"));
            verifyNoInteractions(service);
        }

        @Test
        void missingSecretOnEveryInternalEndpoint() throws Exception {
            mvc.perform(post(INTERNAL).contentType(MediaType.APPLICATION_JSON).content("{\"agreement\":" + AGREEMENT + "}"))
                    .andExpect(status().isForbidden());
            mvc.perform(get(INTERNAL + "/" + TASK)).andExpect(status().isForbidden());
            mvc.perform(post(INTERNAL + "/stats/by-task").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"taskIds\":[]}")).andExpect(status().isForbidden());
            mvc.perform(post(INTERNAL + "/" + TASK + "/complete").contentType(MediaType.APPLICATION_JSON)
                    .content(POST)).andExpect(status().isForbidden());
            mvc.perform(post(INTERNAL + "/" + TASK + "/close-views").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"flagged\":false}")).andExpect(status().isForbidden());
            verifyNoInteractions(service);
        }
    }

    @Nested
    class GetOne {

        @Test
        void happy() throws Exception {
            mvc.perform(get(INTERNAL + "/" + TASK).header("X-Internal-Secret", INTERNAL_SECRET))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RESERVED"));
        }

        @Test
        void notFoundIs404() throws Exception {
            when(service.get(any())).thenThrow(new ViewCompensationService.NotFound());
            mvc.perform(get(INTERNAL + "/" + TASK).header("X-Internal-Secret", INTERNAL_SECRET))
                    .andExpect(status().isNotFound());
        }

        @ParameterizedTest
        @MethodSource("com.influencer.payment.api.web.ViewCompensationControllerRequestTest#badUuids")
        void badUuid(String bad) throws Exception {
            mvc.perform(get(INTERNAL + "/" + bad).header("X-Internal-Secret", INTERNAL_SECRET))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_002"));
        }
    }

    @Nested
    class StatsByTask {

        private static String uuids(int count) {
            return IntStream.range(0, count).mapToObj(i -> "\"" + UUID.randomUUID() + "\"")
                    .collect(Collectors.joining(",", "[", "]"));
        }

        @Test
        void happy() throws Exception {
            internalPost("/stats/by-task", "{\"taskIds\":[\"" + TASK + "\"]}")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].taskId").value(TASK.toString()))
                    .andExpect(jsonPath("$[0].views").value(12000));
        }

        @Test
        void sizeBoundaries() throws Exception {
            internalPost("/stats/by-task", "{\"taskIds\":[]}").andExpect(status().isOk());
            internalPost("/stats/by-task", "{\"taskIds\":" + uuids(1000) + "}").andExpect(status().isOk());
            internalPost("/stats/by-task", "{\"taskIds\":" + uuids(1001) + "}")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.taskIds").exists());
        }

        @ParameterizedTest
        @ValueSource(strings = {"{}", "{\"taskIds\":null}", "{\"taskIds\":[null]}", "{\"taskIds\":[\"abc\"]}",
                "{\"taskIds\":\"" + "44444444-4444-4444-4444-444444444444" + "\"}", "{\"taskIds\":[1]}",
                "{\"taskIds\":[", "[]"})
        void invalidIs400(String body) throws Exception {
            expect400(internalPost("/stats/by-task", body));
            verify(service, org.mockito.Mockito.never()).settledByTasks(anyList());
        }
    }

    @Nested
    class Complete {

        @Test
        void happy() throws Exception {
            internalPost("/" + TASK + "/complete", POST).andExpect(status().isOk());
            ArgumentCaptor<Post> post = ArgumentCaptor.forClass(Post.class);
            verify(service).complete(eq(TASK), post.capture());
            assertThat(post.getValue().id()).isEqualTo(POST_ID);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("com.influencer.payment.api.web.ViewCompensationControllerRequestTest#invalidPost")
        void invalidPostIs400(String caseName, String body) throws Exception {
            expect400(internalPost("/" + TASK + "/complete", body));
            verifyNoInteractions(service);
        }

        @Test
        void noBody() throws Exception {
            mvc.perform(post(INTERNAL + "/" + TASK + "/complete").header("X-Internal-Secret", INTERNAL_SECRET)
                            .contentType(MediaType.APPLICATION_JSON))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_002"));
        }

        @Test
        void wrongStateIs409AndNotFoundIs404() throws Exception {
            when(service.complete(any(), any())).thenThrow(new InvalidPaymentStateException("Bài đăng khác task"));
            internalPost("/" + TASK + "/complete", POST).andExpect(status().isConflict());
            org.mockito.Mockito.doThrow(new ViewCompensationService.NotFound()).when(service).complete(any(), any());
            internalPost("/" + TASK + "/complete", POST).andExpect(status().isNotFound());
        }

        @Test
        void badTaskUuid() throws Exception {
            internalPost("/abc/complete", POST).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("REQ_002"));
        }
    }

    @Nested
    class CloseViews {

        @Test
        void happy() throws Exception {
            internalPost("/" + TASK + "/close-views", "{\"snapshots\":[" + SNAPSHOT + "],\"flagged\":true}")
                    .andExpect(status().isOk());
            verify(service).closeViews(eq(TASK), org.mockito.ArgumentMatchers.argThat(l -> l.size() == 1), eq(true));
        }

        @Test
        void snapshotsMissingBecomeEmpty() throws Exception {
            internalPost("/" + TASK + "/close-views", "{\"flagged\":false}").andExpect(status().isOk());
            verify(service).closeViews(eq(TASK), eq(List.of()), eq(false));
        }

        @Test
        void zeroViewsAllowed() throws Exception {
            internalPost("/" + TASK + "/close-views",
                    "{\"snapshots\":[" + SNAPSHOT.replace("12000", "0") + "],\"flagged\":false}")
                    .andExpect(status().isOk());
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("com.influencer.payment.api.web.ViewCompensationControllerRequestTest#invalidCloseViews")
        void invalidIs400(String caseName, String body) throws Exception {
            expect400(internalPost("/" + TASK + "/close-views", body));
            verifyNoInteractions(service);
        }
    }

    @Nested
    class Decision {

        private final String url = "/api/v1/view-compensation/" + TASK + "/decision";

        @Test
        void moderatorHappy() throws Exception {
            mvc.perform(post(url).with(asRole("moderator")).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"valid\":false}"))
                    .andExpect(status().isOk());
            verify(service).decide(TASK, USER_ID, false);
        }

        @Test
        void authAndRole() throws Exception {
            mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content("{\"valid\":true}"))
                    .andExpect(status().isUnauthorized());
            mvc.perform(post(url).with(business()).contentType(MediaType.APPLICATION_JSON).content("{\"valid\":true}"))
                    .andExpect(status().isForbidden());
            mvc.perform(post(url).with(asRole("admin")).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"valid\":true}")).andExpect(status().isForbidden());
            mvc.perform(post(url).header("X-Internal-Secret", INTERNAL_SECRET).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"valid\":true}")).andExpect(status().isUnauthorized());
            verifyNoInteractions(service);
        }

        @ParameterizedTest
        @ValueSource(strings = {"{}", "{\"valid\":null}", "{\"valid\":\"maybe\"}", "{\"valid\":[true]}",
                "{\"valid\":", "[]"})
        void invalidBodyIs400(String body) throws Exception {
            mvc.perform(post(url).with(asRole("moderator")).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
            verifyNoInteractions(service);
        }

        @Test
        void badTaskUuid() throws Exception {
            mvc.perform(post("/api/v1/view-compensation/abc/decision").with(asRole("moderator"))
                            .contentType(MediaType.APPLICATION_JSON).content("{\"valid\":true}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_002"));
        }

        @Test
        void moderatorSubjectNotUuidIs400() throws Exception {
            mvc.perform(post(url).with(jwt().jwt(j -> j.subject("moderator-1"))
                                    .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority(
                                            "ROLE_MODERATOR")))
                            .contentType(MediaType.APPLICATION_JSON).content("{\"valid\":true}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_003"));
        }

        @Test
        void alreadyDecidedIs409() throws Exception {
            when(service.decide(any(), any(), anyBoolean())).thenThrow(new InvalidPaymentStateException("Đã quyết"));
            mvc.perform(post(url).with(asRole("moderator")).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"valid\":true}")).andExpect(status().isConflict());
        }
    }

    static Stream<Arguments> badUuids() {
        return Stream.of(BAD_UUIDS).map(Arguments::of);
    }

    private static String reserveWithAgreement(String agreement) {
        return "{\"agreement\":" + agreement + "}";
    }

    static Stream<Arguments> invalidReserve() {
        return Stream.of(
                Arguments.of("object rỗng", "{}"),
                Arguments.of("agreement null", "{\"agreement\":null}"),
                Arguments.of("JSON hỏng", "{\"agreement\":"),
                Arguments.of("thiếu taskId", reserveWithAgreement(AGREEMENT.replace("\"taskId\":\"" + TASK + "\",", ""))),
                Arguments.of("taskId sai UUID", reserveWithAgreement(AGREEMENT.replace(TASK.toString(), "abc"))),
                Arguments.of("thiếu kocId", reserveWithAgreement(AGREEMENT.replace("\"kocId\":\"" + KOC + "\",", ""))),
                Arguments.of("platform rỗng", reserveWithAgreement(AGREEMENT.replace("\"tiktok\"", "\"\""))),
                Arguments.of("platform khoảng trắng", reserveWithAgreement(AGREEMENT.replace("\"tiktok\"", "\"  \""))),
                Arguments.of("platform null", reserveWithAgreement(AGREEMENT.replace("\"tiktok\"", "null"))),
                Arguments.of("agreedFee thiếu", reserveWithAgreement(AGREEMENT.replace("\"agreedFee\":1000000,", ""))),
                Arguments.of("agreedFee 0", reserveWithAgreement(AGREEMENT.replace("1000000", "0"))),
                Arguments.of("agreedFee âm", reserveWithAgreement(AGREEMENT.replace("1000000", "-1"))),
                Arguments.of("agreedFee là chữ", reserveWithAgreement(AGREEMENT.replace("1000000", "\"abc\""))),
                Arguments.of("taskPercent 0", reserveWithAgreement(AGREEMENT.replace("\"taskPercent\":40", "\"taskPercent\":0"))),
                Arguments.of("taskPercent 100.01", reserveWithAgreement(
                        AGREEMENT.replace("\"taskPercent\":40", "\"taskPercent\":100.01"))),
                Arguments.of("taskPercent âm", reserveWithAgreement(
                        AGREEMENT.replace("\"taskPercent\":40", "\"taskPercent\":-5"))),
                Arguments.of("history phần tử null", "{\"agreement\":" + AGREEMENT + ",\"history\":[null]}"),
                Arguments.of("history là object", "{\"agreement\":" + AGREEMENT + ",\"history\":{}}"),
                Arguments.of("history thiếu post", "{\"agreement\":" + AGREEMENT
                        + ",\"history\":[{\"eligible\":true,\"snapshots\":[]}]}"),
                Arguments.of("history thiếu snapshots", "{\"agreement\":" + AGREEMENT
                        + ",\"history\":[{\"post\":" + POST + ",\"eligible\":true}]}"),
                Arguments.of("history snapshot views âm", "{\"agreement\":" + AGREEMENT
                        + ",\"history\":[{\"post\":" + POST + ",\"eligible\":true,\"snapshots\":["
                        + SNAPSHOT.replace("12000", "-1") + "]}]}"),
                Arguments.of("history post publishedAt sai định dạng", "{\"agreement\":" + AGREEMENT
                        + ",\"history\":[{\"post\":" + POST.replace("2026-12-01T10:00:00Z", "01/12/2026")
                        + ",\"eligible\":true,\"snapshots\":[]}]}"));
    }

    static Stream<Arguments> invalidPost() {
        return Stream.of(
                Arguments.of("object rỗng", "{}"),
                Arguments.of("thiếu id", POST.replace("\"id\":\"" + POST_ID + "\",", "")),
                Arguments.of("id sai UUID", POST.replace(POST_ID.toString(), "xyz")),
                Arguments.of("thiếu publishedAt", POST.replace(",\"publishedAt\":\"2026-12-01T10:00:00Z\"", "")),
                Arguments.of("publishedAt sai định dạng", POST.replace("2026-12-01T10:00:00Z", "2026-13-01")),
                Arguments.of("publishedAt là số âm chuỗi", POST.replace("\"2026-12-01T10:00:00Z\"", "\"yesterday\"")),
                Arguments.of("platform rỗng", POST.replace("\"TIKTOK\"", "\"\"")),
                Arguments.of("JSON hỏng", POST.substring(0, POST.length() - 1) + ","),
                Arguments.of("body là mảng", "[" + POST + "]"));
    }

    static Stream<Arguments> invalidCloseViews() {
        return Stream.of(
                Arguments.of("object rỗng (thiếu flagged)", "{}"),
                Arguments.of("flagged null", "{\"flagged\":null}"),
                Arguments.of("flagged là chữ", "{\"flagged\":\"maybe\"}"),
                Arguments.of("snapshots phần tử null", "{\"snapshots\":[null],\"flagged\":false}"),
                Arguments.of("snapshot views null", "{\"snapshots\":[" + SNAPSHOT.replace("12000", "null")
                        + "],\"flagged\":false}"),
                Arguments.of("snapshot views âm", "{\"snapshots\":[" + SNAPSHOT.replace("12000", "-1")
                        + "],\"flagged\":false}"),
                Arguments.of("snapshot views tràn long", "{\"snapshots\":[" + SNAPSHOT.replace("12000",
                        "9223372036854775808") + "],\"flagged\":false}"),
                Arguments.of("snapshot observedAt sai", "{\"snapshots\":[" + SNAPSHOT.replace("2026-12-08T10:00:00Z",
                        "2026-12-08 10:00") + "],\"flagged\":false}"),
                Arguments.of("snapshot thiếu postId", "{\"snapshots\":[" + SNAPSHOT.replace("\"postId\":\"" + POST_ID
                        + "\",", "") + "],\"flagged\":false}"),
                Arguments.of("snapshots là object", "{\"snapshots\":{},\"flagged\":false}"));
    }
}
