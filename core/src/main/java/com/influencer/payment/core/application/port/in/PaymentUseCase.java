package com.influencer.payment.core.application.port.in;

import com.influencer.payment.core.domain.model.Payment;
import com.influencer.payment.core.domain.model.PaymentEventType;
import com.influencer.payment.core.domain.model.PaymentTransaction;

import java.util.List;
import java.util.UUID;

public interface PaymentUseCase {

    /** Tạo payment PENDING + link PayOS (checkoutUrl, qrCode). */
    Payment create(CreatePaymentCommand command, Actor actor);

    /** Chủ payment hoặc admin. */
    Payment get(UUID paymentId, Actor actor);

    /** Payment do chính actor tạo, mới nhất trước. */
    List<Payment> listMine(Actor actor);

    /** Nhật ký giao dịch của 1 payment (chủ payment hoặc admin). */
    List<PaymentTransaction> transactions(UUID paymentId, Actor actor);

    /** Huỷ link PayOS (chỉ khi PENDING). */
    Payment cancel(UUID paymentId, String reason, Actor actor);

    /** Đọc trạng thái từ PayOS và cập nhật (dùng khi lỡ webhook). */
    Payment sync(UUID paymentId, Actor actor);

    /** Xử lý webhook PayOS. Sai chữ ký → InvalidSignatureException; còn lại luôn ghi nhật ký. */
    PaymentEventType handleWebhook(PayosWebhook webhook);

    /** API nội bộ (service khác): đọc payment không kiểm tra chủ sở hữu. */
    Payment getInternal(UUID paymentId);

    /**
     * API nội bộ: tiền Business đã nạp / đang nạp cho một campaign (invoice CAMPAIGN_INVOICE). campaign-service chặn
     * giảm ngân sách khi {@code paidAmount + pendingAmount > 0}.
     */
    CampaignFunding campaignFunding(UUID campaignId);

    /**
     * @param paidAmount    tổng invoice PAID
     * @param pendingAmount tổng invoice PENDING có link còn hạn (Business có thể trả bất cứ lúc nào)
     */
    record CampaignFunding(long paidAmount, long pendingAmount) {
    }
}
