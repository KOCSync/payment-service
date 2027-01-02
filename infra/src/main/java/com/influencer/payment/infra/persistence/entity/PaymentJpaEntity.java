package com.influencer.payment.infra.persistence.entity;

import com.influencer.payment.core.domain.model.Payment;
import com.influencer.payment.core.domain.model.PaymentStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** Bảng {@code payments} — schema do changelog/payment (database-migration) tạo, app chỉ validate. */
@Entity
@Table(name = "payments")
public class PaymentJpaEntity {

    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "order_code")
    private Long orderCode;

    @Column(name = "payer_user_id")
    private UUID payerUserId;

    @Column(name = "business_profile_id")
    private UUID businessProfileId;

    @Column(name = "reference_type", length = 32)
    private String referenceType;

    @Column(name = "reference_id")
    private UUID referenceId;

    @Column(name = "amount")
    private Long amount;

    @Column(name = "currency", length = 8)
    private String currency;

    @Column(name = "description")
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 32)
    private PaymentStatus status;

    @Column(name = "payment_link_id", length = 64)
    private String paymentLinkId;

    @Column(name = "checkout_url", length = 512)
    private String checkoutUrl;

    @Column(name = "qr_code", columnDefinition = "text")
    private String qrCode;

    @Column(name = "expired_at")
    private Instant expiredAt;

    @Column(name = "paid_at")
    private Instant paidAt;

    @Column(name = "bank_reference", length = 64)
    private String bankReference;

    @Column(name = "status_reason")
    private String statusReason;

    @Enumerated(EnumType.STRING)
    @Column(name = "late_from_status", length = 32)
    private PaymentStatus lateFromStatus;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "created_by")
    private UUID createdBy;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Column(name = "updated_by")
    private UUID updatedBy;

    protected PaymentJpaEntity() {
    }

    public static PaymentJpaEntity from(Payment p) {
        PaymentJpaEntity e = new PaymentJpaEntity();
        e.id = p.getId();
        e.orderCode = p.getOrderCode();
        e.payerUserId = p.getPayerUserId();
        e.businessProfileId = p.getBusinessProfileId();
        e.referenceType = p.getReferenceType();
        e.referenceId = p.getReferenceId();
        e.amount = p.getAmount();
        e.currency = p.getCurrency();
        e.description = p.getDescription();
        e.status = p.getStatus();
        e.paymentLinkId = p.getPaymentLinkId();
        e.checkoutUrl = p.getCheckoutUrl();
        e.qrCode = p.getQrCode();
        e.expiredAt = p.getExpiredAt();
        e.paidAt = p.getPaidAt();
        e.bankReference = p.getBankReference();
        e.statusReason = p.getStatusReason();
        e.lateFromStatus = p.getLateFromStatus();
        e.createdAt = p.getCreatedAt();
        e.createdBy = p.getCreatedBy();
        e.updatedAt = p.getUpdatedAt();
        e.updatedBy = p.getUpdatedBy();
        return e;
    }

    public Payment toDomain() {
        return Payment.restore(id, orderCode, payerUserId, businessProfileId, referenceType, referenceId,
                amount, currency, description, status, paymentLinkId, checkoutUrl, qrCode, expiredAt, paidAt,
                bankReference, statusReason, lateFromStatus, createdAt, createdBy, updatedAt, updatedBy);
    }
}
