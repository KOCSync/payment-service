package com.influencer.payment.core.application.service;

import com.influencer.payment.core.application.port.in.CreatePayoutCommand;
import com.influencer.payment.core.application.port.in.PayoutUseCase;
import com.influencer.payment.core.application.port.out.PayosPayoutGatewayPort;
import com.influencer.payment.core.application.port.out.PayosPayoutGatewayPort.PayoutRequest;
import com.influencer.payment.core.application.port.out.PayoutEventLogPort;
import com.influencer.payment.core.application.port.out.PayoutRepositoryPort;
import com.influencer.payment.core.application.port.out.TransactionRunner;
import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;
import com.influencer.payment.core.domain.exception.PayosRejectedException;
import com.influencer.payment.core.domain.exception.PayosUnavailableException;
import com.influencer.payment.core.domain.exception.PayoutNotConfiguredException;
import com.influencer.payment.core.domain.exception.PayoutNotFoundException;
import com.influencer.payment.core.domain.model.Payout;
import com.influencer.payment.core.domain.model.PayoutEvent;
import com.influencer.payment.core.domain.model.PayoutEventType;
import com.influencer.payment.core.domain.model.PayoutStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Chi hộ PayOS — ưu tiên KHÔNG CHI TRÙNG hơn chi nhanh:
 * <ol>
 *   <li>Lưu PENDING + nhật ký CREATED trước khi gọi mạng.</li>
 *   <li>Gửi PayOS với idempotency key = id lệnh chi (cố định).</li>
 *   <li>PayOS từ chối rõ ràng → FAILED. Lỗi mạng / không chắc → giữ PENDING, KHÔNG báo thất bại.</li>
 *   <li>Job đối soát: PENDING → tra theo referenceId, PayOS chưa có mới gửi lại (cùng key);
 *       PROCESSING → đọc trạng thái. PayOS không có webhook cho lệnh chi nên phải hỏi định kỳ.</li>
 * </ol>
 */
public class PayoutService implements PayoutUseCase {

    private static final Pattern BIN = Pattern.compile("^\\d{6}$");
    private static final Pattern ACCOUNT = Pattern.compile("^[0-9A-Za-z]{4,30}$");
    private static final Pattern DESCRIPTION = Pattern.compile("^[A-Za-z0-9 ._-]{1,25}$");
    private static final Pattern CODE = Pattern.compile("^[A-Z0-9_]{1,50}$");
    private static final int MAX_LIST = 200;

    private final PayoutRepositoryPort repository;
    private final PayoutEventLogPort events;
    private final PayosPayoutGatewayPort gateway;
    private final TransactionRunner tx;
    private final Clock clock;
    private final long minAmount;
    private final long maxAmount;
    private final int maxSubmitAttempts;
    private final Duration retryAfter;
    private final Duration syncEvery;
    private final int reconcileBatch;

    @SuppressWarnings("java:S107")
    public PayoutService(PayoutRepositoryPort repository, PayoutEventLogPort events, PayosPayoutGatewayPort gateway,
                         TransactionRunner tx, Clock clock, long minAmount, long maxAmount, int maxSubmitAttempts,
                         Duration retryAfter, Duration syncEvery, int reconcileBatch) {
        this.repository = repository;
        this.events = events;
        this.gateway = gateway;
        this.tx = tx;
        this.clock = clock;
        this.minAmount = minAmount;
        this.maxAmount = maxAmount;
        this.maxSubmitAttempts = maxSubmitAttempts;
        this.retryAfter = retryAfter;
        this.syncEvery = syncEvery;
        this.reconcileBatch = reconcileBatch;
    }

    @Override
    public Payout create(CreatePayoutCommand c, String requestedBy) {
        return create(c, requestedBy, null);
    }

    @Override
    public Payout create(CreatePayoutCommand c, String requestedBy, Runnable guardInTx) {
        requireConfigured();
        validate(c);
        Instant now = clock.instant();
        Payout payout = Payout.newPending(c.amount(), c.platformFee(), c.description().strip(), c.toBin(), c.toAccountNumber(),
                c.category(), c.sourceType(), c.sourceId(), c.recipientKocId(), requestedBy, now);
        tx.inTransaction(() -> {
            if (c.sourceType() != null && repository.existsActiveBySource(c.sourceType(), c.sourceId())) {
                throw new InvalidPaymentStateException("Đã có lệnh chi cho " + c.sourceType() + " " + c.sourceId()
                        + " (chưa thất bại / huỷ / bị trả lại)");
            }
            if (guardInTx != null) {
                guardInTx.run();
            }
            repository.save(payout);
            events.append(PayoutEvent.of(payout, PayoutEventType.CREATED, null, null, null, null, requestedBy, now));
            return null;
        });
        return submit(payout.getId(), requestedBy);
    }

    @Override
    public Payout get(UUID id) {
        return repository.findById(id).orElseThrow(() -> new PayoutNotFoundException(id));
    }

    @Override
    public List<Payout> list(PayoutStatus status, int limit) {
        return repository.findRecent(status, Math.max(1, Math.min(limit, MAX_LIST)));
    }

    static final int MAX_STATS_SOURCES = 5000;

    @Override
    public List<Payout> allBySource(String sourceType, java.util.Collection<String> sourceIds) {
        if (sourceIds == null || sourceIds.isEmpty()) {
            return List.of();
        }
        return repository.findAllBySource(sourceType, java.util.Set.copyOf(sourceIds));
    }

    @Override
    public List<Payout> allBySourceFamily(String sourceType, String baseId) {
        if (sourceType == null || baseId == null || baseId.isBlank()) {
            return List.of();
        }
        return repository.findAllBySourceFamily(sourceType, baseId);
    }

    @Override
    public List<Payout> succeededBySource(String sourceType, java.util.Collection<String> sourceIds) {
        if (sourceType == null || sourceType.isBlank()) {
            throw new IllegalArgumentException("sourceType bắt buộc");
        }
        if (sourceIds == null || sourceIds.isEmpty()) {
            return List.of();
        }
        if (sourceIds.size() > MAX_STATS_SOURCES) {
            throw new IllegalArgumentException("Tối đa " + MAX_STATS_SOURCES + " sourceId mỗi lần");
        }
        return repository.findBySource(sourceType, java.util.Set.copyOf(sourceIds), PayoutStatus.SUCCEEDED);
    }

    @Override
    public List<Payout> byRecipientKoc(UUID kocId) {
        if (kocId == null) {
            throw new IllegalArgumentException("kocId bắt buộc");
        }
        return repository.findByRecipientKoc(kocId);
    }

    @Override
    public List<PayoutEvent> events(UUID id) {
        get(id);
        return events.findByPayoutId(id);
    }

    @Override
    public Payout sync(UUID id, String actor) {
        requireConfigured();
        Payout payout = get(id);
        if (payout.getStatus() == PayoutStatus.PENDING) {
            return resolvePending(payout, actor);
        }
        if (payout.getPayosPayoutId() == null) {
            return payout;
        }
        return refresh(payout, actor);
    }

    @Override
    public int reconcileDue() {
        if (!gateway.isConfigured()) {
            return 0;
        }
        Instant now = clock.instant();
        List<Payout> due = repository.findDueForReconcile(now.minus(retryAfter), now.minus(syncEvery), reconcileBatch);
        int done = 0;
        for (Payout p : due) {
            try {
                sync(p.getId(), "reconcile-job");
                done++;
            } catch (RuntimeException e) {
                // Lỗi 1 lệnh chi không chặn lệnh khác; nhật ký SYNC_FAILED đã ghi ở refresh / resolvePending
            }
        }
        return done;
    }

    @Override
    public Map<String, Object> balance() {
        requireConfigured();
        return gateway.balance();
    }

    // ------------------------------------------------------------------------------------------

    /** PENDING: PayOS có rồi → cập nhật; chưa có → gửi lại (cùng idempotency key), tối đa maxSubmitAttempts. */
    private Payout resolvePending(Payout payout, String actor) {
        if (payout.getSubmitAttempts() > 0) {
            Optional<Payout.Remote> remote;
            try {
                remote = gateway.findByReferenceId(payout.getReferenceId());
            } catch (RuntimeException e) {
                logEvent(payout.getId(), PayoutEventType.SYNC_FAILED, null, e.getMessage(), null, actor);
                throw e;
            }
            if (remote.isPresent()) {
                return applyRemote(payout.getId(), remote.get(), PayoutEventType.STATUS_SYNCED, actor);
            }
        }
        if (payout.getSubmitAttempts() >= maxSubmitAttempts) {
            // Không tự gửi nữa: cần người kiểm tra trên my.payos.vn
            return payout;
        }
        return submit(payout.getId(), actor);
    }

    private Payout submit(UUID id, String actor) {
        Instant now = clock.instant();
        Payout payout = tx.inTransaction(() -> {
            Payout p = repository.findByIdForUpdate(id).orElseThrow(() -> new PayoutNotFoundException(id));
            p.recordAttempt(now);
            return repository.save(p);
        });
        PayoutRequest request = new PayoutRequest(payout.getReferenceId(), payout.getAmount(),
                payout.getDescription(), payout.getToBin(), payout.getToAccountNumber(), payout.getCategory());
        try {
            Payout.Remote remote = gateway.submit(request, payout.idempotencyKey());
            return applyRemote(id, remote, PayoutEventType.SUBMITTED, actor);
        } catch (PayosRejectedException e) {
            return tx.inTransaction(() -> {
                Payout p = repository.findByIdForUpdate(id).orElseThrow();
                PayoutStatus from = p.getStatus();
                p.markRejected(e.getCode(), e.getMessage(), clock.instant());
                repository.save(p);
                events.append(PayoutEvent.of(p, PayoutEventType.SUBMIT_REJECTED, from, e.getCode(), e.getMessage(),
                        null, actor, clock.instant()));
                return p;
            });
        } catch (PayosUnavailableException e) {
            logEvent(id, PayoutEventType.SUBMIT_UNKNOWN, null, e.getMessage(), null, actor);
            return get(id);
        }
    }

    private Payout refresh(Payout payout, String actor) {
        Payout.Remote remote;
        try {
            remote = gateway.get(payout.getPayosPayoutId());
        } catch (RuntimeException e) {
            logEvent(payout.getId(), PayoutEventType.SYNC_FAILED, null, e.getMessage(), null, actor);
            throw e;
        }
        return applyRemote(payout.getId(), remote, PayoutEventType.STATUS_SYNCED, actor);
    }

    private Payout applyRemote(UUID id, Payout.Remote remote, PayoutEventType type, String actor) {
        return tx.inTransaction(() -> {
            Payout p = repository.findByIdForUpdate(id).orElseThrow(() -> new PayoutNotFoundException(id));
            PayoutStatus from = p.getStatus();
            boolean changed = p.applyRemote(remote, clock.instant());
            repository.save(p);
            if (changed || type == PayoutEventType.SUBMITTED) {
                events.append(PayoutEvent.of(p, type, from, "00", null, remote.rawJson(), actor, clock.instant()));
            }
            return p;
        });
    }

    private void logEvent(UUID id, PayoutEventType type, String code, String desc, String raw, String actor) {
        tx.inTransaction(() -> {
            Payout p = repository.findById(id).orElseThrow(() -> new PayoutNotFoundException(id));
            events.append(PayoutEvent.of(p, type, p.getStatus(), code, desc, raw, actor, clock.instant()));
            return null;
        });
    }

    private void requireConfigured() {
        if (!gateway.isConfigured()) {
            throw new PayoutNotConfiguredException();
        }
    }

    private void validate(CreatePayoutCommand c) {
        if (c.amount() < minAmount || c.amount() > maxAmount) {
            throw new IllegalArgumentException("amount phải trong " + minAmount + ".." + maxAmount);
        }
        if (c.toBin() == null || !BIN.matcher(c.toBin()).matches()) {
            throw new IllegalArgumentException("toBin phải là mã BIN ngân hàng 6 số (vd 970415)");
        }
        if (c.toAccountNumber() == null || !ACCOUNT.matcher(c.toAccountNumber()).matches()) {
            throw new IllegalArgumentException("toAccountNumber không hợp lệ");
        }
        if (c.description() == null || !DESCRIPTION.matcher(c.description().strip()).matches()) {
            throw new IllegalArgumentException("description 1-25 ký tự không dấu (A-Z 0-9 . _ - dấu cách)");
        }
        if ((c.sourceType() == null) != (c.sourceId() == null)) {
            throw new IllegalArgumentException("sourceType và sourceId phải đi cùng nhau");
        }
        if (c.sourceType() != null && !CODE.matcher(c.sourceType()).matches()) {
            throw new IllegalArgumentException("sourceType chỉ gồm A-Z 0-9 _");
        }
        if (c.sourceId() != null && (c.sourceId().isBlank() || c.sourceId().length() > 100)) {
            throw new IllegalArgumentException("sourceId 1-100 ký tự");
        }
        if (c.category() != null && c.category().stream().anyMatch(x -> x == null || !x.matches("^[a-z0-9_]{1,50}$"))) {
            throw new IllegalArgumentException("category chỉ gồm a-z 0-9 _");
        }
    }
}
