package com.influencer.payment.api.web.dto;

import com.influencer.payment.core.application.port.in.CreatePayoutCommand;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

/**
 * Yêu cầu chi hộ. {@code sourceType + sourceId} (vd CAMPAIGN_TASK + taskId) chặn chi 2 lần cho cùng 1 việc.
 * Hạn mức thật do PAYOUT_MIN_AMOUNT / PAYOUT_MAX_AMOUNT quyết định ở service.
 */
public record CreatePayoutRequest(
        @Min(1000) @Max(10_000_000_000L) long amount,
        @NotBlank @Size(max = 25) @Pattern(regexp = "^[A-Za-z0-9 ._-]*$", message = "chỉ chữ không dấu, số, . _ -")
        String description,
        @NotBlank @Pattern(regexp = "^\\d{6}$", message = "mã BIN ngân hàng 6 số (vd 970415)") String toBin,
        @NotBlank @Pattern(regexp = "^[0-9A-Za-z]{4,30}$") String toAccountNumber,
        @Size(max = 5) List<@Pattern(regexp = "^[a-z0-9_]{1,50}$") String> category,
        @Size(max = 50) @Pattern(regexp = "^[A-Z0-9_]*$") String sourceType,
        @Size(max = 100) String sourceId,
        UUID recipientKocId) {

    public CreatePayoutCommand toCommand() {
        return new CreatePayoutCommand(amount, description, toBin, toAccountNumber, category,
                blankToNull(sourceType), blankToNull(sourceId), recipientKocId);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
