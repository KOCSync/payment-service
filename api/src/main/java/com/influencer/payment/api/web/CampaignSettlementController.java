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
    public List<KocPayoutResponse> payKoc(@PathVariable UUID campaignId, @PathVariable UUID invitationId,
                                          @AuthenticationPrincipal Jwt jwt) {
        return useCase.payKoc(campaignId, invitationId, CurrentActor.from(jwt), jwt.getTokenValue()).stream()
                .map(KocPayoutResponse::of).toList();
    }

    /**
     * Chiến dịch kết thúc / huỷ: chuyển phần dư về tài khoản nhận hoàn tiền của doanh nghiệp, chia nhiều lệnh (mỗi
     * lệnh ≤ hạn mức một lệnh chi). Trả về các lệnh vừa tạo.
     */
    @PostMapping("/refund")
    @ResponseStatus(HttpStatus.CREATED)
    public List<KocPayoutResponse> refund(@PathVariable UUID campaignId, @AuthenticationPrincipal Jwt jwt) {
        return useCase.refund(campaignId, CurrentActor.from(jwt), jwt.getTokenValue()).stream()
                .map(KocPayoutResponse::of).toList();
    }

    /**
     * {@code amount}: số thực chuyển (KOC nhận sau phí / doanh nghiệp nhận lại); {@code platformFee}: phần nền tảng
     * giữ lại — kinh phí trừ {@code amount + platformFee}.
     */
    public record KocPayoutResponse(UUID id, long amount, long platformFee, String status, String errorMessage,
                                    Instant createdAt, Instant completedAt) {
        static KocPayoutResponse of(Payout p) {
            return p == null ? null : new KocPayoutResponse(p.getId(), p.getAmount(), p.getPlatformFee(),
                    p.getStatus().name(), p.getErrorMessage(), p.getCreatedAt(), p.getCompletedAt());
        }
    }

    /**
     * {@code amount}: số trừ vào kinh phí (theo task: offeredFee × Σ(% × điểm / 10)); {@code netAmount}: KOC thực
     * nhận sau phí nền tảng {@code platformFee}. {@code payouts}: lệnh gần nhất của từng phần (khoản vượt hạn mức một
     * lệnh chia nhiều phần); {@code dueAmount}: phần còn phải chi; {@code released}: đã quá hạn giữ tiền cho KOC.
     */
    public record KocLineResponse(UUID invitationId, UUID kocId, long offeredFee, long amount, long platformFee,
                                  long netAmount, int taskTotal, int taskDone, boolean hasPayoutAccount,
                                  KocPayoutResponse payout, boolean payable, String blockReason,
                                  boolean noPayout, List<KocPayoutResponse> payouts, long dueAmount,
                                  boolean released) {
        static KocLineResponse of(CampaignSettlementUseCase.KocLine l) {
            return new KocLineResponse(l.invitationId(), l.kocId(), l.offeredFee(), l.amount(), l.platformFee(),
                    l.netAmount(), l.taskTotal(), l.taskDone(), l.hasPayoutAccount(), KocPayoutResponse.of(l.payout()),
                    l.payable(), l.blockReason(), l.noPayout(),
                    l.payouts().stream().map(KocPayoutResponse::of).toList(), l.dueAmount(), l.released());
        }
    }

    @SuppressWarnings("java:S107")
    public record SummaryResponse(UUID campaignId, Long budget, long paidAmount, long reservedAmount,
                                  long paidOutAmount, long platformFeeAmount, int platformFeePercent,
                                  PaymentResponse openInvoice, List<KocLineResponse> kocs, KocPayoutResponse refund,
                                  long refundableAmount, boolean hasRefundAccount, String refundBlockReason,
                                  List<KocPayoutResponse> refunds, long refundedAmount, long refundingAmount,
                                  long topUpAmount, long kocDueAmount) {
        static SummaryResponse of(CampaignSettlementUseCase.Summary s) {
            return new SummaryResponse(s.campaignId(), s.budget(), s.paidAmount(), s.reservedAmount(),
                    s.paidOutAmount(), s.platformFeeAmount(), s.platformFeePercent(),
                    s.openInvoice() == null ? null : PaymentResponse.of(s.openInvoice()),
                    s.kocs().stream().map(KocLineResponse::of).toList(), KocPayoutResponse.of(s.refund()),
                    s.refundableAmount(), s.hasRefundAccount(), s.refundBlockReason(),
                    s.refunds().stream().map(KocPayoutResponse::of).toList(), s.refundedAmount(),
                    s.refundingAmount(), s.topUpAmount(), s.kocDueAmount());
        }
    }
}
