package com.influencer.payment.api.web;

import com.influencer.payment.core.application.port.in.PaymentUseCase;
import com.influencer.payment.core.domain.exception.OperationNotPermittedException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

/**
 * Số tiền Business đã nạp cho một campaign — campaign-service chặn GIẢM ngân sách khi đã nạp (chỉ được tăng).
 * Không JWT, chỉ {@code X-Internal-Secret} = PAYMENT_INTERNAL_SECRET (so sánh constant-time).
 */
@RestController
@RequestMapping("/api/v1/internal/campaigns")
public class InternalCampaignFundingController {

    private final byte[] internalSecret;
    private final PaymentUseCase useCase;

    public InternalCampaignFundingController(@Value("${app.internal.secret}") String internalSecret,
                                             PaymentUseCase useCase) {
        if (internalSecret == null || internalSecret.isEmpty()) {
            throw new IllegalStateException(
                    "app.internal.secret (PAYMENT_INTERNAL_SECRET) is required for internal endpoints");
        }
        this.internalSecret = internalSecret.getBytes(StandardCharsets.UTF_8);
        this.useCase = useCase;
    }

    /**
     * {@code paidAmount}: tổng invoice CAMPAIGN_INVOICE đã PAID (VND); {@code pendingAmount}: invoice PENDING có link còn
     * hạn. 0 khi chưa nạp / campaign không tồn tại.
     */
    public record CampaignFundingResponse(UUID campaignId, long paidAmount, long pendingAmount) {
    }

    @GetMapping("/{id}/funding")
    public CampaignFundingResponse funding(@PathVariable UUID id,
                                   @RequestHeader(name = "X-Internal-Secret", required = false) String secret) {
        if (secret == null || !MessageDigest.isEqual(internalSecret, secret.getBytes(StandardCharsets.UTF_8))) {
            throw new OperationNotPermittedException("Invalid internal secret");
        }
        var f = useCase.campaignFunding(id);
        return new CampaignFundingResponse(id, f.paidAmount(), f.pendingAmount());
    }
}
