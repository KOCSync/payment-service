package com.influencer.payment.core.domain.model;

import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Aggregate thanh toán — 1 payment = 1 link PayOS (orderCode duy nhất).
 * amount tính bằng VND (số nguyên, PayOS không nhận số lẻ).
 */
public class Payment {

    private final UUID id;
    private final long orderCode;
    private final UUID payerUserId;
    private final UUID businessProfileId;
    private final String referenceType;
    private final UUID referenceId;
    private final long amount;
    private final String currency;
    private final String description;
    private PaymentStatus status;
    private String paymentLinkId;
    private String checkoutUrl;
    private String qrCode;
    private final Instant expiredAt;
    private Instant paidAt;
    private String bankReference;
    private String statusReason;
    private final Instant createdAt;
    private final UUID createdBy;
    private Instant updatedAt;
    private UUID updatedBy;

    @SuppressWarnings("java:S107")
    private Payment(UUID id, long orderCode, UUID payerUserId, UUID businessProfileId, String referenceType,
                    UUID referenceId, long amount, String currency, String description, PaymentStatus status,
                    String paymentLinkId, String checkoutUrl, String qrCode, Instant expiredAt, Instant paidAt,
                    String bankReference, String statusReason, Instant createdAt, UUID createdBy,
                    Instant updatedAt, UUID updatedBy) {
        this.id = Objects.requireNonNull(id, "id");
        this.orderCode = orderCode;
        this.payerUserId = payerUserId;
        this.businessProfileId = businessProfileId;
        this.referenceType = referenceType;
        this.referenceId = referenceId;
        this.amount = amount;
        this.currency = currency;
        this.description = description;
        this.status = Objects.requireNonNull(status, "status");
        this.paymentLinkId = paymentLinkId;
        this.checkoutUrl = checkoutUrl;
        this.qrCode = qrCode;
        this.expiredAt = expiredAt;
        this.paidAt = paidAt;
        this.bankReference = bankReference;
        this.statusReason = statusReason;
        this.createdAt = createdAt;
        this.createdBy = createdBy;
        this.updatedAt = updatedAt;
        this.updatedBy = updatedBy;
    }

    @SuppressWarnings("java:S107")
    public static Payment newPending(long orderCode, UUID payerUserId, UUID businessProfileId,
                                     String referenceType, UUID referenceId, long amount, String description,
                                     Instant expiredAt, Instant now) {
        if (amount <= 0) {
            throw new IllegalArgumentException("amount phải > 0");
        }
        return new Payment(UUID.randomUUID(), orderCode, payerUserId, businessProfileId, referenceType,
                referenceId, amount, "VND", description, PaymentStatus.PENDING, null, null, null,
                expiredAt, null, null, null, now, payerUserId, now, payerUserId);
    }

    @SuppressWarnings("java:S107")
    public static Payment restore(UUID id, long orderCode, UUID payerUserId, UUID businessProfileId,
                                  String referenceType, UUID referenceId, long amount, String currency,
                                  String description, PaymentStatus status, String paymentLinkId,
                                  String checkoutUrl, String qrCode, Instant expiredAt, Instant paidAt,
                                  String bankReference, String statusReason, Instant createdAt, UUID createdBy,
                                  Instant updatedAt, UUID updatedBy) {
        return new Payment(id, orderCode, payerUserId, businessProfileId, referenceType, referenceId, amount,
                currency, description, status, paymentLinkId, checkoutUrl, qrCode, expiredAt, paidAt,
                bankReference, statusReason, createdAt, createdBy, updatedAt, updatedBy);
    }

    public void attachLink(String paymentLinkId, String checkoutUrl, String qrCode, Instant now) {
        this.paymentLinkId = paymentLinkId;
        this.checkoutUrl = checkoutUrl;
        this.qrCode = qrCode;
        touch(now, createdBy);
    }

    public void markLinkFailed(String reason, Instant now) {
        requireStatus(PaymentStatus.PENDING, "đánh dấu tạo link thất bại");
        this.status = PaymentStatus.FAILED;
        this.statusReason = truncate(reason);
        touch(now, createdBy);
    }

    /**
     * Ghi nhận đã nhận tiền. Tiền đã vào tài khoản là sự thật, nên payment CANCELLED/EXPIRED
     * mà vẫn nhận được tiền (chuyển khoản trễ) cũng chuyển sang PAID — nhật ký giữ status_from.
     */
    public void markPaid(String bankReference, Instant paidAt, Instant now) {
        if (status == PaymentStatus.PAID) {
            throw new InvalidPaymentStateException("Payment đã PAID");
        }
        this.status = PaymentStatus.PAID;
        this.bankReference = bankReference;
        this.paidAt = paidAt == null ? now : paidAt;
        this.statusReason = null;
        touch(now, null);
    }

    public void cancel(String reason, UUID actorId, Instant now) {
        requireStatus(PaymentStatus.PENDING, "huỷ");
        this.status = PaymentStatus.CANCELLED;
        this.statusReason = truncate(reason);
        touch(now, actorId);
    }

    /** Áp trạng thái đọc được từ PayOS (đồng bộ chủ động). Trả true nếu có thay đổi. */
    public boolean applyGatewayStatus(PaymentStatus gatewayStatus, Instant now) {
        if (gatewayStatus == null || gatewayStatus == status || status == PaymentStatus.PAID) {
            return false;
        }
        if (gatewayStatus == PaymentStatus.PAID) {
            markPaid(bankReference, now, now);
            return true;
        }
        if (status != PaymentStatus.PENDING) {
            return false;
        }
        this.status = gatewayStatus;
        touch(now, null);
        return true;
    }

    public boolean isOwnedBy(UUID userId) {
        return userId != null && userId.equals(payerUserId);
    }

    private void requireStatus(PaymentStatus expected, String action) {
        if (status != expected) {
            throw new InvalidPaymentStateException(
                    "Không thể " + action + " payment ở trạng thái " + status);
        }
    }

    private void touch(Instant now, UUID actorId) {
        this.updatedAt = now;
        this.updatedBy = actorId;
    }

    private static String truncate(String s) {
        return s == null || s.length() <= 255 ? s : s.substring(0, 255);
    }

    public UUID getId() { return id; }
    public long getOrderCode() { return orderCode; }
    public UUID getPayerUserId() { return payerUserId; }
    public UUID getBusinessProfileId() { return businessProfileId; }
    public String getReferenceType() { return referenceType; }
    public UUID getReferenceId() { return referenceId; }
    public long getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public String getDescription() { return description; }
    public PaymentStatus getStatus() { return status; }
    public String getPaymentLinkId() { return paymentLinkId; }
    public String getCheckoutUrl() { return checkoutUrl; }
    public String getQrCode() { return qrCode; }
    public Instant getExpiredAt() { return expiredAt; }
    public Instant getPaidAt() { return paidAt; }
    public String getBankReference() { return bankReference; }
    public String getStatusReason() { return statusReason; }
    public Instant getCreatedAt() { return createdAt; }
    public UUID getCreatedBy() { return createdBy; }
    public Instant getUpdatedAt() { return updatedAt; }
    public UUID getUpdatedBy() { return updatedBy; }
}
