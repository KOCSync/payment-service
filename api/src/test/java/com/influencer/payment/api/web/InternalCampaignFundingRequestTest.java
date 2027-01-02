package com.influencer.payment.api.web;

import com.influencer.payment.api.security.SecurityConfig;
import com.influencer.payment.core.application.port.in.PaymentUseCase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.UUID;

import static com.influencer.payment.api.web.WebTestSupport.INTERNAL_SECRET;
import static com.influencer.payment.api.web.WebTestSupport.PAYOUT_SECRET;
import static com.influencer.payment.api.web.WebTestSupport.admin;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** GET /api/v1/internal/campaigns/{id}/funding (X-Internal-Secret). */
@WebMvcTest(controllers = InternalCampaignFundingController.class)
@Import(SecurityConfig.class)
class InternalCampaignFundingRequestTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private PaymentUseCase payments;

    private final UUID id = UUID.randomUUID();

    private String url(Object campaignId) {
        return "/api/v1/internal/campaigns/" + campaignId + "/funding";
    }

    @BeforeEach
    void stub() {
        reset(payments);
        when(payments.campaignFunding(any())).thenReturn(new PaymentUseCase.CampaignFunding(300_000_000L, 5_000L));
    }

    @Test
    void happy() throws Exception {
        mvc.perform(get(url(id)).header("X-Internal-Secret", INTERNAL_SECRET))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.campaignId").value(id.toString()))
                .andExpect(jsonPath("$.paidAmount").value(300_000_000L))
                .andExpect(jsonPath("$.pendingAmount").value(5_000));
        verify(payments).campaignFunding(id);
    }

    @Test
    void notFundedIsZero() throws Exception {
        when(payments.campaignFunding(any())).thenReturn(new PaymentUseCase.CampaignFunding(0, 0));
        mvc.perform(get(url(id)).header("X-Internal-Secret", INTERNAL_SECRET))
                .andExpect(status().isOk()).andExpect(jsonPath("$.paidAmount").value(0))
                .andExpect(jsonPath("$.pendingAmount").value(0));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"wrong", "TEST-INTERNAL-SECRET", " test-internal-secret", "test-internal-secret ",
            "test-internal-secre", PAYOUT_SECRET})
    void wrongSecretIs403(String secret) throws Exception {
        MockHttpServletRequestBuilder request = get(url(id));
        if (secret != null) {
            request.header("X-Internal-Secret", secret);
        }
        mvc.perform(request).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_001"));
        verifyNoInteractions(payments);
    }

    @Test
    void jwtAloneIsNotEnough() throws Exception {
        mvc.perform(get(url(id)).with(admin())).andExpect(status().isForbidden());
        verifyNoInteractions(payments);
    }

    @ParameterizedTest
    @MethodSource("com.influencer.payment.api.web.InternalPaymentAndStatsRequestTest#badUuids")
    void badUuid(String bad) throws Exception {
        mvc.perform(get(url(bad)).header("X-Internal-Secret", INTERNAL_SECRET))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_002"));
    }

    @Test
    void emptySecretConfigFailsStartup() {
        assertThatThrownBy(() -> new InternalCampaignFundingController("", mock(PaymentUseCase.class)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new InternalCampaignFundingController(null, mock(PaymentUseCase.class)))
                .isInstanceOf(IllegalStateException.class);
    }
}
