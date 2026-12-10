package com.influencer.payment.core.domain.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

public record ViewCompensation(Agreement agreement, Policy policy, Baseline baseline, BigDecimal taskFee,
                               Instant lockedAt, BigDecimal held, Post post, Posting completion,
                               Cutoff cutoff, Instant cutoffDeadline, Review review,
                               Decision decision, Settlement settlement) {

    public enum Status { RESERVED, AWAITING_CUTOFF, AWAITING_RECONCILIATION, AWAITING_MODERATOR, SETTLED }
    public enum Branch { VIEWS, FIXED }
    public enum BaselineSource { CONFIRMED_POST_HISTORY }
    public enum Review { NONE, PENDING, VALID, INVALID }

    public static ViewCompensation reserve(Agreement agreement, Policy policy, List<HistoricalPost> history,
                                           Instant now) {
        BigDecimal taskFee = agreement.agreedFee().multiply(agreement.taskPercent()).movePointLeft(2);
        Baseline baseline = selectBaseline(agreement, policy, history, now, taskFee);
        BigDecimal reserve = baseline.branch() == Branch.VIEWS
                ? percentOf(taskFee, policy.ceilingPercent()) : taskFee;
        return new ViewCompensation(agreement, policy, baseline, taskFee, now,
                reserve.setScale(0, RoundingMode.CEILING), null, null, null, null, Review.NONE, null, null);
    }

    public Status status() {
        if (settlement != null) {
            return Status.SETTLED;
        }
        if (post == null) {
            return Status.RESERVED;
        }
        if (cutoff != null) {
            return Status.AWAITING_MODERATOR;
        }
        return cutoffDeadline == null ? Status.AWAITING_CUTOFF : Status.AWAITING_RECONCILIATION;
    }

    public ViewCompensation complete(Post confirmedPost, Instant now) {
        if (!confirmedPost.belongsTo(agreement) || confirmedPost.publishedAt().isAfter(now)
                || baseline.samples().stream().anyMatch(sample -> sample.postId().equals(confirmedPost.id()))) {
            throw new IllegalArgumentException("Confirmed post does not match the locked task");
        }
        if (post != null) {
            if (!post.equals(confirmedPost)) {
                throw new IllegalStateException("Task already has a locked post");
            }
            return this;
        }
        if (baseline.branch() == Branch.FIXED) {
            Posting fixed = posting(roundDown(taskFee));
            return new ViewCompensation(agreement, policy, baseline, taskFee, lockedAt, held, confirmedPost,
                    fixed, null, null, Review.NONE, null, settlement(fixed, fixed, now));
        }
        Posting floor = posting(roundDown(percentOf(taskFee, policy.floorPercent())));
        return new ViewCompensation(agreement, policy, baseline, taskFee, lockedAt, held, confirmedPost,
                floor, null, null, Review.NONE, null, null);
    }

    public ViewCompensation closeViews(List<Snapshot> snapshots, boolean flagged, Instant now) {
        if (baseline.branch() == Branch.FIXED || settlement != null || cutoff != null) {
            return this;
        }
        if (post == null || now.isBefore(post.publishedAt().plus(policy.cutoffAge()))) {
            throw new IllegalStateException("Task completion and the view cutoff are required");
        }
        Instant deadline = post.publishedAt().plus(policy.cutoffAge());
        Snapshot snapshot = latestSnapshot(post, snapshots, deadline, policy.snapshotTolerance());
        Review nextReview = flagged || review == Review.PENDING ? Review.PENDING : Review.NONE;
        Posting total = snapshot == null ? null : posting(grossForViews(snapshot.views()));
        Cutoff locked = total == null ? null : new Cutoff(snapshot, total, difference(total, completion), now);
        Settlement result = locked == null || nextReview == Review.PENDING ? null : settlement(total, completion, now);
        return new ViewCompensation(agreement, policy, baseline, taskFee, lockedAt, held, post, completion,
                locked, deadline, nextReview, null, result);
    }

    public ViewCompensation decide(UUID moderatorId, boolean valid, Instant now) {
        Review outcome = valid ? Review.VALID : Review.INVALID;
        if (decision != null && review == outcome) {
            return this;
        }
        if (status() != Status.AWAITING_MODERATOR || review != Review.PENDING) {
            throw new IllegalStateException("Task has no locked variable payment awaiting a moderator decision");
        }
        Posting total = valid ? cutoff.total() : completion;
        return new ViewCompensation(agreement, policy, baseline, taskFee, lockedAt, held, post, completion,
                cutoff, cutoffDeadline, outcome, new Decision(moderatorId, now), settlement(total, completion, now));
    }

    private BigDecimal grossForViews(long views) {
        BigDecimal median = baseline.median();
        BigDecimal scaled = taskFee.multiply(BigDecimal.valueOf(views));
        BigDecimal lower = percentOf(taskFee, policy.floorPercent()).multiply(median);
        BigDecimal upper = percentOf(taskFee, policy.ceilingPercent()).multiply(median);
        return scaled.max(lower).min(upper).divide(median, 0, RoundingMode.DOWN);
    }

    private Posting posting(BigDecimal gross) {
        BigDecimal net = roundDown(percentOf(gross, BigDecimal.valueOf(100).subtract(policy.feePercent())));
        return new Posting(gross, gross.subtract(net), net);
    }

    private Settlement settlement(Posting total, Posting previous, Instant now) {
        Posting variable = baseline.branch() == Branch.FIXED ? null : difference(total, previous);
        return new Settlement(total, variable, held.subtract(total.gross()), now);
    }

    private static Posting difference(Posting total, Posting previous) {
        return new Posting(
                total.gross().subtract(previous.gross()),
                total.fee().subtract(previous.fee()),
                total.net().subtract(previous.net()));
    }

    private static Baseline selectBaseline(Agreement agreement, Policy policy, List<HistoricalPost> history,
                                           Instant now, BigDecimal taskFee) {
        Instant earliest = now.minus(policy.historyWindow());
        var seenPosts = new HashSet<UUID>();
        List<Sample> samples = history.stream()
                .filter(HistoricalPost::eligible)
                .filter(item -> !item.post().taskId().equals(agreement.taskId()))
                .filter(item -> item.post().kocId().equals(agreement.kocId())
                        && item.post().platform().equals(agreement.platform()))
                .filter(item -> !item.post().publishedAt().isBefore(earliest)
                        && !item.post().publishedAt().plus(policy.cutoffAge()).isAfter(now))
                .sorted(Comparator.comparing((HistoricalPost item) -> item.post().publishedAt()).reversed()
                        .thenComparing(item -> item.post().id()))
                .map(item -> new Sample(item.post().id(), latestSnapshot(item.post(), item.snapshots(),
                        item.post().publishedAt().plus(policy.cutoffAge()), policy.snapshotTolerance())))
                .filter(sample -> sample.snapshot() != null && seenPosts.add(sample.postId()))
                .limit(policy.maxPosts())
                .toList();
        if (samples.size() < policy.minSamples()) {
            return new Baseline(Branch.FIXED, BaselineSource.CONFIRMED_POST_HISTORY, null, null, samples);
        }
        List<Long> views = samples.stream().map(sample -> sample.snapshot().views()).sorted().toList();
        BigDecimal center = BigDecimal.valueOf(views.get(views.size() / 2));
        BigDecimal median = views.size() % 2 == 0
                ? center.add(BigDecimal.valueOf(views.get(views.size() / 2 - 1))).divide(BigDecimal.TWO)
                : center;
        if (median.signum() == 0) {
            return new Baseline(Branch.FIXED, BaselineSource.CONFIRMED_POST_HISTORY, median, null, samples);
        }
        return new Baseline(Branch.VIEWS, BaselineSource.CONFIRMED_POST_HISTORY, median,
                new UnitRate(taskFee.movePointRight(3), median), samples);
    }

    private static Snapshot latestSnapshot(Post post, List<Snapshot> snapshots, Instant deadline,
                                           Duration tolerance) {
        Instant earliest = deadline.minus(tolerance);
        return snapshots.stream()
                .filter(snapshot -> snapshot.postId().equals(post.id()) && snapshot.eligible())
                .filter(snapshot -> !snapshot.observedAt().isAfter(deadline)
                        && !snapshot.observedAt().isBefore(earliest)
                        && !snapshot.observedAt().isBefore(post.publishedAt()))
                .max(Comparator.comparing(Snapshot::observedAt).thenComparing(Snapshot::id))
                .orElse(null);
    }

    private static BigDecimal percentOf(BigDecimal amount, BigDecimal percent) {
        return amount.multiply(percent).movePointLeft(2);
    }

    private static BigDecimal roundDown(BigDecimal amount) {
        return amount.setScale(0, RoundingMode.DOWN);
    }

    private static String requiredText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value.strip();
    }

    private static BigDecimal nonNegative(BigDecimal value, String field) {
        if (value == null || value.signum() < 0) {
            throw new IllegalArgumentException(field + " must be non-negative");
        }
        return value.stripTrailingZeros();
    }

    public record Agreement(UUID taskId, UUID kocId, String platform, BigDecimal agreedFee, BigDecimal taskPercent) {
        public Agreement {
            Objects.requireNonNull(taskId, "taskId");
            Objects.requireNonNull(kocId, "kocId");
            platform = requiredText(platform, "platform").toUpperCase(Locale.ROOT);
            agreedFee = nonNegative(agreedFee, "agreedFee");
            taskPercent = nonNegative(taskPercent, "taskPercent");
            if (agreedFee.signum() == 0 || taskPercent.signum() == 0 || taskPercent.compareTo(BigDecimal.valueOf(100)) > 0) {
                throw new IllegalArgumentException("A positive fee and a task percentage between 0 and 100 are required");
            }
        }
    }

    public record Policy(String version, int minSamples, BigDecimal floorPercent, BigDecimal ceilingPercent,
                         BigDecimal feePercent, Duration historyWindow, int maxPosts,
                         Duration cutoffAge, Duration snapshotTolerance) {
        public Policy {
            version = requiredText(version, "policy version");
            floorPercent = nonNegative(floorPercent, "floorPercent");
            ceilingPercent = nonNegative(ceilingPercent, "ceilingPercent");
            feePercent = nonNegative(feePercent, "feePercent");
            if (version.length() > 128 || minSamples <= 0 || maxPosts < minSamples
                    || floorPercent.compareTo(ceilingPercent) > 0 || ceilingPercent.signum() == 0
                    || feePercent.compareTo(BigDecimal.valueOf(100)) > 0
                    || historyWindow == null || !historyWindow.isPositive()
                    || cutoffAge == null || !cutoffAge.isPositive()
                    || snapshotTolerance == null || snapshotTolerance.isNegative()) {
                throw new IllegalArgumentException("Compensation policy parameters are incomplete or invalid");
            }
        }
    }

    public record Post(UUID id, UUID taskId, UUID kocId, String platform, Instant publishedAt) {
        public Post {
            Objects.requireNonNull(id, "post id");
            Objects.requireNonNull(taskId, "post taskId");
            Objects.requireNonNull(kocId, "post kocId");
            Objects.requireNonNull(publishedAt, "publishedAt");
            platform = requiredText(platform, "platform").toUpperCase(Locale.ROOT);
        }

        public boolean belongsTo(Agreement agreement) {
            return taskId.equals(agreement.taskId()) && kocId.equals(agreement.kocId())
                    && platform.equals(agreement.platform());
        }
    }

    public record HistoricalPost(Post post, boolean eligible, List<Snapshot> snapshots) {
        public HistoricalPost {
            Objects.requireNonNull(post, "historical post");
            snapshots = List.copyOf(snapshots);
        }
    }

    public record Snapshot(UUID id, UUID postId, Long views, Instant observedAt, boolean eligible) {
        public Snapshot {
            Objects.requireNonNull(id, "snapshot id");
            Objects.requireNonNull(postId, "snapshot postId");
            Objects.requireNonNull(observedAt, "observedAt");
            if (views == null || views < 0) {
                throw new IllegalArgumentException("Snapshot views must be non-negative");
            }
        }
    }

    public record Sample(UUID postId, Snapshot snapshot) {}

    public record Baseline(Branch branch, BaselineSource source, BigDecimal median,
                           UnitRate unitRate, List<Sample> samples) {
        public Baseline {
            samples = List.copyOf(samples);
        }
    }

    public record UnitRate(BigDecimal numerator, BigDecimal denominator) {}

    public record Posting(BigDecimal gross, BigDecimal fee, BigDecimal net) {}

    public record Cutoff(Snapshot snapshot, Posting total, Posting variable, Instant lockedAt) {}

    public record Decision(UUID moderatorId, Instant decidedAt) {}

    public record Settlement(Posting total, Posting variable, BigDecimal refunded, Instant settledAt) {}
}
