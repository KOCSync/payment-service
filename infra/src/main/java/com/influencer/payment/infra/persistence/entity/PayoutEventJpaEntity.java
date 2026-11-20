package com.influencer.payment.infra.persistence.entity;

import com.influencer.payment.core.domain.model.PayoutEvent;
import com.influencer.payment.core.domain.model.PayoutEventType;
import com.influencer.payment.core.domain.model.PayoutStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** Bảng {@code payout_events} — nhật ký lệnh chi append-only (chỉ insert, updated_* = created_*). */
@Entity
@Table(name = "payout_events")
public class PayoutEventJpaEntity {

    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "payout_id")
    private UUID payoutId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", length = 64)
    private PayoutEventType eventType;

    @Enumerated(EnumType.STRING)
    @Column(name = "status_from", length = 32)
    private PayoutStatus statusFrom;

    @Enumerated(EnumType.STRING)
    @Column(name = "status_to", length = 32)
    private PayoutStatus statusTo;

    @Column(name = "amount")
    private Long amount;

    @Column(name = "payos_code", length = 32)
    private String payosCode;

    @Column(name = "payos_desc", length = 500)
    private String payosDesc;

    @Column(name = "approval_state", length = 32)
    private String approvalState;

    @Column(name = "transaction_state", length = 32)
    private String transactionState;

    @Column(name = "raw_payload", columnDefinition = "text")
    private String rawPayload;

    @Column(name = "occurred_at")
    private Instant occurredAt;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "created_by")
    private String createdBy;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Column(name = "updated_by")
    private String updatedBy;

    protected PayoutEventJpaEntity() {
    }

    public static PayoutEventJpaEntity from(PayoutEvent ev) {
        PayoutEventJpaEntity e = new PayoutEventJpaEntity();
        e.id = ev.id();
        e.payoutId = ev.payoutId();
        e.eventType = ev.eventType();
        e.statusFrom = ev.statusFrom();
        e.statusTo = ev.statusTo();
        e.amount = ev.amount();
        e.payosCode = ev.payosCode();
        e.payosDesc = ev.payosDesc();
        e.approvalState = ev.approvalState();
        e.transactionState = ev.transactionState();
        e.rawPayload = ev.rawPayload();
        e.occurredAt = ev.occurredAt();
        e.createdAt = ev.occurredAt();
        e.createdBy = ev.actor();
        e.updatedAt = ev.occurredAt();
        e.updatedBy = ev.actor();
        return e;
    }

    public PayoutEvent toDomain() {
        return new PayoutEvent(id, payoutId, eventType, statusFrom, statusTo, amount, payosCode, payosDesc,
                approvalState, transactionState, rawPayload, createdBy, occurredAt);
    }
}
