package com.influencer.payment.core.application.service;

import com.influencer.payment.core.application.port.out.TransactionRunner;
import com.influencer.payment.core.application.port.out.ViewCompensationLedger;
import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;
import com.influencer.payment.core.domain.model.ViewCompensation;
import com.influencer.payment.core.domain.model.ViewCompensation.Agreement;
import com.influencer.payment.core.domain.model.ViewCompensation.HistoricalPost;
import com.influencer.payment.core.domain.model.ViewCompensation.Policy;
import com.influencer.payment.core.domain.model.ViewCompensation.Post;
import com.influencer.payment.core.domain.model.ViewCompensation.Snapshot;
import com.influencer.payment.core.domain.model.ViewCompensation.Status;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ViewCompensationServiceTest {
    private static final Instant SIGNED = Instant.parse("2026-12-01T10:00:00Z");
    private static final Duration AGE = Duration.ofDays(2);
    private static final Policy POLICY = new Policy("test-v1", 5, new BigDecimal("50"), new BigDecimal("150"),
            BigDecimal.TEN, Duration.ofDays(30), 6, AGE, Duration.ofHours(2));

    private final UUID task = UUID.randomUUID();
    private final UUID koc = UUID.randomUUID();
    private final Post post = new Post(UUID.randomUUID(), task, koc, "YOUTUBE", SIGNED.plus(Duration.ofDays(1)));
    private final Instant deadline = post.publishedAt().plus(AGE);
    private final MutableClock clock = new MutableClock(SIGNED);
    private final FakeLedger ledger = new FakeLedger();
    private Policy active = POLICY;
    private final ViewCompensationService service = new ViewCompensationService(ledger, new DirectTx(),
            () -> active, clock);

    @Test
    void decideOnlyWhenAwaitingModeratorAndWrapsDomainError() {
        service.reserve(agreement(), history());
        UUID moderator = UUID.randomUUID();
        assertThatThrownBy(() -> service.decide(task, moderator, true))
                .isInstanceOf(InvalidPaymentStateException.class); // RESERVED
        clock.set(deadline);
        service.complete(task, post);
        assertThatThrownBy(() -> service.decide(task, moderator, false))
                .isInstanceOf(InvalidPaymentStateException.class); // AWAITING_CUTOFF
        int updates = ledger.updates;

        service.closeViews(task, List.of(), true);
        assertThatThrownBy(() -> service.decide(task, moderator, true))
                .isInstanceOf(InvalidPaymentStateException.class); // PENDING nhưng chưa có cutoff
        var hold = service.closeViews(task, List.of(snapshot(75, deadline)), false);
        assertThat(hold.status()).isEqualTo(Status.AWAITING_MODERATOR);
        assertThat(ledger.updates).isEqualTo(updates + 2);

        var decided = service.decide(task, moderator, true);
        assertThat(decided.status()).isEqualTo(Status.SETTLED);
        assertThat(service.get(task)).isEqualTo(decided);
        int afterDecision = ledger.updates;
        // Lặp lại cùng quyết định: idempotent, không ghi lại
        assertThat(service.decide(task, moderator, true)).isEqualTo(decided);
        assertThat(ledger.updates).isEqualTo(afterDecision);
        // Đổi quyết định sau khi đã chốt: bị chặn
        assertThatThrownBy(() -> service.decide(task, moderator, false))
                .isInstanceOf(InvalidPaymentStateException.class);
        assertThat(service.get(task)).isEqualTo(decided);
    }

    @Test
    void decideOnSettledUnflaggedTaskIsRejected() {
        service.reserve(agreement(), history());
        clock.set(deadline);
        service.complete(task, post);
        var settled = service.closeViews(task, List.of(snapshot(75, deadline)), false);
        assertThat(settled.status()).isEqualTo(Status.SETTLED);
        assertThatThrownBy(() -> service.decide(task, UUID.randomUUID(), true))
                .isInstanceOf(InvalidPaymentStateException.class);
        assertThat(service.get(task)).isEqualTo(settled);
    }

    @Test
    void unknownTaskIsNotFound() {
        assertThatThrownBy(() -> service.decide(task, UUID.randomUUID(), true))
                .isInstanceOf(ViewCompensationService.NotFound.class);
        assertThatThrownBy(() -> service.get(task)).isInstanceOf(ViewCompensationService.NotFound.class);
        assertThat(service.settledByTasks(List.of())).isEmpty();
    }

    @Test
    void reserveIsIdempotentButRejectsChangedAgreementOrSilentPolicyChange() {
        var first = service.reserve(agreement(), history());
        assertThat(service.reserve(agreement(), history())).isEqualTo(first);
        assertThatThrownBy(() -> service.reserve(new Agreement(task, koc, "youtube", new BigDecimal("300"),
                new BigDecimal("50")), history())).isInstanceOf(InvalidPaymentStateException.class);

        // Cùng version nhưng đổi tham số → chặn với task mới
        active = new Policy("test-v1", 5, new BigDecimal("40"), new BigDecimal("150"), BigDecimal.TEN,
                Duration.ofDays(30), 6, AGE, Duration.ofHours(2));
        UUID other = UUID.randomUUID();
        assertThatThrownBy(() -> service.reserve(new Agreement(other, koc, "youtube", new BigDecimal("206.74"),
                new BigDecimal("50")), history())).isInstanceOf(InvalidPaymentStateException.class);
        assertThat(ledger.rows).doesNotContainKey(other);
    }

    @Test
    void settledStatsHideViewsOfInvalidatedCutoff() {
        service.reserve(agreement(), history());
        clock.set(deadline);
        service.complete(task, post);
        service.closeViews(task, List.of(snapshot(75, deadline)), true);
        service.decide(task, UUID.randomUUID(), false);
        assertThat(service.settledByTasks(List.of(task, UUID.randomUUID()))).singleElement().satisfies(s -> {
            assertThat(s.views()).isNull();
            assertThat(s.measuredAt()).isNull();
            assertThat(s.gross()).isEqualByComparingTo("51"); // chỉ phần sàn khi hoàn thành
        });
    }

    // ------------------------------------------------------------------------------------------

    private Agreement agreement() {
        return new Agreement(task, koc, "youtube", new BigDecimal("206.74"), new BigDecimal("50"));
    }

    private List<HistoricalPost> history() {
        return IntStream.range(0, 5).mapToObj(i -> {
            Post p = new Post(UUID.randomUUID(), UUID.randomUUID(), koc, "YOUTUBE",
                    SIGNED.minus(Duration.ofDays(3L + i)));
            return new HistoricalPost(p, true, List.of(new Snapshot(UUID.randomUUID(), p.id(), 100L,
                    p.publishedAt().plus(AGE), true)));
        }).toList();
    }

    private Snapshot snapshot(long views, Instant at) {
        return new Snapshot(UUID.randomUUID(), post.id(), views, at, true);
    }

    private static final class FakeLedger implements ViewCompensationLedger {
        final Map<String, Policy> policies = new HashMap<>();
        final Map<UUID, ViewCompensation> rows = new HashMap<>();
        int updates;

        @Override
        public Policy registerPolicy(Policy policy) {
            return policies.computeIfAbsent(policy.version(), v -> policy);
        }

        @Override
        public void insertIfAbsent(ViewCompensation simulation) {
            rows.putIfAbsent(simulation.agreement().taskId(), simulation);
        }

        @Override
        public Optional<ViewCompensation> find(UUID taskId) {
            return Optional.ofNullable(rows.get(taskId));
        }

        @Override
        public List<ViewCompensation> findByTasks(List<UUID> taskIds) {
            List<ViewCompensation> out = new ArrayList<>();
            taskIds.forEach(id -> find(id).ifPresent(out::add));
            return out;
        }

        @Override
        public Optional<ViewCompensation> lock(UUID taskId) {
            return find(taskId);
        }

        @Override
        public void update(ViewCompensation simulation) {
            updates++;
            rows.put(simulation.agreement().taskId(), simulation);
        }
    }

    private static final class DirectTx implements TransactionRunner {
        @Override
        public <T> T inTransaction(Supplier<T> work) {
            return work.get();
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void set(Instant instant) {
            now = instant;
        }

        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
