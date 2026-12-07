package com.influencer.payment.infra.persistence.entity;

import com.influencer.payment.core.domain.model.Payout;
import com.influencer.payment.core.domain.model.PayoutStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/** Bảng {@code payouts} — lệnh chi hộ PayOS. category lưu cách nhau bởi dấu phẩy. */
@Entity
@Table(name = "payouts")
public class PayoutJpaEntity {

    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "reference_id", length = 64)
    private String referenceId;

    @Column(name = "amount")
    private Long amount;

    /** Phí nền tảng giữ lại; tiền trừ vào nguồn = amount + platform_fee. */
    @Column(name = "platform_fee")
    private Long platformFee;

    @Column(name = "description", length = 64)
    private String description;

    @Column(name = "to_bin", length = 16)
    private String toBin;

    @Column(name = "to_account_number", length = 64)
    private String toAccountNumber;

    @Column(name = "to_account_name")
    private String toAccountName;

    @Column(name = "category", length = 500)
    private String category;

    @Column(name = "source_type", length = 64)
    private String sourceType;

    @Column(name = "source_id", length = 128)
    private String sourceId;

    @Column(name = "recipient_koc_id")
    private UUID recipientKocId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 32)
    private PayoutStatus status;

    @Column(name = "payos_payout_id", length = 128)
    private String payosPayoutId;

    @Column(name = "payos_approval_state", length = 32)
    private String payosApprovalState;

    @Column(name = "payos_transaction_state", length = 32)
    private String payosTransactionState;

    @Column(name = "bank_reference", length = 128)
    private String bankReference;

    @Column(name = "error_code", length = 64)
    private String errorCode;

    @Column(name = "error_message", length = 500)
    private String errorMessage;

    @Column(name = "submit_attempts")
    private Integer submitAttempts;

    @Column(name = "last_attempt_at")
    private Instant lastAttemptAt;

    @Column(name = "last_synced_at")
    private Instant lastSyncedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "created_by")
    private String createdBy;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Column(name = "updated_by")
    private String updatedBy;

    protected PayoutJpaEntity() {
    }

    public static PayoutJpaEntity from(Payout p, String actor) {
        PayoutJpaEntity e = new PayoutJpaEntity();
        e.id = p.getId();
        e.referenceId = p.getReferenceId();
        e.amount = p.getAmount();
        e.platformFee = p.getPlatformFee();
        e.description = p.getDescription();
        e.toBin = p.getToBin();
        e.toAccountNumber = p.getToAccountNumber();
        e.toAccountName = cut(p.getToAccountName(), 255);
        e.category = p.getCategory().isEmpty() ? null : String.join(",", p.getCategory());
        e.sourceType = p.getSourceType();
        e.sourceId = p.getSourceId();
        e.recipientKocId = p.getRecipientKocId();
        e.status = p.getStatus();
        e.payosPayoutId = p.getPayosPayoutId();
        e.payosApprovalState = p.getPayosApprovalState();
        e.payosTransactionState = p.getPayosTransactionState();
        e.bankReference = cut(p.getBankReference(), 128);
        e.errorCode = cut(p.getErrorCode(), 64);
        e.errorMessage = cut(p.getErrorMessage(), 500);
        e.submitAttempts = p.getSubmitAttempts();
        e.lastAttemptAt = p.getLastAttemptAt();
        e.lastSyncedAt = p.getLastSyncedAt();
        e.completedAt = p.getCompletedAt();
        e.createdAt = p.getCreatedAt();
        e.createdBy = p.getRequestedBy();
        e.updatedAt = p.getUpdatedAt();
        e.updatedBy = actor;
        return e;
    }

    public Payout toDomain() {
        List<String> cat = category == null || category.isBlank() ? List.of() : Arrays.asList(category.split(","));
        return Payout.restore(id, referenceId, amount == null ? 0 : amount, description, toBin, toAccountNumber, cat,
                sourceType, sourceId, recipientKocId, createdBy, createdAt, status, payosPayoutId, payosApprovalState,
                payosTransactionState, toAccountName, bankReference, errorCode, errorMessage,
                submitAttempts == null ? 0 : submitAttempts, lastAttemptAt, lastSyncedAt, completedAt, updatedAt)
                .withPlatformFee(platformFee == null ? 0 : platformFee);
    }

    private static String cut(String v, int max) {
        return v == null || v.length() <= max ? v : v.substring(0, max);
    }
}
