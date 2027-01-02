package com.influencer.payment.core.application.port.out;

import com.influencer.payment.core.domain.model.Payout;
import com.influencer.payment.core.domain.model.PayoutStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PayoutRepositoryPort {

    Payout save(Payout payout);

    Optional<Payout> findById(UUID id);

    /** Khoá dòng tới hết transaction (job đối soát và API không ghi đè nhau). */
    Optional<Payout> findByIdForUpdate(UUID id);

    /** Lệnh chi chưa thất bại / huỷ cho cùng đối tượng nghiệp vụ (chống chi trùng). */
    boolean existsActiveBySource(String sourceType, String sourceId);

    /** PENDING có lần gửi cuối trước {@code attemptBefore}, hoặc PROCESSING đối soát lần cuối trước {@code syncBefore}. */
    List<Payout> findDueForReconcile(Instant attemptBefore, Instant syncBefore, int limit);

    /** Mới nhất trước; {@code status} null = tất cả. */
    List<Payout> findRecent(PayoutStatus status, int limit);

    /**
     * Thống kê (analytics): lệnh chi theo nguồn, chỉ trạng thái {@code status}. Gồm cả các phần của lệnh chia nhiều
     * phần (sourceId = {@code id + ":" + n}).
     */
    List<Payout> findBySource(String sourceType, java.util.Collection<String> sourceIds, PayoutStatus status);

    /** Mọi lệnh chi theo nguồn (gồm các phần {@code id + ":" + n}), mọi trạng thái, mới nhất trước. */
    List<Payout> findAllBySource(String sourceType, java.util.Collection<String> sourceIds);

    /** Mọi lệnh chi có sourceId = {@code baseId} hoặc bắt đầu bằng {@code baseId + ":"}, mọi trạng thái, mới nhất trước. */
    List<Payout> findAllBySourceFamily(String sourceType, String baseId);

    /** Thống kê (analytics): mọi lệnh chi của một KOC. */
    List<Payout> findByRecipientKoc(UUID kocId);
}
