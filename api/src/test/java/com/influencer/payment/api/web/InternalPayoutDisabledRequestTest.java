package com.influencer.payment.api.web;

import com.influencer.payment.api.security.SecurityConfig;
import com.influencer.payment.core.application.port.in.PayoutUseCase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static com.influencer.payment.api.web.PayoutControllerRequestTest.VALID;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** PAYOUT_INTERNAL_SECRET trống = tắt API chi nội bộ → 404 với mọi header. */
@WebMvcTest(controllers = InternalPayoutController.class, properties = "app.payout.internal-secret=")
@Import(SecurityConfig.class)
class InternalPayoutDisabledRequestTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private PayoutUseCase useCase;

    @Test
    void createIs404EvenWithEmptySecretHeader() throws Exception {
        mvc.perform(post("/api/v1/internal/payouts").contentType(MediaType.APPLICATION_JSON).content(VALID)
                        .header("X-Payout-Secret", ""))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/internal/payouts").contentType(MediaType.APPLICATION_JSON).content(VALID))
                .andExpect(status().isNotFound());
        verifyNoInteractions(useCase);
    }

    @Test
    void getIs404() throws Exception {
        mvc.perform(get("/api/v1/internal/payouts/" + UUID.randomUUID()).header("X-Payout-Secret", "anything"))
                .andExpect(status().isNotFound());
        verifyNoInteractions(useCase);
    }
}
