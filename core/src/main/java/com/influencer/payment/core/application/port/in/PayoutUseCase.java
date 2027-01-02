package com.influencer.payment.core.application.port.in;

import com.influencer.payment.core.domain.model.Payout;
import com.influencer.payment.core.domain.model.PayoutEvent;
import com.influencer.payment.core.domain.model.PayoutStatus;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Chi hộ qua PayOS. Chỉ admin (JWT) hoặc service nội bộ có PAYOUT_INTERNAL_SECRET. */
public interface PayoutUseCase {

    /** Lưu rồi gửi PayOS ngay. Lỗi mạng không ném ra: lệnh chi ở PENDING, job đối soát xử lý tiếp. */
    Payout create(CreatePayoutCommand command, String requestedBy);

    /**
     * Như {@link #create(CreatePayoutCommand, String)}, {@code guardInTx} chạy trong cùng transaction ngay trước khi
     * lưu lệnh chi (vd khoá invoice rồi kiểm số tiền còn chi được); ném lỗi → không tạo lệnh chi.
     */
    Payout create(CreatePayoutCommand command, String requestedBy, Runnable guardInTx);

    /**
     * Mọi lệnh chi theo nguồn, mới nhất trước — gồm cả các phần của lệnh chia nhiều phần (sourceId =
     * {@code id + ":" + n}, vd. chi KOC vượt hạn mức một lệnh).
     */
    List<Payout> allBySource(String sourceType, java.util.Collection<String> sourceIds);

    /**
     * Mọi lệnh chi của một "họ" nguồn, mới nhất trước: sourceId = {@code baseId} hoặc {@code baseId + ":" + phần}
     * (vd. hoàn tiền chia nhiều lệnh, mỗi phần một sourceId để chống chi trùng theo từng phần).
     */
    List<Payout> allBySourceFamily(String sourceType, String baseId);

    Payout get(UUID id);

    List<Payout> list(PayoutStatus status, int limit);

    /**
     * Analytics: lệnh chi SUCCEEDED theo nguồn (vd CAMPAIGN_TASK + taskId), gồm cả các phần {@code id:n}. Tối đa 5000
     * sourceId.
     */
    List<Payout> succeededBySource(String sourceType, java.util.Collection<String> sourceIds);

    /** Analytics: mọi lệnh chi của KOC (analytics tự gom tổng / theo tháng). */
    List<Payout> byRecipientKoc(UUID kocId);

    List<PayoutEvent> events(UUID id);

    /** Đọc trạng thái mới nhất từ PayOS (PENDING: tra theo referenceId rồi gửi lại nếu PayOS chưa có). */
    Payout sync(UUID id, String actor);

    /** Job định kỳ: đối soát lệnh chi PENDING / PROCESSING. Trả số lệnh đã xử lý. */
    int reconcileDue();

    Map<String, Object> balance();
}
