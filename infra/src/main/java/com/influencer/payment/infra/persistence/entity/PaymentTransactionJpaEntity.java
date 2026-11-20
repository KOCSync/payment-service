package com.influencer.payment.infra.persistence.entity;

import com.influencer.payment.core.domain.model.PaymentEventType;
import com.influencer.payment.core.domain.model.PaymentStatus;
import com.influencer.payment.core.domain.model.PaymentTransaction;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Bảng {@code payment_transactions} — nhật ký append-only: adapter chỉ insert.
 * updated_* = created_* (không bao giờ sửa dòng cũ).
 */
@Entity
@Table(name = "payment_transactions")
public class PaymentTransactionJpaEntity {

    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "payment_id")
    private UUID paymentId;

    @Column(name = "order_code")
    private Long orderCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", length = 64)
    private PaymentEventType eventType;

    @Enumerated(EnumType.STRING)
    @Column(name = "status_from", length = 32)
    private PaymentStatus statusFrom;

    @Enumerated(EnumType.STRING)
    @Column(name = "status_to", length = 32)
    private PaymentStatus statusTo;

    @Column(name = "amount")
    private Long amount;

    @Column(name = "reference", length = 64)
    private String reference;

    @Column(name = "transaction_at")
    private Instant transactionAt;

    @Column(name = "counter_account_bank_id", length = 32)
    private String counterAccountBankId;

    @Column(name = "counter_account_bank_name")
    private String counterAccountBankName;

    @Column(name = "counter_account_name")
    private String counterAccountName;

    @Column(name = "counter_account_number", length = 64)
    private String counterAccountNumber;

    @Column(name = "gateway_code", length = 16)
    private String gatewayCode;

    @Column(name = "gateway_desc")
    private String gatewayDesc;

    @Column(name = "signature_valid")
    private Boolean signatureValid;

    @Column(name = "raw_payload", columnDefinition = "text")
    private String rawPayload;

    @Column(name = "occurred_at")
    private Instant occurredAt;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "created_by")
    private UUID createdBy;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Column(name = "updated_by")
    private UUID updatedBy;

    protected PaymentTransactionJpaEntity() {
    }

    public static PaymentTransactionJpaEntity from(PaymentTransaction t) {
        PaymentTransactionJpaEntity e = new PaymentTransactionJpaEntity();
        e.id = t.id();
        e.paymentId = t.paymentId();
        e.orderCode = t.orderCode();
        e.eventType = t.eventType();
        e.statusFrom = t.statusFrom();
        e.statusTo = t.statusTo();
        e.amount = t.amount();
        e.reference = t.reference();
        e.transactionAt = t.transactionAt();
        e.counterAccountBankId = t.counterAccountBankId();
        e.counterAccountBankName = cut(t.counterAccountBankName(), 255);
        e.counterAccountName = cut(t.counterAccountName(), 255);
        e.counterAccountNumber = cut(t.counterAccountNumber(), 64);
        e.gatewayCode = cut(t.gatewayCode(), 16);
        e.gatewayDesc = cut(t.gatewayDesc(), 255);
        e.signatureValid = t.signatureValid();
        e.rawPayload = t.rawPayload();
        e.occurredAt = t.occurredAt();
        e.createdAt = t.occurredAt();
        e.createdBy = t.actorId();
        e.updatedAt = t.occurredAt();
        e.updatedBy = t.actorId();
        return e;
    }

    public PaymentTransaction toDomain() {
        return new PaymentTransaction(id, paymentId, orderCode, eventType, statusFrom, statusTo, amount, reference,
                transactionAt, counterAccountBankId, counterAccountBankName, counterAccountName,
                counterAccountNumber, gatewayCode, gatewayDesc, signatureValid, rawPayload, createdBy, occurredAt);
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
