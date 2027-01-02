package com.influencer.payment.core.application.service;

import com.influencer.payment.core.application.port.in.CreatePayoutCommand;
import com.influencer.payment.core.application.port.out.PayosPayoutGatewayPort;
import com.influencer.payment.core.application.port.out.PayoutEventLogPort;
import com.influencer.payment.core.application.port.out.PayoutRepositoryPort;
import com.influencer.payment.core.application.port.out.TransactionRunner;
import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;
import com.influencer.payment.core.domain.exception.PayosRejectedException;
import com.influencer.payment.core.domain.exception.PayosUnavailableException;
import com.influencer.payment.core.domain.exception.PayoutNotConfiguredException;
import com.influencer.payment.core.domain.model.Payout;
import com.influencer.payment.core.domain.model.PayoutEvent;
import com.influencer.payment.core.domain.model.PayoutEventType;
import com.influencer.payment.core.domain.model.PayoutStatus;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PayoutServiceTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-20T03:00:00Z"));
    private final FakeRepo repo = new FakeRepo();
    private final FakeEvents events = new FakeEvents();
    private final FakeGateway payos = new FakeGateway();
    private final PayoutService service = new PayoutService(repo, events, payos, new DirectTx(), clock,
            2_000, 50_000_000, 3, Duration.ofMinutes(2), Duration.ofMinutes(2), 50);

    private static CreatePayoutCommand cmd(String sourceId) {
        return new CreatePayoutCommand(150_000, "Chi tra KOC", "970415", "0123456789", List.of("koc_payout"),
                sourceId == null ? null : "CAMPAIGN_TASK", sourceId, UUID.randomUUID());
    }

    @Test
    void statsQueriesOnlySucceededBySourceAndAllByKoc() {
        Payout a = service.create(cmd("task-a"), "admin:u1");
        service.create(cmd("task-b"), "admin:u1");
        payos.state = "SUCCEEDED";
        clock.plus(Duration.ofMinutes(3));
        service.reconcileDue();   // cả hai SUCCEEDED
        payos.state = "PROCESSING";
        Payout pending = service.create(cmd("task-c"), "admin:u1");

        assertThat(service.succeededBySource("CAMPAIGN_TASK", List.of("task-a", "task-c", "x")))
                .extracting(Payout::getSourceId).containsExactly("task-a");
        assertThat(service.succeededBySource("CAMPAIGN_TASK", List.of())).isEmpty();
        assertThatThrownBy(() -> service.succeededBySource(" ", List.of("task-a")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.succeededBySource("CAMPAIGN_TASK",
                java.util.stream.IntStream.range(0, 5001).mapToObj(String::valueOf).toList()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(service.byRecipientKoc(a.getRecipientKocId())).containsExactly(a);
        assertThat(service.byRecipientKoc(pending.getRecipientKocId())).hasSize(1);
    }

    @Test
    void guardRunsInsideCreateAndBlocksWhenItThrows() {
        assertThatThrownBy(() -> service.create(cmd("inv-1"), "business:u1", () -> {
            throw new InvalidPaymentStateException("không đủ tiền");
        })).isInstanceOf(InvalidPaymentStateException.class);
        assertThat(repo.rows).isEmpty();
        assertThat(payos.submits).isEmpty();

        int[] runs = {0};
        Payout p = service.create(cmd("inv-1"), "business:u1", () -> runs[0]++);
        assertThat(runs[0]).isEqualTo(1);
        assertThat(service.allBySource("CAMPAIGN_TASK", List.of("inv-1", "x"))).containsExactly(p);
        assertThat(service.allBySource("CAMPAIGN_TASK", List.of())).isEmpty();
    }

    @Test
    void createSubmitsWithStableIdempotencyKeyThenSyncsToSucceeded() {
        Payout p = service.create(cmd("task-1"), "admin:u1");
        assertThat(p.getStatus()).isEqualTo(PayoutStatus.PROCESSING);
        assertThat(payos.submits).hasSize(1);
        assertThat(payos.keys).containsExactly(p.getId().toString());
        assertThat(payos.submits.get(0).referenceId()).isEqualTo(p.getReferenceId()).hasSize(32);
        assertThat(types(p)).containsExactly(PayoutEventType.CREATED, PayoutEventType.SUBMITTED);

        payos.state = "SUCCEEDED";
        clock.plus(Duration.ofMinutes(3));
        assertThat(service.reconcileDue()).isEqualTo(1);
        Payout done = service.get(p.getId());
        assertThat(done.getStatus()).isEqualTo(PayoutStatus.SUCCEEDED);
        assertThat(done.getCompletedAt()).isNotNull();
        assertThat(done.getToAccountName()).isEqualTo("NGUYEN VAN A");
        assertThat(types(p)).endsWith(PayoutEventType.STATUS_SYNCED);
    }

    @Test
    void rejectedMeansFailedAndAllowsNewPayoutForSameSource() {
        payos.reject = true;
        Payout p = service.create(cmd("task-2"), "admin:u1");
        assertThat(p.getStatus()).isEqualTo(PayoutStatus.FAILED);
        assertThat(p.getErrorCode()).isEqualTo("231");
        assertThat(types(p)).containsExactly(PayoutEventType.CREATED, PayoutEventType.SUBMIT_REJECTED);

        payos.reject = false;
        assertThat(service.create(cmd("task-2"), "admin:u1").getStatus()).isEqualTo(PayoutStatus.PROCESSING);
    }

    @Test
    void duplicateSourceBlockedWhileActive() {
        service.create(cmd("task-3"), "admin:u1");
        assertThatThrownBy(() -> service.create(cmd("task-3"), "admin:u1"))
                .isInstanceOf(InvalidPaymentStateException.class);
        assertThat(payos.submits).hasSize(1);
    }

    @Test
    void unknownResultStaysPendingAndReconcileFindsItWithoutResending() {
        payos.unavailableAfterAccept = true; // PayOS nhận nhưng phản hồi bị mất
        Payout p = service.create(cmd("task-4"), "admin:u1");
        assertThat(p.getStatus()).isEqualTo(PayoutStatus.PENDING);
        assertThat(types(p)).containsExactly(PayoutEventType.CREATED, PayoutEventType.SUBMIT_UNKNOWN);

        payos.unavailableAfterAccept = false;
        clock.plus(Duration.ofMinutes(3));
        service.reconcileDue();
        assertThat(service.get(p.getId()).getStatus()).isEqualTo(PayoutStatus.PROCESSING);
        assertThat(payos.remote).hasSize(1);
        assertThat(payos.submits).hasSize(1); // không gửi lại vì PayOS đã có
    }

    @Test
    void neverReachedPayosIsResentWithSameKeyUntilMaxAttempts() {
        payos.down = true;
        Payout p = service.create(cmd(null), "admin:u1");
        for (int i = 0; i < 5; i++) {
            clock.plus(Duration.ofMinutes(3));
            service.reconcileDue();
        }
        Payout after = service.get(p.getId());
        assertThat(after.getStatus()).isEqualTo(PayoutStatus.PENDING);
        assertThat(after.getSubmitAttempts()).isEqualTo(3);
        assertThat(payos.keys).hasSize(3).containsOnly(p.getId().toString());

        payos.down = false;
        clock.plus(Duration.ofMinutes(3));
        service.reconcileDue();
        assertThat(service.get(p.getId()).getSubmitAttempts()).isEqualTo(3); // không tự gửi lần 4
        assertThat(service.sync(p.getId(), "admin:u1").getStatus()).isEqualTo(PayoutStatus.PENDING);
    }

    @Test
    void lookupUnavailableNeverResendsBlindly() {
        payos.down = true;
        Payout p = service.create(cmd(null), "admin:u1");
        payos.down = false;
        payos.lookupDown = true;
        clock.plus(Duration.ofMinutes(3));
        service.reconcileDue();
        assertThat(payos.keys).hasSize(1);
        assertThat(types(p)).endsWith(PayoutEventType.SYNC_FAILED);
    }

    @Test
    void reversedAfterSucceeded() {
        Payout p = service.create(cmd("task-5"), "admin:u1");
        payos.state = "SUCCEEDED";
        service.sync(p.getId(), "admin:u1");
        payos.state = "REVERSED";
        assertThat(service.sync(p.getId(), "admin:u1").getStatus()).isEqualTo(PayoutStatus.REVERSED);
        payos.state = "SUCCEEDED";
        assertThat(service.sync(p.getId(), "admin:u1").getStatus()).isEqualTo(PayoutStatus.REVERSED);
    }

    @Test
    void validationAndNotConfigured() {
        assertThatThrownBy(() -> service.create(new CreatePayoutCommand(1_000, "x", "970415", "0123456789",
                null, null, null, null), "a")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(new CreatePayoutCommand(60_000_000, "x", "970415", "0123456789",
                null, null, null, null), "a")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(new CreatePayoutCommand(5_000, "Chi trả có dấu", "970415",
                "0123456789", null, null, null, null), "a")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(new CreatePayoutCommand(5_000, "ok", "9704", "0123456789",
                null, null, null, null), "a")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(new CreatePayoutCommand(5_000, "ok", "970415", "0123456789",
                null, "CAMPAIGN_TASK", null, null), "a")).isInstanceOf(IllegalArgumentException.class);

        PayoutService off = new PayoutService(repo, events, PayosPayoutGatewayPort.NOT_CONFIGURED, new DirectTx(),
                clock, 2_000, 50_000_000, 3, Duration.ofMinutes(2), Duration.ofMinutes(2), 50);
        assertThatThrownBy(() -> off.create(cmd(null), "a")).isInstanceOf(PayoutNotConfiguredException.class);
        assertThat(off.reconcileDue()).isZero();
        assertThat(repo.rows).isEmpty();
    }

    @Test
    void amountBoundariesAreInclusive() {
        assertThat(service.create(new CreatePayoutCommand(2_000, "min", "970415", "0123456789", null, null, null,
                null), "a").getAmount()).isEqualTo(2_000);
        assertThat(service.create(new CreatePayoutCommand(50_000_000, "max", "970415", "0123456789", null, null,
                null, null), "a").getAmount()).isEqualTo(50_000_000);
        for (long bad : new long[] {1_999, 50_000_001, 0, -1}) {
            assertThatThrownBy(() -> service.create(new CreatePayoutCommand(bad, "x", "970415", "0123456789", null,
                    null, null, null), "a")).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(repo.rows).hasSize(2);
    }

    @Test
    void duplicateSourceIsRejectedBeforeGuardRunsAndCancelledReleasesSource() {
        service.create(cmd("inv-9"), "business:u1");
        int[] runs = {0};
        assertThatThrownBy(() -> service.create(cmd("inv-9"), "business:u1", () -> runs[0]++))
                .isInstanceOf(InvalidPaymentStateException.class);
        assertThat(runs[0]).isZero();

        // Lệnh PENDING (chưa rõ kết quả) vẫn giữ nguồn → không tạo lệnh thứ hai
        payos.unavailableAfterAccept = true;
        service.create(cmd("inv-10"), "business:u1");
        payos.unavailableAfterAccept = false;
        assertThatThrownBy(() -> service.create(cmd("inv-10"), "business:u1"))
                .isInstanceOf(InvalidPaymentStateException.class);

        payos.state = "CANCELLED";
        Payout first = repo.rows.values().stream().filter(p -> "inv-9".equals(p.getSourceId())).findFirst()
                .orElseThrow();
        assertThat(service.sync(first.getId(), "admin:u1").getStatus()).isEqualTo(PayoutStatus.CANCELLED);
        payos.state = "PROCESSING";
        assertThat(service.create(cmd("inv-9"), "business:u1").getStatus()).isEqualTo(PayoutStatus.PROCESSING);
    }

    @Test
    void reversedPayoutReleasesSourceButSucceededStillBlocks() {
        Payout first = service.create(cmd("inv-r"), "business:u1");
        payos.state = "SUCCEEDED";
        assertThat(service.sync(first.getId(), "admin:u1").getStatus()).isEqualTo(PayoutStatus.SUCCEEDED);
        assertThatThrownBy(() -> service.create(cmd("inv-r"), "business:u1"))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("bị trả lại");

        payos.state = "REVERSED"; // ngân hàng trả lại → coi như thất bại
        assertThat(service.sync(first.getId(), "admin:u1").getStatus()).isEqualTo(PayoutStatus.REVERSED);
        payos.state = "PROCESSING";
        Payout second = service.create(cmd("inv-r"), "business:u1");
        assertThat(second.getId()).isNotEqualTo(first.getId());
        assertThat(second.getStatus()).isEqualTo(PayoutStatus.PROCESSING);
    }

    @Test
    void onlyFailedCancelledReversedReleaseFunds() {
        assertThat(java.util.Arrays.stream(PayoutStatus.values()).filter(PayoutStatus::releasesFunds))
                .containsExactlyInAnyOrder(PayoutStatus.FAILED, PayoutStatus.CANCELLED, PayoutStatus.REVERSED);
    }

    @Test
    void platformFeeIsStoredButNotSentToPayos() {
        Payout p = service.create(new CreatePayoutCommand(27_000, "KOCSYNC X", "970415", "0123456789",
                List.of("koc_campaign_fee"), "CAMPAIGN_INVITATION", "inv-fee", UUID.randomUUID(), 3_000), "b");
        assertThat(p.getAmount()).isEqualTo(27_000);
        assertThat(p.getPlatformFee()).isEqualTo(3_000);
        assertThat(p.budgetAmount()).isEqualTo(30_000);
        assertThat(payos.submits).singleElement().satisfies(r -> assertThat(r.amount()).isEqualTo(27_000));
    }

    // ------------------------------------------------------------------------------------------

    private List<PayoutEventType> types(Payout p) {
        return events.findByPayoutId(p.getId()).stream().map(PayoutEvent::eventType).toList();
    }

    static final class FakeGateway implements PayosPayoutGatewayPort {
        final List<PayoutRequest> submits = new ArrayList<>();
        final List<String> keys = new ArrayList<>();
        final Map<String, PayoutRequest> remote = new HashMap<>();
        String state = "PROCESSING";
        boolean reject;
        boolean down;
        boolean lookupDown;
        boolean unavailableAfterAccept;

        @Override public boolean isConfigured() { return true; }

        @Override
        public Payout.Remote submit(PayoutRequest r, String key) {
            keys.add(key);
            if (down) throw new PayosUnavailableException("timeout", null);
            if (reject) throw new PayosRejectedException("231", "Số dư không đủ");
            submits.add(r);
            remote.put(r.referenceId(), r);
            if (unavailableAfterAccept) throw new PayosUnavailableException("read timeout", null);
            return remoteOf(r);
        }

        @Override
        public Payout.Remote get(String id) {
            return remoteOf(remote.values().stream().filter(r -> ("po-" + r.referenceId()).equals(id)).findFirst()
                    .orElseThrow());
        }

        @Override
        public Optional<Payout.Remote> findByReferenceId(String ref) {
            if (lookupDown) throw new PayosUnavailableException("timeout", null);
            return Optional.ofNullable(remote.get(ref)).map(this::remoteOf);
        }

        @Override public Map<String, Object> balance() { return Map.of("balance", 1); }

        private Payout.Remote remoteOf(PayoutRequest r) {
            return new Payout.Remote("po-" + r.referenceId(), r.referenceId(), "PROCESSING", state, "NGUYEN VAN A",
                    "SUCCEEDED".equals(state) ? "FT123" : null, null, null, "{}");
        }
    }

    static final class FakeRepo implements PayoutRepositoryPort {
        final Map<UUID, Payout> rows = new HashMap<>();

        @Override public Payout save(Payout p) { rows.put(p.getId(), p); return p; }
        @Override public Optional<Payout> findById(UUID id) { return Optional.ofNullable(rows.get(id)); }
        @Override public Optional<Payout> findByIdForUpdate(UUID id) { return findById(id); }

        @Override
        public boolean existsActiveBySource(String type, String sid) {
            return rows.values().stream().anyMatch(p -> type.equals(p.getSourceType()) && sid.equals(p.getSourceId())
                    && !p.getStatus().releasesFunds());
        }

        @Override
        public List<Payout> findDueForReconcile(Instant attemptBefore, Instant syncBefore, int limit) {
            return rows.values().stream().filter(p ->
                    (p.getStatus() == PayoutStatus.PENDING
                            && (p.getLastAttemptAt() == null || p.getLastAttemptAt().isBefore(attemptBefore)))
                            || (p.getStatus() == PayoutStatus.PROCESSING
                            && (p.getLastSyncedAt() == null || p.getLastSyncedAt().isBefore(syncBefore))))
                    .sorted(Comparator.comparing(Payout::getCreatedAt)).limit(limit).toList();
        }

        @Override
        public List<Payout> findRecent(PayoutStatus status, int limit) {
            return rows.values().stream().filter(p -> status == null || p.getStatus() == status).limit(limit).toList();
        }

        @Override
        public List<Payout> findAllBySource(String type, java.util.Collection<String> ids) {
            return rows.values().stream().filter(p -> type.equals(p.getSourceType()) && ids.contains(p.getSourceId()))
                    .toList();
        }

        @Override
        public List<Payout> findAllBySourceFamily(String type, String base) {
            return rows.values().stream().filter(p -> type.equals(p.getSourceType()) && p.getSourceId() != null
                    && (p.getSourceId().equals(base) || p.getSourceId().startsWith(base + ":"))).toList();
        }

        @Override
        public List<Payout> findBySource(String type, java.util.Collection<String> ids, PayoutStatus status) {
            return rows.values().stream().filter(p -> type.equals(p.getSourceType()) && ids.contains(p.getSourceId())
                    && p.getStatus() == status).toList();
        }

        @Override
        public List<Payout> findByRecipientKoc(UUID kocId) {
            return rows.values().stream().filter(p -> kocId.equals(p.getRecipientKocId())).toList();
        }
    }

    static final class FakeEvents implements PayoutEventLogPort {
        final List<PayoutEvent> all = new ArrayList<>();
        @Override public void append(PayoutEvent e) { all.add(e); }
        @Override public List<PayoutEvent> findByPayoutId(UUID id) {
            return all.stream().filter(e -> e.payoutId().equals(id)).toList();
        }
    }

    static final class DirectTx implements TransactionRunner {
        @Override public <T> T inTransaction(Supplier<T> work) { return work.get(); }
    }

    static final class MutableClock extends Clock {
        private Instant now;
        MutableClock(Instant now) { this.now = now; }
        void plus(Duration d) { now = now.plus(d); }
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
