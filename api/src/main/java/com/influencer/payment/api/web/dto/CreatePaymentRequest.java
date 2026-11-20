package com.influencer.payment.api.web.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * @param description nội dung chuyển khoản: PayOS giới hạn 25 ký tự, nên dùng không dấu
 */
public record CreatePaymentRequest(
        @NotNull @Min(value = 1000, message = "Tối thiểu 1.000 VND") @Max(10_000_000_000L) Long amount,
        @Size(max = 25, message = "Tối đa 25 ký tự (giới hạn của PayOS)")
        @Pattern(regexp = "^[A-Za-z0-9 ._-]*$", message = "Chỉ chữ không dấu, số, khoảng trắng và . _ -")
        String description,
        @Size(max = 32) @Pattern(regexp = "^[A-Z_]*$", message = "VD: CAMPAIGN") String referenceType,
        UUID referenceId,
        @Size(max = 500) @Pattern(regexp = "^(https?://.*)?$") String returnUrl,
        @Size(max = 500) @Pattern(regexp = "^(https?://.*)?$") String cancelUrl,
        @Size(max = 100) String buyerName) {
}
