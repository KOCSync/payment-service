package com.influencer.payment.core.application.service;

import com.influencer.payment.core.application.port.out.TransactionRunner;
import com.influencer.payment.core.application.port.out.ViewCompensationLedger;
import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;
import com.influencer.payment.core.domain.model.ViewCompensation;
import com.influencer.payment.core.domain.model.ViewCompensation.Agreement;
import com.influencer.payment.core.domain.model.ViewCompensation.HistoricalPost;
import com.influencer.payment.core.domain.model.ViewCompensation.Policy;
import com.influencer.payment.core.domain.model.ViewCompensation.Post;
import com.influencer.payment.core.domain.model.ViewCompensation.Review;
import com.influencer.payment.core.domain.model.ViewCompensation.Snapshot;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

public class ViewCompensationService {
    private final ViewCompensationLedger ledger;
    private final TransactionRunner transactions;
    private final Supplier<Policy> activePolicy;
    private final Clock clock;

    public ViewCompensationService(ViewCompensationLedger ledger, TransactionRunner transactions,
                                   Supplier<Policy> activePolicy, Clock clock) {
        this.ledger = ledger;
        this.transactions = transactions;
        this.activePolicy = activePolicy;
        this.clock = clock;
    }

    public ViewCompensation reserve(Agreement agreement, List<HistoricalPost> history) {
        return transactions.inTransaction(() -> {
            var existing = ledger.lock(agreement.taskId());
            if (existing.isPresent()) {
                return verifyAgreement(existing.get(), agreement);
            }
            Policy policy = activePolicy.get();
            if (!ledger.registerPolicy(policy).equals(policy)) {
                throw new InvalidPaymentStateException("Compensation policy parameters changed without a new version");
            }
            ledger.insertIfAbsent(ViewCompensation.reserve(agreement, policy, history, clock.instant()));
            return verifyAgreement(locked(agreement.taskId()), agreement);
        });
    }

    public ViewCompensation get(UUID taskId) {
        return ledger.find(taskId).orElseThrow(NotFound::new);
    }

    public List<SettlementStat> settledByTasks(List<UUID> taskIds) {
        if (taskIds.isEmpty()) {
            return List.of();
        }
        return ledger.findByTasks(taskIds).stream()
                .filter(simulation -> simulation.settlement() != null)
                .map(SettlementStat::of)
                .toList();
    }

    public ViewCompensation complete(UUID taskId, Post post) {
        return change(taskId, current -> current.complete(post, clock.instant()));
    }

    public ViewCompensation closeViews(UUID taskId, List<Snapshot> snapshots, boolean flagged) {
        return change(taskId, current -> current.closeViews(snapshots, flagged, clock.instant()));
    }

    public ViewCompensation decide(UUID taskId, UUID moderatorId, boolean valid) {
        return change(taskId, current -> current.decide(moderatorId, valid, clock.instant()));
    }

    private ViewCompensation change(UUID taskId, UnaryOperator<ViewCompensation> transition) {
        return transactions.inTransaction(() -> {
            ViewCompensation current = locked(taskId);
            ViewCompensation updated;
            try {
                updated = transition.apply(current);
            } catch (IllegalStateException e) {
                throw new InvalidPaymentStateException(e.getMessage(), e);
            }
            if (!updated.equals(current)) {
                ledger.update(updated);
            }
            return updated;
        });
    }

    private ViewCompensation locked(UUID taskId) {
        return ledger.lock(taskId).orElseThrow(NotFound::new);
    }

    private ViewCompensation verifyAgreement(ViewCompensation simulation, Agreement agreement) {
        if (!simulation.agreement().equals(agreement)) {
            throw new InvalidPaymentStateException("Task compensation agreement is already locked");
        }
        return simulation;
    }

    public record SettlementStat(UUID taskId, BigDecimal gross, Long views, Instant measuredAt) {
        private static SettlementStat of(ViewCompensation simulation) {
            var cutoff = simulation.review() == Review.INVALID ? null : simulation.cutoff();
            return new SettlementStat(simulation.agreement().taskId(), simulation.settlement().total().gross(),
                    cutoff == null ? null : cutoff.snapshot().views(),
                    cutoff == null ? null : cutoff.snapshot().observedAt());
        }
    }

    public static class NotFound extends RuntimeException {
        public NotFound() {
            super("Simulated task compensation was not found");
        }
    }
}
