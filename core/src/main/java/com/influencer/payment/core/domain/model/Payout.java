package com.influencer.payment.core.domain.model;

import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Lệnh chi hộ qua PayOS (chuyển tiền từ tài khoản nguồn chi của nền tảng tới tài khoản ngân hàng, vd trả KOC).
 * <p>
 * {@code idempotencyKey} = id lệnh chi (cố định) → gửi lại bao nhiêu lần PayOS cũng chỉ tạo 1 lệnh chi.
 * {@code referenceId} gửi PayOS = id dạng 32 hex, dùng để tra lại khi không biết PayOS đã nhận chưa.
 */
public class Payout {

    private final UUID id;
    private final String referenceId;
    private final long amount;
    private final String description;
    private final String toBin;
    private final String toAccountNumber;
    private final List<String> category;
    /** Đối tượng nghiệp vụ được chi (vd CAMPAIGN_TASK + id) — chống chi trùng cho cùng 1 việc. */
    private final String sourceType;
    private final String sourceId;
    private final UUID recipientKocId;
    /**
     * Phí nền tảng giữ lại (không chuyển cho người nhận). Tiền trừ vào nguồn (vd kinh phí chiến dịch) =
     * {@code amount + platformFee}; {@code amount} là số thực chuyển.
     */
    private long platformFee;
    private final String requestedBy;
    private final Instant createdAt;

    private PayoutStatus status;
    private String payosPayoutId;
    private String payosApprovalState;
    private String payosTransactionState;
    private String toAccountName;
    private String bankReference;
    private String errorCode;
    private String errorMessage;
    private int submitAttempts;
    private Instant lastAttemptAt;
    private Instant lastSyncedAt;
    private Instant completedAt;
    private Instant updatedAt;

    @SuppressWarnings("java:S107")
    private Payout(UUID id, String referenceId, long amount, String description, String toBin,
                   String toAccountNumber, List<String> category, String sourceType, String sourceId,
                   UUID recipientKocId, String requestedBy, Instant createdAt) {
        this.id = Objects.requireNonNull(id);
        this.referenceId = Objects.requireNonNull(referenceId);
        this.amount = amount;
        this.description = description;
        this.toBin = toBin;
        this.toAccountNumber = toAccountNumber;
        this.category = category == null ? List.of() : List.copyOf(category);
        this.sourceType = sourceType;
        this.sourceId = sourceId;
        this.recipientKocId = recipientKocId;
        this.requestedBy = requestedBy;
        this.createdAt = createdAt;
    }

    @SuppressWarnings("java:S107")
    public static Payout newPending(long amount, String description, String toBin, String toAccountNumber,
                                    List<String> category, String sourceType, String sourceId,
                                    UUID recipientKocId, String requestedBy, Instant now) {
        return newPending(amount, 0, description, toBin, toAccountNumber, category, sourceType, sourceId,
                recipientKocId, requestedBy, now);
    }

    @SuppressWarnings("java:S107")
    public static Payout newPending(long amount, long platformFee, String description, String toBin,
                                    String toAccountNumber, List<String> category, String sourceType,
                                    String sourceId, UUID recipientKocId, String requestedBy, Instant now) {
        if (platformFee < 0) {
            throw new IllegalArgumentException("platformFee >= 0");
        }
        UUID id = UUID.randomUUID();
        Payout p = new Payout(id, id.toString().replace("-", ""), amount, description, toBin, toAccountNumber,
                category, sourceType, sourceId, recipientKocId, requestedBy, now);
        p.platformFee = platformFee;
        p.status = PayoutStatus.PENDING;
        p.updatedAt = now;
        return p;
    }

    @SuppressWarnings("java:S107")
    public static Payout restore(UUID id, String referenceId, long amount, String description, String toBin,
                                 String toAccountNumber, List<String> category, String sourceType, String sourceId,
                                 UUID recipientKocId, String requestedBy, Instant createdAt, PayoutStatus status,
                                 String payosPayoutId, String payosApprovalState, String payosTransactionState,
                                 String toAccountName, String bankReference, String errorCode, String errorMessage,
                                 int submitAttempts, Instant lastAttemptAt, Instant lastSyncedAt,
                                 Instant completedAt, Instant updatedAt) {
        Payout p = new Payout(id, referenceId, amount, description, toBin, toAccountNumber, category, sourceType,
                sourceId, recipientKocId, requestedBy, createdAt);
        p.status = status;
        p.payosPayoutId = payosPayoutId;
        p.payosApprovalState = payosApprovalState;
        p.payosTransactionState = payosTransactionState;
        p.toAccountName = toAccountName;
        p.bankReference = bankReference;
        p.errorCode = errorCode;
        p.errorMessage = errorMessage;
        p.submitAttempts = submitAttempts;
        p.lastAttemptAt = lastAttemptAt;
        p.lastSyncedAt = lastSyncedAt;
        p.completedAt = completedAt;
        p.updatedAt = updatedAt;
        return p;
    }

    /** {@link #restore} kèm phí nền tảng. */
    public Payout withPlatformFee(long platformFee) {
        this.platformFee = Math.max(0, platformFee);
        return this;
    }

    public long getPlatformFee() {
        return platformFee;
    }

    /** Số tiền trừ vào nguồn chi: thực chuyển + phí nền tảng. */
    public long budgetAmount() {
        return amount + platformFee;
    }

    public String idempotencyKey() {
        return id.toString();
    }

    /** Ghi nhận 1 lần gửi PayOS (trước khi gọi mạng). Chỉ gửi khi còn PENDING. */
    public void recordAttempt(Instant now) {
        if (status != PayoutStatus.PENDING) {
            throw new InvalidPaymentStateException("Lệnh chi " + id + " không còn chờ gửi (" + status + ")");
        }
        submitAttempts++;
        lastAttemptAt = now;
        updatedAt = now;
    }

    /** PayOS từ chối rõ ràng → tiền chưa đi. */
    public void markRejected(String code, String message, Instant now) {
        if (status != PayoutStatus.PENDING) {
            return;
        }
        status = PayoutStatus.FAILED;
        errorCode = code;
        errorMessage = message;
        completedAt = now;
        updatedAt = now;
    }

    /**
     * Cập nhật theo trạng thái PayOS. Trả {@code true} nếu có thay đổi.
     * Trạng thái cuối không đổi nữa, trừ SUCCEEDED → REVERSED (bị hoàn tiền).
     */
    public boolean applyRemote(Remote remote, Instant now) {
        PayoutStatus next = mapStatus(remote.approvalState(), remote.transactionState());
        boolean changed = !Objects.equals(payosPayoutId, remote.payosPayoutId())
                || !Objects.equals(payosApprovalState, remote.approvalState())
                || !Objects.equals(payosTransactionState, remote.transactionState());
        payosPayoutId = firstNonNull(remote.payosPayoutId(), payosPayoutId);
        payosApprovalState = remote.approvalState();
        payosTransactionState = remote.transactionState();
        toAccountName = firstNonNull(remote.toAccountName(), toAccountName);
        bankReference = firstNonNull(remote.bankReference(), bankReference);
        if (remote.errorCode() != null || remote.errorMessage() != null) {
            errorCode = remote.errorCode();
            errorMessage = remote.errorMessage();
        }
        lastSyncedAt = now;
        updatedAt = now;

        boolean allowed = !status.isFinal() || (status == PayoutStatus.SUCCEEDED && next == PayoutStatus.REVERSED);
        if (allowed && next != status && !(next == PayoutStatus.PENDING)) {
            status = next;
            if (status.isFinal()) {
                completedAt = now;
            }
            changed = true;
        }
        return changed;
    }

    /**
     * Lệnh chi đơn có 1 giao dịch: trạng thái giao dịch quyết định; chưa có giao dịch thì xét approvalState.
     * PayOS: transaction RECEIVED|PROCESSING|CANCELLED|SUCCEEDED|ON_HOLD|REVERSED|FAILED;
     * approval DRAFTING|SUBMITTED|APPROVED|REJECTED|CANCELLED|SCHEDULED|PROCESSING|FAILED|PARTIAL_COMPLETED|COMPLETED.
     */
    static PayoutStatus mapStatus(String approvalState, String transactionState) {
        if (transactionState != null) {
            switch (transactionState) {
                case "SUCCEEDED":
                    return PayoutStatus.SUCCEEDED;
                case "FAILED":
                    return PayoutStatus.FAILED;
                case "CANCELLED":
                    return PayoutStatus.CANCELLED;
                case "REVERSED":
                    return PayoutStatus.REVERSED;
                default:
                    return PayoutStatus.PROCESSING;
            }
        }
        if (approvalState == null) {
            return PayoutStatus.PROCESSING;
        }
        return switch (approvalState) {
            case "REJECTED", "FAILED" -> PayoutStatus.FAILED;
            case "CANCELLED" -> PayoutStatus.CANCELLED;
            default -> PayoutStatus.PROCESSING;
        };
    }

    private static <T> T firstNonNull(T a, T b) {
        return a != null ? a : b;
    }

    /** Thông tin lệnh chi đọc từ PayOS. */
    public record Remote(String payosPayoutId, String referenceId, String approvalState, String transactionState,
                         String toAccountName, String bankReference, String errorCode, String errorMessage,
                         String rawJson) {
    }

    // ------------------------------------------------------------------ getters

    public UUID getId() { return id; }
    public String getReferenceId() { return referenceId; }
    public long getAmount() { return amount; }
    public String getDescription() { return description; }
    public String getToBin() { return toBin; }
    public String getToAccountNumber() { return toAccountNumber; }
    public List<String> getCategory() { return category; }
    public String getSourceType() { return sourceType; }
    public String getSourceId() { return sourceId; }
    public UUID getRecipientKocId() { return recipientKocId; }
    public String getRequestedBy() { return requestedBy; }
    public Instant getCreatedAt() { return createdAt; }
    public PayoutStatus getStatus() { return status; }
    public String getPayosPayoutId() { return payosPayoutId; }
    public String getPayosApprovalState() { return payosApprovalState; }
    public String getPayosTransactionState() { return payosTransactionState; }
    public String getToAccountName() { return toAccountName; }
    public String getBankReference() { return bankReference; }
    public String getErrorCode() { return errorCode; }
    public String getErrorMessage() { return errorMessage; }
    public int getSubmitAttempts() { return submitAttempts; }
    public Instant getLastAttemptAt() { return lastAttemptAt; }
    public Instant getLastSyncedAt() { return lastSyncedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
