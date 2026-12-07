package com.influencer.payment.core.application.port.in;

import com.influencer.payment.core.domain.model.Payment;
import com.influencer.payment.core.domain.model.Payout;

import java.util.List;
import java.util.UUID;

/**
 * Business trả tiền một campaign (invoice PayOS vào tài khoản chung của platform), rồi chi cho từng KOC khi KOC đó
 * xong hết task của mình trong campaign: đủ thù lao trên lời mời (giá cố định), hoặc theo tỷ lệ % và điểm từng task.
 * {@code bearerToken} là JWT của business, chuyển tiếp sang campaign-service để kiểm quyền.
 */
public interface CampaignSettlementUseCase {

    /** referenceType của payment invoice — POST /payments chung không được dùng loại này. */
    String INVOICE_REFERENCE = "CAMPAIGN_INVOICE";
    /** sourceType của lệnh chi cho KOC; sourceId = invitationId (mỗi lời mời chi một lần). */
    String PAYOUT_SOURCE = "CAMPAIGN_INVITATION";

    Summary summary(UUID campaignId, Actor actor, String bearerToken);

    /** Tạo (hoặc dùng lại link còn hạn) invoice cho phần ngân sách chưa trả. */
    Payment createInvoice(UUID campaignId, Actor actor, String bearerToken);

    Payout payKoc(UUID campaignId, UUID invitationId, Actor actor, String bearerToken);

    /**
     * @param paidAmount     tổng các invoice đã PAID
     * @param reservedAmount tổng lệnh chi chưa thất bại / huỷ (đang chuyển + đã chi)
     * @param openInvoice    invoice PENDING còn hạn, null nếu không có
     */
    record Summary(UUID campaignId, Long budget, long paidAmount, long reservedAmount, long paidOutAmount,
                   Payment openInvoice, List<KocLine> kocs) {
    }

    /**
     * @param amount      số tiền sẽ chi: = offeredFee (giá cố định) hoặc offeredFee × Σ(% × điểm / 10) (theo task)
     * @param blockReason null khi bấm thanh toán được
     * @param payout      lệnh chi gần nhất của lời mời (null nếu chưa có)
     */
    record KocLine(UUID invitationId, UUID kocId, long offeredFee, long amount, int taskTotal, int taskDone,
                   boolean hasPayoutAccount, Payout payout, boolean payable, String blockReason) {
    }
}
