package com.influencer.payment.api.web;

import com.influencer.payment.api.web.dto.CreatePayoutRequest;
import com.influencer.payment.api.web.dto.PayoutResponse;
import com.influencer.payment.core.application.port.in.PayoutUseCase;
import com.influencer.payment.core.domain.exception.OperationNotPermittedException;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

/**
 * Service nội bộ yêu cầu chi (vd campaign / content khi KOC hoàn thành việc). Header {@code X-Payout-Secret}
 * = PAYOUT_INTERNAL_SECRET — RIÊNG, KHÔNG dùng chung internal secret của cả hệ thống (lộ secret chung
 * thì vẫn không rút được tiền). Trống = tắt API này (404).
 * {@code X-Caller} (vd campaign-service) ghi vào nhật ký.
 */
@RestController
@RequestMapping("/api/v1/internal/payouts")
public class InternalPayoutController {

    private static final int MIN_SECRET = 32;

    private final byte[] secret;
    private final PayoutUseCase useCase;

    public InternalPayoutController(@Value("${app.payout.internal-secret:}") String secret, PayoutUseCase useCase) {
        if (!secret.isEmpty() && secret.length() < MIN_SECRET) {
            throw new IllegalStateException("PAYOUT_INTERNAL_SECRET phải >= " + MIN_SECRET + " ký tự");
        }
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.useCase = useCase;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PayoutResponse create(@Valid @RequestBody CreatePayoutRequest request,
                                 @RequestHeader(name = "X-Payout-Secret", required = false) String header,
                                 @RequestHeader(name = "X-Caller", required = false) String caller) {
        check(header);
        if (request.sourceType() == null || request.sourceType().isBlank()) {
            throw new IllegalArgumentException("Service nội bộ phải gửi sourceType + sourceId (chống chi trùng)");
        }
        return PayoutResponse.of(useCase.create(request.toCommand(), "service:" + safeCaller(caller)));
    }

    @GetMapping("/{id}")
    public PayoutResponse get(@PathVariable UUID id,
                              @RequestHeader(name = "X-Payout-Secret", required = false) String header) {
        check(header);
        return PayoutResponse.of(useCase.get(id));
    }

    private void check(String header) {
        if (secret.length == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        if (header == null || !MessageDigest.isEqual(secret, header.getBytes(StandardCharsets.UTF_8))) {
            throw new OperationNotPermittedException("Invalid payout secret");
        }
    }

    private static String safeCaller(String caller) {
        return caller != null && caller.matches("^[a-z0-9-]{1,50}$") ? caller : "unknown";
    }
}
