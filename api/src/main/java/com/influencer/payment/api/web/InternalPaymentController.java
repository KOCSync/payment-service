package com.influencer.payment.api.web;

import com.influencer.payment.api.web.dto.PaymentResponse;
import com.influencer.payment.core.application.port.in.PaymentUseCase;
import com.influencer.payment.core.domain.exception.OperationNotPermittedException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

/**
 * API nội bộ cho service khác (vd campaign-service kiểm tra đã thanh toán chưa).
 * Không JWT, chỉ {@code X-Internal-Secret} = PAYMENT_INTERNAL_SECRET (so sánh constant-time).
 */
@RestController
@RequestMapping("/api/v1/internal/payments")
public class InternalPaymentController {

    private final byte[] internalSecret;
    private final PaymentUseCase useCase;

    public InternalPaymentController(@Value("${app.internal.secret}") String internalSecret,
                                     PaymentUseCase useCase) {
        if (internalSecret == null || internalSecret.isEmpty()) {
            throw new IllegalStateException(
                    "app.internal.secret (PAYMENT_INTERNAL_SECRET) is required for internal endpoints");
        }
        this.internalSecret = internalSecret.getBytes(StandardCharsets.UTF_8);
        this.useCase = useCase;
    }

    @GetMapping("/{id}")
    public PaymentResponse get(@PathVariable UUID id,
                               @RequestHeader(name = "X-Internal-Secret", required = false) String secret) {
        if (secret == null || !MessageDigest.isEqual(internalSecret, secret.getBytes(StandardCharsets.UTF_8))) {
            throw new OperationNotPermittedException("Invalid internal secret");
        }
        return PaymentResponse.of(useCase.getInternal(id));
    }
}
