package com.influencer.payment.core.domain.model;

import com.influencer.payment.core.domain.model.ViewCompensation.Agreement;
import com.influencer.payment.core.domain.model.ViewCompensation.Branch;
import com.influencer.payment.core.domain.model.ViewCompensation.HistoricalPost;
import com.influencer.payment.core.domain.model.ViewCompensation.Policy;
import com.influencer.payment.core.domain.model.ViewCompensation.Post;
import com.influencer.payment.core.domain.model.ViewCompensation.Snapshot;
import com.influencer.payment.core.domain.model.ViewCompensation.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ViewCompensationTest {
    private static final Instant SIGNED = Instant.parse("2026-12-01T10:00:00Z");
    private static final Duration AGE = Duration.ofDays(2);
    private static final Duration TOLERANCE = Duration.ofHours(2);
    private static final Policy POLICY = new Policy("test-v1", 5, new BigDecimal("50"), new BigDecimal("150"),
            BigDecimal.TEN, Duration.ofDays(30), 6, AGE, TOLERANCE);
    private final UUID task = UUID.randomUUID();
    private final UUID koc = UUID.randomUUID();
    private final Post post = new Post(UUID.randomUUID(), task, koc, "YOUTUBE", SIGNED.plus(Duration.ofDays(1)));
    private final Instant deadline = post.publishedAt().plus(AGE);

    @ParameterizedTest
    @CsvSource({"0, 51", "20, 51", "75, 77", "200, 155"})
    void viewPayoutClampsBeforeRounding(long views, String gross) {
        ViewCompensation result = complete().closeViews(List.of(snapshot(post, views, deadline)), false, deadline);

        assertThat(result.held()).isEqualByComparingTo("156");
        assertThat(result.completion().gross()).isEqualByComparingTo("51");
        assertThat(result.settlement().total().gross()).isEqualByComparingTo(gross);
        assertThat(result.settlement().refunded()).isEqualByComparingTo(new BigDecimal("156").subtract(new BigDecimal(gross)));
    }

    @Test
    void derivesExactRateAndCalculatesFromWeightedAgreement() {
        var result = ViewCompensation.reserve(agreement("200", "50"), POLICY, history(5, 3), SIGNED)
                .complete(post, deadline).closeViews(List.of(snapshot(post, 3, deadline)), false, deadline);

        assertThat(result.taskFee()).isEqualByComparingTo("100");
        assertThat(result.baseline().unitRate().numerator()).isEqualByComparingTo("100000");
        assertThat(result.baseline().unitRate().denominator()).isEqualByComparingTo("3");
        assertThat(result.settlement().total().gross()).isEqualByComparingTo("100");
    }

    @ParameterizedTest
    @CsvSource({"4, 100", "0, 100", "5, 0"})
    void insufficientBaselinePaysFixedOnCompletion(int count, long views) {
        var reserved = ViewCompensation.reserve(agreement("206.74", "50"), POLICY, history(count, views), SIGNED);
        var result = reserved.complete(post, deadline);

        assertThat(reserved.baseline().branch()).isEqualTo(Branch.FIXED);
        assertThat(reserved.baseline().unitRate()).isNull();
        assertThat(reserved.held()).isEqualByComparingTo("104");
        assertThat(result.status()).isEqualTo(Status.SETTLED);
        assertThat(result.completion().gross()).isEqualByComparingTo("103");
        assertThat(result.completion().net()).isEqualByComparingTo("92");
        assertThat(result.completion().fee()).isEqualByComparingTo("11");
        assertThat(result.settlement().variable()).isNull();
        assertThat(result.settlement().refunded()).isEqualByComparingTo("1");
        assertThat(result.closeViews(List.of(snapshot(post, 1000, deadline)), true, deadline)).isSameAs(result);
    }

    @Test
    void selectsRecentEligiblePostsAndOneSameAgeSnapshotPerPost() {
        List<HistoricalPost> evidence = new ArrayList<>(history(5, 100));
        Post recent = historicPost(koc, "YOUTUBE", SIGNED.minus(AGE));
        Instant recentCutoff = recent.publishedAt().plus(AGE);
        Snapshot selected = snapshot(recent, 101, recentCutoff.minus(TOLERANCE));
        evidence.add(new HistoricalPost(recent, true, List.of(
                snapshot(recent, 999, recentCutoff.plusSeconds(1)), selected,
                snapshot(recent, 999, recentCutoff.minus(TOLERANCE).minusSeconds(1)))));
        evidence.add(new HistoricalPost(recent, true, List.of(selected)));
        evidence.add(historical(historicPost(koc, "YOUTUBE", SIGNED.minusSeconds(1)), 999));
        evidence.add(historical(historicPost(koc, "YOUTUBE", SIGNED.minus(Duration.ofDays(31))), 999));
        evidence.add(historical(historicPost(koc, "TIKTOK", recent.publishedAt()), 999));
        evidence.add(historical(historicPost(UUID.randomUUID(), "YOUTUBE", recent.publishedAt()), 999));
        evidence.add(historical(new Post(UUID.randomUUID(), task, koc, "YOUTUBE", recent.publishedAt()), 999));
        var ineligible = historicPost(koc, "YOUTUBE", recent.publishedAt());
        evidence.add(new HistoricalPost(ineligible, false, historical(ineligible, 999).snapshots()));
        var seventh = historicPost(koc, "YOUTUBE", SIGNED.minus(Duration.ofDays(12)));
        evidence.add(historical(seventh, 999));

        var result = ViewCompensation.reserve(agreement("206.74", "50"), POLICY, evidence, SIGNED);

        assertThat(result.baseline().branch()).isEqualTo(Branch.VIEWS);
        assertThat(result.baseline().samples()).hasSize(6)
                .extracting(ViewCompensation.Sample::postId).contains(recent.id()).doesNotContain(seventh.id());
        assertThat(result.baseline().samples().getFirst().snapshot()).isEqualTo(selected);
        assertThat(result.baseline().median()).isEqualByComparingTo("100");
    }

    @Test
    void medianOfEvenSampleCountRetainsHalfView() {
        List<HistoricalPost> evidence = new ArrayList<>(history(3, 100));
        evidence.addAll(history(3, 101));

        var result = ViewCompensation.reserve(agreement("206.74", "50"), POLICY, evidence, SIGNED);

        assertThat(result.baseline().median()).isEqualByComparingTo("100.5");
    }

    @Test
    void feesUseCumulativeNetAcrossBothPostings() {
        var result = complete().closeViews(List.of(snapshot(post, 75, deadline)), false, deadline);

        assertThat(result.completion().net()).isEqualByComparingTo("45");
        assertThat(result.completion().fee()).isEqualByComparingTo("6");
        assertThat(result.settlement().total().net()).isEqualByComparingTo("69");
        assertThat(result.settlement().total().fee()).isEqualByComparingTo("8");
        assertThat(result.settlement().variable().gross()).isEqualByComparingTo("26");
        assertThat(result.settlement().variable().net()).isEqualByComparingTo("24");
        assertThat(result.settlement().variable().fee()).isEqualByComparingTo("2");
        assertThat(result.settlement().refunded()).isEqualByComparingTo("79");
    }

    @Test
    void lateOrInvalidSnapshotsCannotResolveReconciliation() {
        var complete = complete();
        Snapshot afterDeadline = snapshot(post, 1000, deadline.plusSeconds(1));
        Snapshot wrongPost = snapshot(historicPost(koc, "YOUTUBE", post.publishedAt()), 1000, deadline);
        Snapshot invalid = new Snapshot(UUID.randomUUID(), post.id(), 1000L, deadline, false);
        Snapshot tooOld = snapshot(post, 1000, deadline.minus(TOLERANCE).minusSeconds(1));

        assertThatThrownBy(() -> complete.closeViews(List.of(), false, deadline.minusSeconds(1)))
                .isInstanceOf(IllegalStateException.class);
        var waiting = complete.closeViews(List.of(afterDeadline, wrongPost, invalid, tooOld), false,
                deadline.plusSeconds(10));
        assertThat(waiting.status()).isEqualTo(Status.AWAITING_RECONCILIATION);
        assertThat(waiting.settlement()).isNull();
        assertThat(waiting.cutoffDeadline()).isEqualTo(deadline);

        Snapshot older = snapshot(post, 30, deadline.minusSeconds(1));
        Snapshot latest = snapshot(post, 75, deadline);
        var resolved = waiting.closeViews(List.of(latest, older, afterDeadline), false, deadline.plusSeconds(30));
        assertThat(resolved.cutoff().snapshot()).isEqualTo(latest);
        assertThat(resolved.cutoff().lockedAt()).isEqualTo(deadline.plusSeconds(30));
        assertThat(resolved.status()).isEqualTo(Status.SETTLED);
    }

    @ParameterizedTest
    @CsvSource({"true, 26, 79", "false, 0, 105"})
    void moderatorDecidesAgainstLockedViews(boolean valid, String variable, String refund) {
        var waiting = complete().closeViews(List.of(), true, deadline);
        var hold = waiting.closeViews(List.of(snapshot(post, 75, deadline)), false, deadline.plusSeconds(1));
        assertThat(hold.status()).isEqualTo(Status.AWAITING_MODERATOR);
        assertThat(hold.settlement()).isNull();
        assertThat(hold.cutoff().variable().gross()).isEqualByComparingTo("26");
        assertThat(hold.closeViews(List.of(snapshot(post, 200, deadline)), false, deadline.plusSeconds(2))).isSameAs(hold);

        UUID moderator = UUID.randomUUID();
        var result = hold.decide(moderator, valid, deadline.plusSeconds(5));
        assertThat(result.decision().moderatorId()).isEqualTo(moderator);
        assertThat(result.settlement().variable().gross()).isEqualByComparingTo(variable);
        assertThat(result.settlement().refunded()).isEqualByComparingTo(refund);
        assertThat(result.decide(moderator, valid, deadline.plusSeconds(10))).isSameAs(result);
        assertThatThrownBy(() -> result.decide(moderator, !valid, deadline.plusSeconds(10)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void completionRequiresTheAgreedTaskKocAndPlatformAndLocksOnePost() {
        var reserved = ViewCompensation.reserve(agreement("206.74", "50"), POLICY, history(5, 100), SIGNED);
        List<Post> mismatches = List.of(historicPost(koc, "YOUTUBE", post.publishedAt()),
                new Post(post.id(), task, UUID.randomUUID(), "YOUTUBE", post.publishedAt()),
                new Post(post.id(), task, koc, "TIKTOK", post.publishedAt()));
        for (Post mismatch : mismatches) {
            assertThatThrownBy(() -> reserved.complete(mismatch, deadline)).isInstanceOf(IllegalArgumentException.class);
        }
        var completed = reserved.complete(post, deadline);
        assertThat(completed.complete(post, deadline)).isSameAs(completed);
        var another = new Post(UUID.randomUUID(), task, koc, "YOUTUBE", post.publishedAt());
        assertThatThrownBy(() -> completed.complete(another, deadline)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void decisionOnlyWhileAwaitingModeratorWithPendingReview() {
        UUID moderator = UUID.randomUUID();
        var reserved = ViewCompensation.reserve(agreement("206.74", "50"), POLICY, history(5, 100), SIGNED);
        var awaitingCutoff = reserved.complete(post, deadline);
        var flaggedNoSnapshot = awaitingCutoff.closeViews(List.of(), true, deadline); // PENDING nhưng chưa có cutoff
        var settledUnflagged = awaitingCutoff.closeViews(List.of(snapshot(post, 75, deadline)), false, deadline);
        var fixed = ViewCompensation.reserve(agreement("206.74", "50"), POLICY, history(4, 100), SIGNED)
                .complete(post, deadline);

        assertThat(reserved.status()).isEqualTo(Status.RESERVED);
        assertThat(awaitingCutoff.status()).isEqualTo(Status.AWAITING_CUTOFF);
        assertThat(flaggedNoSnapshot.status()).isEqualTo(Status.AWAITING_RECONCILIATION);
        assertThat(flaggedNoSnapshot.review()).isEqualTo(ViewCompensation.Review.PENDING);
        assertThat(settledUnflagged.status()).isEqualTo(Status.SETTLED);
        assertThat(fixed.status()).isEqualTo(Status.SETTLED);
        for (ViewCompensation notAwaiting : List.of(reserved, awaitingCutoff, flaggedNoSnapshot, settledUnflagged,
                fixed)) {
            for (boolean valid : new boolean[] {true, false}) {
                assertThatThrownBy(() -> notAwaiting.decide(moderator, valid, deadline.plusSeconds(5)))
                        .isInstanceOf(IllegalStateException.class);
            }
        }
    }

    @Test
    void reviewFlagStaysPendingUntilDecidedEvenIfLaterCloseIsUnflagged() {
        var flagged = complete().closeViews(List.of(), true, deadline);
        var hold = flagged.closeViews(List.of(snapshot(post, 75, deadline)), false, deadline.plusSeconds(1));
        assertThat(hold.review()).isEqualTo(ViewCompensation.Review.PENDING);
        assertThat(hold.settlement()).isNull();
        assertThat(hold.decision()).isNull();
    }

    private ViewCompensation complete() {
        return ViewCompensation.reserve(agreement("206.74", "50"), POLICY, history(5, 100), SIGNED)
                .complete(post, deadline);
    }

    private Agreement agreement(String fee, String weight) {
        return new Agreement(task, koc, "youtube", new BigDecimal(fee), new BigDecimal(weight));
    }

    private List<HistoricalPost> history(int count, long views) {
        return IntStream.range(0, count)
                .mapToObj(i -> historical(historicPost(koc, "YOUTUBE", SIGNED.minus(Duration.ofDays(3L + i))), views))
                .toList();
    }

    private Post historicPost(UUID creator, String platform, Instant publishedAt) {
        return new Post(UUID.randomUUID(), UUID.randomUUID(), creator, platform, publishedAt);
    }

    private static HistoricalPost historical(Post post, long views) {
        return new HistoricalPost(post, true, List.of(snapshot(post, views, post.publishedAt().plus(AGE))));
    }

    private static Snapshot snapshot(Post post, long views, Instant at) {
        return new Snapshot(UUID.randomUUID(), post.id(), views, at, true);
    }
}
