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

    Payout get(UUID id);

    List<Payout> list(PayoutStatus status, int limit);

    List<PayoutEvent> events(UUID id);

    /** Đọc trạng thái mới nhất từ PayOS (PENDING: tra theo referenceId rồi gửi lại nếu PayOS chưa có). */
    Payout sync(UUID id, String actor);

    /** Job định kỳ: đối soát lệnh chi PENDING / PROCESSING. Trả số lệnh đã xử lý. */
    int reconcileDue();

    Map<String, Object> balance();
}
