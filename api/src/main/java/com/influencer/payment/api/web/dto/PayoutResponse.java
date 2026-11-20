package com.influencer.payment.api.web.dto;

import com.influencer.payment.core.domain.model.Payout;
import com.influencer.payment.core.domain.model.PayoutStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Số tài khoản che bớt, chỉ hiện 4 số cuối. */
public record PayoutResponse(UUID id, String referenceId, long amount, String description, String toBin,
                             String toAccountNumberMasked, String toAccountName, List<String> category,
                             String sourceType, String sourceId, UUID recipientKocId, PayoutStatus status,
                             String payosPayoutId, String payosApprovalState, String payosTransactionState,
                             String bankReference, String errorCode, String errorMessage, int submitAttempts,
                             String requestedBy, Instant createdAt, Instant lastSyncedAt, Instant completedAt) {

    public static PayoutResponse of(Payout p) {
        return new PayoutResponse(p.getId(), p.getReferenceId(), p.getAmount(), p.getDescription(), p.getToBin(),
                mask(p.getToAccountNumber()), p.getToAccountName(), p.getCategory(), p.getSourceType(),
                p.getSourceId(), p.getRecipientKocId(), p.getStatus(), p.getPayosPayoutId(),
                p.getPayosApprovalState(), p.getPayosTransactionState(), p.getBankReference(), p.getErrorCode(),
                p.getErrorMessage(), p.getSubmitAttempts(), p.getRequestedBy(), p.getCreatedAt(),
                p.getLastSyncedAt(), p.getCompletedAt());
    }

    static String mask(String account) {
        if (account == null || account.length() <= 4) {
            return account;
        }
        return "*".repeat(account.length() - 4) + account.substring(account.length() - 4);
    }
}
