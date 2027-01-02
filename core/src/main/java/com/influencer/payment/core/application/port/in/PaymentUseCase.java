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
     * API nội bộ: tổng số tiền Business đã nạp thành công (invoice CAMPAIGN_INVOICE ở trạng thái PAID) cho một campaign.
     * campaign-service dùng để chặn giảm ngân sách khi đã nạp tiền. Chưa nạp → 0.
     */
    long paidCampaignFunding(UUID campaignId);
}
