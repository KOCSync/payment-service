package com.influencer.payment.api.web;

import com.influencer.payment.api.web.dto.CreatePayoutRequest;
import com.influencer.payment.api.web.dto.PayoutEventResponse;
import com.influencer.payment.api.web.dto.PayoutResponse;
import com.influencer.payment.core.application.port.in.PayoutUseCase;
import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;
import com.influencer.payment.core.domain.model.PayoutStatus;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Chi hộ qua PayOS — chỉ ADMIN. */
@RestController
@RequestMapping("/api/v1/payouts")
@PreAuthorize("hasRole('ADMIN')")
public class PayoutController {

    private final PayoutUseCase useCase;

    public PayoutController(PayoutUseCase useCase) {
        this.useCase = useCase;
    }

    /** Lỗi mạng tới PayOS không báo lỗi: trả 201 với status PENDING, job đối soát xử lý tiếp. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PayoutResponse create(@Valid @RequestBody CreatePayoutRequest request, @AuthenticationPrincipal Jwt jwt) {
        return PayoutResponse.of(useCase.create(request.toCommand(), "admin:" + jwt.getSubject()));
    }

    @GetMapping
    public List<PayoutResponse> list(@RequestParam(required = false) PayoutStatus status,
                                     @RequestParam(defaultValue = "50") int limit) {
        return useCase.list(status, limit).stream().map(PayoutResponse::of).toList();
    }

    /** Đặt trước /{id}. Trả nguyên data PayOS (số dư tài khoản nguồn chi). */
    @GetMapping("/balance")
    public Map<String, Object> balance() {
        return useCase.balance();
    }

    @GetMapping("/{id}")
    public PayoutResponse get(@PathVariable UUID id) {
        return PayoutResponse.of(useCase.get(id));
    }

    @GetMapping("/{id}/events")
    public List<PayoutEventResponse> events(@PathVariable UUID id) {
        return useCase.events(id).stream().map(PayoutEventResponse::of).toList();
    }

    /**
     * Không huỷ tay lệnh chi: lệnh đã gửi payOS thì payOS vẫn chuyển, huỷ phía mình chỉ làm lệch sổ; lệnh chưa gửi
     * được thì job đối soát tự gửi lại / tự đánh dấu FAILED. Luôn 409.
     */
    @PostMapping("/{id}/cancel")
    public PayoutResponse cancel(@PathVariable("id") UUID ignored) {
        throw new InvalidPaymentStateException("Lệnh đã gửi payOS, không huỷ được");
    }

    @PostMapping("/{id}/sync")
    public PayoutResponse sync(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return PayoutResponse.of(useCase.sync(id, "admin:" + jwt.getSubject()));
    }
}
