package com.influencer.payment.api.web;

import com.influencer.payment.core.application.port.in.PayoutUseCase;
import com.influencer.payment.core.domain.exception.OperationNotPermittedException;
import com.influencer.payment.core.domain.model.Payout;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Số liệu chỉ đọc cho analytics-service. {@code X-Internal-Secret} = PAYMENT_INTERNAL_SECRET.
 * Trả từng lệnh chi (không có thông tin tài khoản ngân hàng); analytics tự gom tổng / theo tháng.
 */
@RestController
@RequestMapping("/api/v1/internal/stats/payouts")
public class InternalStatsController {

    private final byte[] internalSecret;
    private final PayoutUseCase payouts;

    public InternalStatsController(@Value("${app.internal.secret}") String internalSecret, PayoutUseCase payouts) {
        if (internalSecret == null || internalSecret.isEmpty()) {
            throw new IllegalStateException(
                    "app.internal.secret (PAYMENT_INTERNAL_SECRET) is required for internal endpoints");
        }
        this.internalSecret = internalSecret.getBytes(StandardCharsets.UTF_8);
        this.payouts = payouts;
    }

    public record BySourceRequest(@NotBlank @Size(max = 64) String sourceType,
                                  @NotNull @Size(max = 5000) List<@NotBlank @Size(max = 128) String> sourceIds) {
    }

    /** Một lệnh chi, chỉ trường cần cho thống kê. */
    /** {@code amount}: thực chuyển; {@code platformFee}: phí nền tảng giữ lại (chi phí chiến dịch = tổng hai số). */
    public record PayoutStat(UUID id, String sourceType, String sourceId, UUID recipientKocId, long amount,
                             long platformFee, String status, Instant createdAt, Instant completedAt) {
        static PayoutStat of(Payout p) {
            return new PayoutStat(p.getId(), p.getSourceType(), p.getSourceId(), p.getRecipientKocId(),
                    p.getAmount(), p.getPlatformFee(), p.getStatus().name(), p.getCreatedAt(), p.getCompletedAt());
        }

        /** {@code id:n} (phần n của lệnh chia nhiều phần) với id nằm trong {@code asked} → {@code id}. */
        PayoutStat withBaseSource(java.util.Set<String> asked) {
            int colon = sourceId == null ? -1 : sourceId.indexOf(':');
            if (colon < 0 || asked.contains(sourceId) || !asked.contains(sourceId.substring(0, colon))) {
                return this;
            }
            return new PayoutStat(id, sourceType, sourceId.substring(0, colon), recipientKocId, amount, platformFee,
                    status, createdAt, completedAt);
        }
    }

    /** Lệnh chi SUCCEEDED theo nguồn — analytics tính thực chi của campaign (CAMPAIGN_TASK + taskId). */
    @PostMapping("/by-source")
    public List<PayoutStat> bySource(@Valid @RequestBody BySourceRequest request,
                                     @RequestHeader(name = "X-Internal-Secret", required = false) String secret) {
        check(secret);
        // Lệnh chia nhiều phần (sourceId = id:n): trả về sourceId gốc để bên gọi gom theo đúng id đã hỏi.
        java.util.Set<String> asked = java.util.Set.copyOf(request.sourceIds());
        return payouts.succeededBySource(request.sourceType(), request.sourceIds()).stream()
                .map(PayoutStat::of).map(s -> s.withBaseSource(asked)).toList();
    }

    /** Mọi lệnh chi của KOC — analytics tính đã nhận / đang chờ / theo tháng. */
    @GetMapping("/koc/{kocId}")
    public List<PayoutStat> byKoc(@PathVariable UUID kocId,
                                  @RequestHeader(name = "X-Internal-Secret", required = false) String secret) {
        check(secret);
        return payouts.byRecipientKoc(kocId).stream().map(PayoutStat::of).toList();
    }

    private void check(String secret) {
        if (secret == null || !MessageDigest.isEqual(internalSecret, secret.getBytes(StandardCharsets.UTF_8))) {
            throw new OperationNotPermittedException("Invalid internal secret");
        }
    }
}
