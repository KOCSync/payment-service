package com.influencer.payment.api.web;

import com.influencer.payment.api.security.CurrentActor;
import com.influencer.payment.core.application.port.in.ManageBusinessPayoutAccountUseCase;
import com.influencer.payment.core.domain.model.BusinessPayoutAccount;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Doanh nghiệp khai tài khoản ngân hàng nhận lại tiền dư khi chiến dịch kết thúc (giống tài khoản nhận tiền KOC). */
@RestController
@RequestMapping("/api/v1/business-payout-accounts")
@PreAuthorize("hasRole('BUSINESS')")
public class BusinessPayoutAccountController {

    private final ManageBusinessPayoutAccountUseCase useCase;

    public BusinessPayoutAccountController(ManageBusinessPayoutAccountUseCase useCase) {
        this.useCase = useCase;
    }

    @GetMapping("/mine")
    public Response getMine(@AuthenticationPrincipal Jwt jwt) {
        return useCase.findMine(CurrentActor.from(jwt)).map(Response::of).orElse(Response.EMPTY);
    }

    @PutMapping("/mine")
    public Response upsertMine(@Valid @RequestBody Request request, @AuthenticationPrincipal Jwt jwt) {
        return Response.of(useCase.upsertMine(CurrentActor.from(jwt), request.bankBin(), request.accountNumber(),
                request.accountHolderName()));
    }

    public record Request(@NotBlank @Size(max = 6) String bankBin,
                          @NotBlank @Size(max = 40) String accountNumber,
                          @NotBlank @Size(max = 100) String accountHolderName) {
    }

    /** Cùng dạng với koc-service PayoutAccountController; configured=false khi chưa khai. */
    public record Response(boolean configured, String bankBin, String accountNumber, String accountHolderName) {
        static final Response EMPTY = new Response(false, null, null, null);

        static Response of(BusinessPayoutAccount a) {
            return new Response(true, a.getBankBin(), a.getAccountNumber(), a.getAccountHolderName());
        }
    }
}
