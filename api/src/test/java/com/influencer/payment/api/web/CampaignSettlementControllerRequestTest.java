package com.influencer.payment.api.web;

import com.influencer.payment.api.security.SecurityConfig;
import com.influencer.payment.core.application.port.in.Actor;
import com.influencer.payment.core.application.port.in.CampaignSettlementUseCase;
import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;
import com.influencer.payment.core.domain.exception.OperationNotPermittedException;
import com.influencer.payment.core.domain.exception.PaymentNotFoundException;
import com.influencer.payment.core.domain.exception.PayoutNotConfiguredException;
import com.influencer.payment.core.domain.exception.PayosUnavailableException;
import com.influencer.payment.core.domain.exception.UpstreamUnavailableException;
import com.influencer.payment.core.domain.model.PaymentStatus;
import com.influencer.payment.core.domain.model.PayoutStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static com.influencer.payment.api.web.WebTestSupport.BAD_UUIDS;
import static com.influencer.payment.api.web.WebTestSupport.BUSINESS_PROFILE_ID;
import static com.influencer.payment.api.web.WebTestSupport.admin;
import static com.influencer.payment.api.web.WebTestSupport.business;
import static com.influencer.payment.api.web.WebTestSupport.koc;
import static com.influencer.payment.api.web.WebTestSupport.payment;
import static com.influencer.payment.api.web.WebTestSupport.payout;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** /api/v1/campaigns/{campaignId}/settlement/** (BUSINESS): path UUID, quyền, mapping lỗi nghiệp vụ. */
@WebMvcTest(controllers = CampaignSettlementController.class)
@Import(SecurityConfig.class)
class CampaignSettlementControllerRequestTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private CampaignSettlementUseCase useCase;

    private final UUID campaignId = UUID.randomUUID();
    private final UUID invitationId = UUID.randomUUID();
    private final UUID payoutId = UUID.randomUUID();

    private String base() {
        return "/api/v1/campaigns/" + campaignId + "/settlement";
    }

    @BeforeEach
    void stub() {
        org.mockito.Mockito.reset(useCase);
        CampaignSettlementUseCase.KocLine line = new CampaignSettlementUseCase.KocLine(invitationId, UUID.randomUUID(),
                1_000_000L, 800_000L, 80_000L, 720_000L, 3, 3, true, null, true, null);
        when(useCase.summary(any(), any(), any())).thenReturn(new CampaignSettlementUseCase.Summary(campaignId,
                5_000_000L, 5_000_000L, 800_000L, 0L, 80_000L, 10, null, List.of(line), null, 4_200_000L, false,
                "Chiến dịch chưa kết thúc"));
        when(useCase.createInvoice(any(), any(), any())).thenReturn(payment(UUID.randomUUID(), PaymentStatus.PENDING));
        when(useCase.payKoc(any(), any(), any(), any())).thenReturn(List.of(payout(payoutId, PayoutStatus.PROCESSING),
                payout(UUID.randomUUID(), PayoutStatus.PENDING)));
        when(useCase.refund(any(), any(), any())).thenReturn(List.of(payout(payoutId, PayoutStatus.PENDING),
                payout(UUID.randomUUID(), PayoutStatus.PROCESSING)));
    }

    @Test
    void summaryHappyForwardsBearerAndActor() throws Exception {
        mvc.perform(get(base()).with(business()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.campaignId").value(campaignId.toString()))
                .andExpect(jsonPath("$.kocs[0].invitationId").value(invitationId.toString()))
                .andExpect(jsonPath("$.kocs[0].netAmount").value(720000))
                .andExpect(jsonPath("$.kocs[0].payout").doesNotExist())
                .andExpect(jsonPath("$.openInvoice").doesNotExist())
                .andExpect(jsonPath("$.refundBlockReason").value("Chiến dịch chưa kết thúc"))
                .andExpect(jsonPath("$.refunds").isArray())
                .andExpect(jsonPath("$.refundedAmount").value(0))
                .andExpect(jsonPath("$.topUpAmount").value(0))
                .andExpect(jsonPath("$.kocDueAmount").value(0))
                .andExpect(jsonPath("$.kocs[0].payouts").isArray())
                .andExpect(jsonPath("$.kocs[0].dueAmount").value(800000))
                .andExpect(jsonPath("$.kocs[0].released").value(false));
        ArgumentCaptor<Actor> actor = ArgumentCaptor.forClass(Actor.class);
        verify(useCase).summary(eq(campaignId), actor.capture(), eq("token"));
        assertThat(actor.getValue().businessProfileId()).isEqualTo(BUSINESS_PROFILE_ID);
    }

    @Test
    void invoiceHappy() throws Exception {
        mvc.perform(post(base() + "/invoice").with(business()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));
        verify(useCase).createInvoice(eq(campaignId), any(), eq("token"));
    }

    @Test
    void payKocHappy() throws Exception {
        mvc.perform(post(base() + "/invitations/" + invitationId + "/payout").with(business()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(payoutId.toString()))
                .andExpect(jsonPath("$[0].status").value("PROCESSING"))
                .andExpect(jsonPath("$[1].status").value("PENDING"))
                .andExpect(jsonPath("$[0].toAccountNumber").doesNotExist());
        verify(useCase).payKoc(eq(campaignId), eq(invitationId), any(), eq("token"));
    }

    @Test
    void refundHappy() throws Exception {
        mvc.perform(post(base() + "/refund").with(business()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(payoutId.toString()))
                .andExpect(jsonPath("$[0].status").value("PENDING"))
                .andExpect(jsonPath("$[1].status").value("PROCESSING"));
    }

    @Test
    void bodyIsIgnored() throws Exception {
        mvc.perform(post(base() + "/invoice").with(business()).contentType("application/json").content("{\"amount\":1}"))
                .andExpect(status().isOk());
    }

    @Test
    void noTokenIs401() throws Exception {
        mvc.perform(get(base())).andExpect(status().isUnauthorized());
        mvc.perform(post(base() + "/invoice")).andExpect(status().isUnauthorized());
        mvc.perform(post(base() + "/invitations/" + invitationId + "/payout")).andExpect(status().isUnauthorized());
        mvc.perform(post(base() + "/refund")).andExpect(status().isUnauthorized());
        verifyNoInteractions(useCase);
    }

    @Test
    void nonBusinessIs403() throws Exception {
        mvc.perform(get(base()).with(admin())).andExpect(status().isForbidden());
        mvc.perform(post(base() + "/invoice").with(koc())).andExpect(status().isForbidden());
        mvc.perform(post(base() + "/invitations/" + invitationId + "/payout").with(admin()))
                .andExpect(status().isForbidden());
        mvc.perform(post(base() + "/refund").with(koc())).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_001"));
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @MethodSource("badPaths")
    void badUuidInPathIs400(HttpMethod method, String path) throws Exception {
        mvc.perform(request(method, path).with(business()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_002"));
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest(name = "{0} → {1}")
    @MethodSource("errors")
    void serviceErrorsMapToStatus(RuntimeException error, int status, String code) throws Exception {
        when(useCase.summary(any(), any(), any())).thenThrow(error);
        when(useCase.createInvoice(any(), any(), any())).thenThrow(error);
        when(useCase.payKoc(any(), any(), any(), any())).thenThrow(error);
        when(useCase.refund(any(), any(), any())).thenThrow(error);
        mvc.perform(get(base()).with(business())).andExpect(status().is(status))
                .andExpect(jsonPath("$.code").value(code));
        mvc.perform(post(base() + "/invoice").with(business())).andExpect(status().is(status));
        mvc.perform(post(base() + "/invitations/" + invitationId + "/payout").with(business()))
                .andExpect(status().is(status));
        mvc.perform(post(base() + "/refund").with(business())).andExpect(status().is(status));
    }

    static Stream<Arguments> badPaths() {
        UUID ok = UUID.randomUUID();
        return Stream.of(BAD_UUIDS).flatMap(bad -> Stream.of(
                Arguments.of(HttpMethod.GET, "/api/v1/campaigns/" + bad + "/settlement"),
                Arguments.of(HttpMethod.POST, "/api/v1/campaigns/" + bad + "/settlement/invoice"),
                Arguments.of(HttpMethod.POST, "/api/v1/campaigns/" + bad + "/settlement/refund"),
                Arguments.of(HttpMethod.POST, "/api/v1/campaigns/" + bad + "/settlement/invitations/" + ok + "/payout"),
                Arguments.of(HttpMethod.POST, "/api/v1/campaigns/" + ok + "/settlement/invitations/" + bad + "/payout")));
    }

    static Stream<Arguments> errors() {
        return Stream.of(
                Arguments.of(new IllegalArgumentException("KOC chưa xong task"), 400, "REQ_003"),
                Arguments.of(new OperationNotPermittedException("Không phải chủ campaign"), 403, "AUTH_001"),
                Arguments.of(new PaymentNotFoundException("Không có campaign"), 404, "PAY_001"),
                Arguments.of(new InvalidPaymentStateException("Đã chi rồi"), 409, "PAY_002"),
                Arguments.of(new PayosUnavailableException("PayOS timeout", null), 502, "PAY_003"),
                Arguments.of(new PayoutNotConfiguredException(), 503, "PAY_005"),
                Arguments.of(new UpstreamUnavailableException("campaign-service down", null), 503, "PAY_005"));
    }
}
