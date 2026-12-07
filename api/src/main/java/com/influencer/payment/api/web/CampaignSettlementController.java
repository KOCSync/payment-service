package com.influencer.payment.api.web;

import com.influencer.payment.api.security.CurrentActor;
import com.influencer.payment.api.web.dto.PaymentResponse;
import com.influencer.payment.core.application.port.in.CampaignSettlementUseCase;
import com.influencer.payment.core.domain.model.Payout;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Business thanh toán chiến dịch (invoice PayOS) và trả từng KOC. Không trả số tài khoản ngân hàng của KOC.
 */
@RestController
@RequestMapping("/api/v1/campaigns/{campaignId}/settlement")
@PreAuthorize("hasRole('BUSINESS')")
public class CampaignSettlementController {

    private final CampaignSettlementUseCase useCase;

    public CampaignSettlementController(CampaignSettlementUseCase useCase) {
        this.useCase = useCase;
    }

    @GetMapping
    public SummaryResponse summary(@PathVariable UUID campaignId, @AuthenticationPrincipal Jwt jwt) {
        return SummaryResponse.of(useCase.summary(campaignId, CurrentActor.from(jwt), jwt.getTokenValue()));
    }

    /** Tạo (hoặc dùng lại) link PayOS cho phần ngân sách chưa trả. */
    @PostMapping("/invoice")
    public PaymentResponse invoice(@PathVariable UUID campaignId, @AuthenticationPrincipal Jwt jwt) {
        return PaymentResponse.of(useCase.createInvoice(campaignId, CurrentActor.from(jwt), jwt.getTokenValue()));
    }

    @PostMapping("/invitations/{invitationId}/payout")
    @ResponseStatus(HttpStatus.CREATED)
    public KocPayoutResponse payKoc(@PathVariable UUID campaignId, @PathVariable UUID invitationId,
                                    @AuthenticationPrincipal Jwt jwt) {
        return KocPayoutResponse.of(useCase.payKoc(campaignId, invitationId, CurrentActor.from(jwt),
                jwt.getTokenValue()));
    }

    public record KocPayoutResponse(UUID id, long amount, String status, String errorMessage, Instant createdAt,
                                    Instant completedAt) {
        static KocPayoutResponse of(Payout p) {
            return p == null ? null : new KocPayoutResponse(p.getId(), p.getAmount(), p.getStatus().name(),
                    p.getErrorMessage(), p.getCreatedAt(), p.getCompletedAt());
        }
    }

    /** {@code amount}: số tiền sẽ chi cho KOC (theo task: offeredFee × Σ(% × điểm / 10)). */
    public record KocLineResponse(UUID invitationId, UUID kocId, long offeredFee, long amount, int taskTotal,
                                  int taskDone, boolean hasPayoutAccount, KocPayoutResponse payout, boolean payable,
                                  String blockReason) {
        static KocLineResponse of(CampaignSettlementUseCase.KocLine l) {
            return new KocLineResponse(l.invitationId(), l.kocId(), l.offeredFee(), l.amount(), l.taskTotal(),
                    l.taskDone(), l.hasPayoutAccount(), KocPayoutResponse.of(l.payout()), l.payable(), l.blockReason());
        }
    }

    public record SummaryResponse(UUID campaignId, Long budget, long paidAmount, long reservedAmount,
                                  long paidOutAmount, PaymentResponse openInvoice, List<KocLineResponse> kocs) {
        static SummaryResponse of(CampaignSettlementUseCase.Summary s) {
            return new SummaryResponse(s.campaignId(), s.budget(), s.paidAmount(), s.reservedAmount(),
                    s.paidOutAmount(), s.openInvoice() == null ? null : PaymentResponse.of(s.openInvoice()),
                    s.kocs().stream().map(KocLineResponse::of).toList());
        }
    }
}
