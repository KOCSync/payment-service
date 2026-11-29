package com.influencer.payment.api.web;

import com.influencer.payment.api.security.CurrentActor;
import com.influencer.payment.api.web.dto.CreatePaymentRequest;
import com.influencer.payment.api.web.dto.PaymentResponse;
import com.influencer.payment.api.web.dto.PaymentTransactionResponse;
import com.influencer.payment.core.application.port.in.CreatePaymentCommand;
import com.influencer.payment.core.application.port.in.PaymentUseCase;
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
import java.util.UUID;

/**
 * API công khai (JWT). Doanh nghiệp tạo link → mở checkoutUrl → PayOS gọi webhook → PAID.
 * Chủ payment hoặc admin mới xem / huỷ / đồng bộ được.
 */
@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {

    private final PaymentUseCase useCase;

    public PaymentController(PaymentUseCase useCase) {
        this.useCase = useCase;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('BUSINESS', 'ADMIN')")
    public PaymentResponse create(@Valid @RequestBody CreatePaymentRequest request,
                                  @AuthenticationPrincipal Jwt jwt) {
        if (com.influencer.payment.core.application.port.in.CampaignSettlementUseCase.INVOICE_REFERENCE
                .equalsIgnoreCase(request.referenceType() == null ? "" : request.referenceType().strip())) {
            // Invoice campaign chỉ tạo qua /campaigns/{id}/settlement/invoice (số tiền = ngân sách còn thiếu).
            throw new IllegalArgumentException("referenceType CAMPAIGN_INVOICE dành riêng cho hoá đơn chiến dịch");
        }
        CreatePaymentCommand command = new CreatePaymentCommand(request.amount(), request.description(),
                blankToNull(request.referenceType()), request.referenceId(), blankToNull(request.returnUrl()),
                blankToNull(request.cancelUrl()), request.buyerName());
        return PaymentResponse.of(useCase.create(command, CurrentActor.from(jwt)));
    }

    @GetMapping("/mine")
    public List<PaymentResponse> mine(@AuthenticationPrincipal Jwt jwt) {
        return useCase.listMine(CurrentActor.from(jwt)).stream().map(PaymentResponse::of).toList();
    }

    @GetMapping("/{id}")
    public PaymentResponse get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return PaymentResponse.of(useCase.get(id, CurrentActor.from(jwt)));
    }

    @GetMapping("/{id}/transactions")
    public List<PaymentTransactionResponse> transactions(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return useCase.transactions(id, CurrentActor.from(jwt)).stream().map(PaymentTransactionResponse::of).toList();
    }

    @PostMapping("/{id}/cancel")
    public PaymentResponse cancel(@PathVariable UUID id, @RequestParam(required = false) String reason,
                                  @AuthenticationPrincipal Jwt jwt) {
        return PaymentResponse.of(useCase.cancel(id, reason, CurrentActor.from(jwt)));
    }

    /** Đọc lại trạng thái từ PayOS — dùng khi trang returnUrl mở mà webhook chưa tới. */
    @PostMapping("/{id}/sync")
    public PaymentResponse sync(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return PaymentResponse.of(useCase.sync(id, CurrentActor.from(jwt)));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
