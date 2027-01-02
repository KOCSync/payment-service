package com.influencer.payment.core.application.service;

import com.influencer.payment.core.application.port.in.Actor;
import com.influencer.payment.core.application.port.in.CreatePaymentCommand;
import com.influencer.payment.core.application.port.in.PaymentUseCase;
import com.influencer.payment.core.application.port.in.PayosWebhook;
import com.influencer.payment.core.application.port.out.PaymentRepositoryPort;
import com.influencer.payment.core.application.port.out.PaymentTransactionLogPort;
import com.influencer.payment.core.application.port.out.PayosGatewayPort;
import com.influencer.payment.core.application.port.out.TransactionRunner;
import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;
import com.influencer.payment.core.domain.exception.InvalidSignatureException;
import com.influencer.payment.core.domain.exception.OperationNotPermittedException;
import com.influencer.payment.core.domain.exception.PaymentNotFoundException;
import com.influencer.payment.core.domain.exception.PayosException;
import com.influencer.payment.core.domain.model.Payment;
import com.influencer.payment.core.domain.model.PaymentEventType;
import com.influencer.payment.core.domain.model.PaymentStatus;
import com.influencer.payment.core.domain.model.PaymentTransaction;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Luồng thanh toán PayOS:
 * <ol>
 *   <li>create: lưu payment PENDING (để webhook luôn tìm thấy) → gọi PayOS tạo link → lưu checkoutUrl.</li>
 *   <li>Người dùng chuyển khoản trên trang PayOS.</li>
 *   <li>PayOS gọi webhook → verify chữ ký → khoá dòng theo orderCode → PAID (idempotent).</li>
 *   <li>Tiền về sau khi hoá đơn đã CANCELLED / EXPIRED: vẫn PAID (không mất tiền của Business) nhưng đánh dấu
 *       {@code lateFromStatus} + sự kiện {@code WEBHOOK_LATE_PAID}; tính vào số đã nạp đúng một lần (webhook lặp →
 *       WEBHOOK_DUPLICATE). Phần dư so với ngân sách hoàn cho Business khi quyết toán.</li>
 *   <li>Lỡ webhook: sync đọc trạng thái từ PayOS.</li>
 * </ol>
 * Mọi bước đều ghi 1 dòng nhật ký giao dịch (payment_transactions).
 */
public class PaymentService implements PaymentUseCase {

    static final String SUCCESS_CODE = "00";
    private static final int MAX_ORDER_CODE_ATTEMPTS = 5;
    private static final int LIST_LIMIT = 100;
    private static final ZoneId PAYOS_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter PAYOS_DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final PaymentRepositoryPort repository;
    private final PaymentTransactionLogPort transactionLog;
    private final PayosGatewayPort gateway;
    private final TransactionRunner tx;
    private final Clock clock;
    private final LongSupplier orderCodeSource;
    private final String defaultReturnUrl;
    private final String defaultCancelUrl;
    private final Duration linkTtl;

    @SuppressWarnings("java:S107")
    public PaymentService(PaymentRepositoryPort repository, PaymentTransactionLogPort transactionLog,
                          PayosGatewayPort gateway, TransactionRunner tx, Clock clock,
                          LongSupplier orderCodeSource, String defaultReturnUrl, String defaultCancelUrl,
                          Duration linkTtl) {
        this.repository = repository;
        this.transactionLog = transactionLog;
        this.gateway = gateway;
        this.tx = tx;
        this.clock = clock;
        this.orderCodeSource = orderCodeSource;
        this.defaultReturnUrl = defaultReturnUrl;
        this.defaultCancelUrl = defaultCancelUrl;
        this.linkTtl = linkTtl;
    }

    @Override
    public Payment create(CreatePaymentCommand command, Actor actor) {
        if (command.amount() <= 0) {
            throw new IllegalArgumentException("amount phải > 0");
        }
        Instant now = clock.instant();
        long orderCode = nextOrderCode();
        String description = command.description() == null || command.description().isBlank()
                ? "KOSYNC " + (orderCode % 100_000_000L)
                : command.description().trim();
        Instant expiredAt = linkTtl == null || linkTtl.isZero() ? null : now.plus(linkTtl);

        Payment payment = repository.save(Payment.newPending(orderCode, actor.userId(), actor.businessProfileId(),
                command.referenceType(), command.referenceId(), command.amount(), description, expiredAt, now));

        PayosGatewayPort.CreatedLink link;
        try {
            link = gateway.createLink(new PayosGatewayPort.LinkRequest(orderCode, command.amount(), description,
                    orDefault(command.returnUrl(), defaultReturnUrl), orDefault(command.cancelUrl(), defaultCancelUrl),
                    expiredAt, command.buyerName()));
        } catch (PayosException e) {
            payment.markLinkFailed(e.getMessage(), clock.instant());
            repository.save(payment);
            transactionLog.append(PaymentTransaction.simple(payment, PaymentEventType.LINK_CREATE_FAILED,
                    PaymentStatus.PENDING, null, e.getMessage(), null, actor.userId(), clock.instant()));
            throw e;
        }

        payment.attachLink(link.paymentLinkId(), link.checkoutUrl(), link.qrCode(), clock.instant());
        Payment saved = repository.save(payment);
        transactionLog.append(PaymentTransaction.simple(saved, PaymentEventType.LINK_CREATED, null,
                link.gatewayCode(), link.gatewayDesc(), link.rawPayload(), actor.userId(), clock.instant()));
        return saved;
    }

    @Override
    public Payment get(UUID paymentId, Actor actor) {
        return requireAccessible(paymentId, actor);
    }

    @Override
    public List<Payment> listMine(Actor actor) {
        return repository.findByPayer(actor.userId(), LIST_LIMIT);
    }

    @Override
    public List<PaymentTransaction> transactions(UUID paymentId, Actor actor) {
        requireAccessible(paymentId, actor);
        return transactionLog.findByPaymentId(paymentId);
    }

    @Override
    public Payment cancel(UUID paymentId, String reason, Actor actor) {
        Payment current = requireAccessible(paymentId, actor);
        if (current.getStatus() != PaymentStatus.PENDING) {
            throw new InvalidPaymentStateException("Chỉ huỷ được payment PENDING (hiện tại " + current.getStatus() + ")");
        }
        String cancelReason = reason == null || reason.isBlank() ? "Người dùng huỷ" : reason.trim();
        PayosGatewayPort.LinkInfo info = gateway.cancelLink(current.getOrderCode(), cancelReason);

        return tx.inTransaction(() -> {
            Payment payment = repository.findByIdForUpdate(paymentId)
                    .orElseThrow(() -> new PaymentNotFoundException("Không tìm thấy payment " + paymentId));
            PaymentStatus from = payment.getStatus();
            payment.cancel(cancelReason, actor.userId(), clock.instant());
            Payment saved = repository.save(payment);
            transactionLog.append(PaymentTransaction.simple(saved, PaymentEventType.CANCELLED, from,
                    info.gatewayCode(), cancelReason, info.rawPayload(), actor.userId(), clock.instant()));
            return saved;
        });
    }

    @Override
    public Payment sync(UUID paymentId, Actor actor) {
        Payment current = requireAccessible(paymentId, actor);
        PayosGatewayPort.LinkInfo info = gateway.getLink(current.getOrderCode());

        return tx.inTransaction(() -> {
            Payment payment = repository.findByIdForUpdate(paymentId)
                    .orElseThrow(() -> new PaymentNotFoundException("Không tìm thấy payment " + paymentId));
            PaymentStatus from = payment.getStatus();
            PaymentStatus target = info.status();
            if (target == PaymentStatus.PAID && info.amountPaid() < payment.getAmount()) {
                target = null; // trả thiếu → không coi là PAID
            }
            Payment saved = payment.applyGatewayStatus(target, clock.instant()) ? repository.save(payment) : payment;
            boolean lateNow = from != PaymentStatus.PAID && saved.isLatePaid();
            transactionLog.append(PaymentTransaction.simple(saved, PaymentEventType.STATUS_SYNCED, from,
                    info.gatewayCode(), "PayOS status " + info.gatewayStatus() + (lateNow ? " (thanh toán trễ)" : ""),
                    info.rawPayload(),
                    actor.userId(), clock.instant()));
            return saved;
        });
    }

    @Override
    public PaymentEventType handleWebhook(PayosWebhook webhook) {
        Map<String, String> data = webhook.data() == null ? Map.of() : webhook.data();
        Long orderCode = parseLong(data.get("orderCode"));

        if (!gateway.isValidWebhookSignature(data, webhook.signature())) {
            transactionLog.append(webhookEntry(null, orderCode, PaymentEventType.WEBHOOK_INVALID_SIGNATURE,
                    null, null, webhook, false));
            throw new InvalidSignatureException("Chữ ký webhook PayOS không hợp lệ");
        }

        return tx.inTransaction(() -> {
            Payment payment = orderCode == null ? null : repository.findByOrderCodeForUpdate(orderCode).orElse(null);
            if (payment == null) {
                transactionLog.append(webhookEntry(null, orderCode, PaymentEventType.WEBHOOK_UNKNOWN_ORDER,
                        null, null, webhook, true));
                return PaymentEventType.WEBHOOK_UNKNOWN_ORDER;
            }

            PaymentStatus from = payment.getStatus();
            PaymentEventType type;
            if (!SUCCESS_CODE.equals(webhook.code()) || !SUCCESS_CODE.equals(data.get("code"))) {
                type = PaymentEventType.WEBHOOK_FAILED;
            } else if (from == PaymentStatus.PAID) {
                type = PaymentEventType.WEBHOOK_DUPLICATE;
            } else if (parseLong(data.get("amount")) == null || parseLong(data.get("amount")) < payment.getAmount()) {
                type = PaymentEventType.WEBHOOK_AMOUNT_MISMATCH;
            } else {
                payment.markPaid(data.get("reference"), parsePayosTime(data.get("transactionDateTime")),
                        clock.instant());
                repository.save(payment);
                type = payment.isLatePaid() ? PaymentEventType.WEBHOOK_LATE_PAID : PaymentEventType.WEBHOOK_PAID;
            }
            transactionLog.append(webhookEntry(payment, orderCode, type, from, payment.getStatus(), webhook, true));
            return type;
        });
    }

    @Override
    public Payment getInternal(UUID paymentId) {
        return repository.findById(paymentId)
                .orElseThrow(() -> new PaymentNotFoundException("Không tìm thấy payment " + paymentId));
    }

    @Override
    public CampaignFunding campaignFunding(UUID campaignId) {
        List<Payment> invoices = repository.findByReference(
                com.influencer.payment.core.application.port.in.CampaignSettlementUseCase.INVOICE_REFERENCE,
                campaignId);
        Instant now = clock.instant();
        long paid = invoices.stream().filter(p -> p.getStatus() == PaymentStatus.PAID)
                .mapToLong(Payment::getAmount).sum();
        // Link đang mở còn hạn: tiền có thể về bất cứ lúc nào → tính như đã nạp khi chặn giảm ngân sách.
        long pending = invoices.stream()
                .filter(p -> p.getStatus() == PaymentStatus.PENDING && p.getCheckoutUrl() != null)
                .filter(p -> p.getExpiredAt() == null || p.getExpiredAt().isAfter(now))
                .mapToLong(Payment::getAmount).sum();
        return new CampaignFunding(paid, pending);
    }

    // ------------------------------------------------------------------------------------------

    private Payment requireAccessible(UUID paymentId, Actor actor) {
        Payment payment = repository.findById(paymentId)
                .orElseThrow(() -> new PaymentNotFoundException("Không tìm thấy payment " + paymentId));
        if (!actor.admin() && !payment.isOwnedBy(actor.userId())) {
            throw new OperationNotPermittedException("Không có quyền với payment này");
        }
        return payment;
    }

    /** orderCode PayOS: số nguyên dương duy nhất theo merchant — thử lại nếu trùng. */
    private long nextOrderCode() {
        for (int i = 0; i < MAX_ORDER_CODE_ATTEMPTS; i++) {
            long candidate = orderCodeSource.getAsLong();
            if (candidate > 0 && !repository.existsByOrderCode(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Không sinh được orderCode duy nhất");
    }

    private PaymentTransaction webhookEntry(Payment payment, Long orderCode, PaymentEventType type,
                                            PaymentStatus from, PaymentStatus to, PayosWebhook webhook,
                                            boolean signatureValid) {
        Map<String, String> d = webhook.data() == null ? Map.of() : webhook.data();
        return new PaymentTransaction(UUID.randomUUID(), payment == null ? null : payment.getId(), orderCode, type,
                from, to, parseLong(d.get("amount")), d.get("reference"), parsePayosTime(d.get("transactionDateTime")),
                d.get("counterAccountBankId"), d.get("counterAccountBankName"), d.get("counterAccountName"),
                d.get("counterAccountNumber"), d.get("code") == null ? webhook.code() : d.get("code"),
                d.get("desc") == null ? webhook.desc() : d.get("desc"), signatureValid, webhook.rawPayload(),
                null, clock.instant());
    }

    private static String orDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static Long parseLong(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** PayOS gửi giờ Việt Nam dạng "yyyy-MM-dd HH:mm:ss". */
    static Instant parsePayosTime(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(value.trim(), PAYOS_DATE_TIME).atZone(PAYOS_ZONE).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
