package com.influencer.payment.core.application.service;

import com.influencer.payment.core.application.port.out.BusinessPayoutAccountRepositoryPort;
import com.influencer.payment.core.domain.model.BusinessPayoutAccount;

import com.influencer.payment.core.application.port.in.Actor;
import com.influencer.payment.core.application.port.in.CampaignSettlementUseCase;
import com.influencer.payment.core.application.port.in.CreatePaymentCommand;
import com.influencer.payment.core.application.port.in.CreatePayoutCommand;
import com.influencer.payment.core.application.port.in.PaymentUseCase;
import com.influencer.payment.core.application.port.in.PayosWebhook;
import com.influencer.payment.core.application.port.in.PayoutUseCase;
import com.influencer.payment.core.application.port.out.CampaignGatewayPort;
import com.influencer.payment.core.application.port.out.KocPayoutAccountPort;
import com.influencer.payment.core.application.port.out.PaymentRepositoryPort;
import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;
import com.influencer.payment.core.domain.exception.OperationNotPermittedException;
import com.influencer.payment.core.domain.model.Payment;
import com.influencer.payment.core.domain.model.PaymentEventType;
import com.influencer.payment.core.domain.model.PaymentTransaction;
import com.influencer.payment.core.domain.model.Payout;
import com.influencer.payment.core.domain.model.PayoutEvent;
import com.influencer.payment.core.domain.model.PayoutStatus;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CampaignSettlementServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");
    private static final String TOKEN = "jwt";

    private final UUID businessId = UUID.randomUUID();
    private final UUID campaignId = UUID.randomUUID();
    private final Actor business = new Actor(UUID.randomUUID(), businessId, false);

    private final FakeCampaigns campaigns = new FakeCampaigns();
    private final Map<UUID, KocPayoutAccountPort.PayoutAccount> accounts = new HashMap<>();
    private final FakePaymentRepo paymentRepo = new FakePaymentRepo();
    private final FakePayments payments = new FakePayments(paymentRepo);
    private final FakePayouts payouts = new FakePayouts();
    private final Map<UUID, BusinessPayoutAccount> businessAccounts = new HashMap<>();
    private final CampaignSettlementService service = new CampaignSettlementService(campaigns,
            kocId -> Optional.ofNullable(accounts.get(kocId)), new BusinessPayoutAccountRepositoryPort() {
                @Override
                public Optional<BusinessPayoutAccount> findByBusinessId(UUID id) {
                    return Optional.ofNullable(businessAccounts.get(id));
                }

                @Override
                public BusinessPayoutAccount save(BusinessPayoutAccount account, String actor) {
                    businessAccounts.put(account.getBusinessId(), account);
                    return account;
                }
            }, paymentRepo, payments, payouts,
            Clock.fixed(NOW, ZoneOffset.UTC), "https://app/business/campaigns/{campaignId}");

    private CampaignGatewayPort.InvitationInfo accepted(long fee, String... taskStatuses) {
        UUID ws = UUID.randomUUID();
        var inv = new CampaignGatewayPort.InvitationInfo(UUID.randomUUID(), UUID.randomUUID(), "ACCEPTED", fee, ws);
        campaigns.invitations.add(inv);
        campaigns.tasks.put(ws, java.util.Arrays.stream(taskStatuses)
                .map(st -> new CampaignGatewayPort.TaskInfo(st, null, null)).toList());
        accounts.put(inv.kocId(), new KocPayoutAccountPort.PayoutAccount("970415", "0123456789", "TRAN HA LINH"));
        return inv;
    }

    private void paid(long amount) {
        Payment p = Payment.newPending(paymentRepo.all.size() + 1L, business.userId(), businessId,
                CampaignSettlementUseCase.INVOICE_REFERENCE, campaignId, amount, "KOCSYNC", null, NOW);
        p.markPaid("FT1", NOW, NOW);
        paymentRepo.save(p);
    }

    @Test
    void invoiceIsBudgetMinusPaidAndReusesOpenLink() {
        Payment first = service.createInvoice(campaignId, business, TOKEN);
        assertThat(first.getAmount()).isEqualTo(100_000);
        assertThat(first.getReferenceType()).isEqualTo("CAMPAIGN_INVOICE");
        assertThat(payments.lastCommand.returnUrl()).isEqualTo("https://app/business/campaigns/" + campaignId);
        assertThat(payments.lastCommand.description()).hasSizeLessThanOrEqualTo(25).startsWith("KOCSYNC ");

        assertThat(service.createInvoice(campaignId, business, TOKEN).getId()).isEqualTo(first.getId());

        paid(60_000);
        assertThat(service.createInvoice(campaignId, business, TOKEN).getAmount()).isEqualTo(40_000);
        paid(40_000);
        assertThatThrownBy(() -> service.createInvoice(campaignId, business, TOKEN))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("đủ");
    }

    @Test
    void onlyOwnerBusiness() {
        Actor other = new Actor(UUID.randomUUID(), UUID.randomUUID(), false);
        assertThatThrownBy(() -> service.createInvoice(campaignId, other, TOKEN))
                .isInstanceOf(OperationNotPermittedException.class);
        Actor koc = new Actor(UUID.randomUUID(), null, false);
        assertThatThrownBy(() -> service.summary(campaignId, koc, TOKEN))
                .isInstanceOf(OperationNotPermittedException.class);
    }

    @Test
    void payKocPaysOfferedFeeMinusPlatformFeeOnceWhenAllTasksDone() {
        paid(100_000);
        var inv = accepted(30_000, "DONE", "done");

        Payout p = service.payKoc(campaignId, inv.id(), business, TOKEN);
        // KOC nhận 90%, kinh phí trừ đủ 30.000
        assertThat(p.getAmount()).isEqualTo(27_000);
        assertThat(p.getPlatformFee()).isEqualTo(3_000);
        assertThat(p.getSourceType()).isEqualTo("CAMPAIGN_INVITATION");
        assertThat(p.getSourceId()).isEqualTo(inv.id().toString());
        assertThat(p.getRecipientKocId()).isEqualTo(inv.kocId());
        assertThat(p.getToBin()).isEqualTo("970415");
        assertThat(payouts.guardRuns).isEqualTo(1);

        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.paidAmount()).isEqualTo(100_000);
        assertThat(summary.reservedAmount()).isEqualTo(30_000);
        assertThat(summary.platformFeeAmount()).isEqualTo(3_000);
        assertThat(summary.kocs()).singleElement().satisfies(l -> {
            assertThat(l.amount()).isEqualTo(30_000);
            assertThat(l.netAmount()).isEqualTo(27_000);
            assertThat(l.platformFee()).isEqualTo(3_000);
            assertThat(l.payable()).isFalse();
            assertThat(l.blockReason()).isEqualTo("Đang chuyển tiền");
        });
    }

    @Test
    void blocksUntilTasksDoneAccountAndPaid() {
        var notDone = accepted(10_000, "DONE", "SUBMITTED");
        var noTasks = accepted(10_000);
        var noAccount = accepted(10_000, "DONE");
        accounts.remove(noAccount.kocId());
        var ready = accepted(10_000, "DONE");

        assertThatThrownBy(() -> service.payKoc(campaignId, notDone.id(), business, TOKEN))
                .hasMessageContaining("hoàn thành hết");
        assertThatThrownBy(() -> service.payKoc(campaignId, noTasks.id(), business, TOKEN))
                .hasMessageContaining("chưa có nhiệm vụ");
        assertThatThrownBy(() -> service.payKoc(campaignId, noAccount.id(), business, TOKEN))
                .hasMessageContaining("tài khoản nhận tiền");
        assertThatThrownBy(() -> service.payKoc(campaignId, ready.id(), business, TOKEN))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("chưa được thanh toán");
        assertThat(payouts.created).isEmpty();

        Map<UUID, String> reasons = new HashMap<>();
        service.summary(campaignId, business, TOKEN).kocs().forEach(l -> reasons.put(l.invitationId(), l.blockReason()));
        assertThat(reasons.get(notDone.id())).contains("1/2");
        assertThat(reasons.get(noTasks.id())).contains("chưa có nhiệm vụ");
        assertThat(reasons.get(noAccount.id())).contains("tài khoản");
        assertThat(reasons.get(ready.id())).isEqualTo("Chiến dịch chưa được thanh toán");
    }

    @Test
    void neverPaysMoreThanPaidInvoices() {
        paid(50_000);
        var a = accepted(30_000, "DONE");
        var b = accepted(30_000, "DONE");
        service.payKoc(campaignId, a.id(), business, TOKEN);
        assertThatThrownBy(() -> service.payKoc(campaignId, b.id(), business, TOKEN))
                .hasMessageContaining("không đủ");
        assertThat(service.summary(campaignId, business, TOKEN).kocs())
                .filteredOn(l -> l.invitationId().equals(b.id()))
                .singleElement().satisfies(l -> assertThat(l.blockReason()).contains("không đủ"));

        // Lệnh chi của a thất bại → tiền được giải phóng, b trả được.
        payouts.created.get(0).forceStatus(PayoutStatus.FAILED);
        assertThat(service.payKoc(campaignId, b.id(), business, TOKEN).getAmount()).isEqualTo(27_000);
    }

    @Test
    void rejectsInvitationOfAnotherCampaignOrNotAccepted() {
        paid(100_000);
        assertThatThrownBy(() -> service.payKoc(campaignId, UUID.randomUUID(), business, TOKEN))
                .isInstanceOf(OperationNotPermittedException.class);
        var pending = new CampaignGatewayPort.InvitationInfo(UUID.randomUUID(), UUID.randomUUID(), "PENDING", 10_000,
                null);
        campaigns.invitations.add(pending);
        assertThatThrownBy(() -> service.payKoc(campaignId, pending.id(), business, TOKEN))
                .hasMessageContaining("chưa nhận lời mời");
    }

    private CampaignGatewayPort.InvitationInfo weighted(long fee, CampaignGatewayPort.TaskInfo... tasks) {
        campaigns.paymentModel = "TASK_WEIGHTED";
        var inv = accepted(fee);
        campaigns.tasks.put(inv.workspaceId(), List.of(tasks));
        return inv;
    }

    private static CampaignGatewayPort.TaskInfo task(String weight, Integer score) {
        return new CampaignGatewayPort.TaskInfo("DONE", weight == null ? null : new java.math.BigDecimal(weight), score);
    }

    @Test
    void taskWeightedPaysFeeTimesWeightTimesScoreAndFinalizesFirst() {
        paid(100_000);
        // 60% × 10/10 + 40% × 5/10 = 80% của 50.000
        var inv = weighted(50_000, task("60", 10), task("40", 5));
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement().satisfies(l -> {
            assertThat(l.amount()).isEqualTo(40_000);
            assertThat(l.payable()).isTrue();
        });
        Payout p = service.payKoc(campaignId, inv.id(), business, TOKEN);
        assertThat(p.getAmount()).isEqualTo(36_000);
        assertThat(p.getPlatformFee()).isEqualTo(4_000);
        assertThat(campaigns.finalized).containsExactly(inv.workspaceId());
        assertThat(service.summary(campaignId, business, TOKEN).reservedAmount()).isEqualTo(40_000);
    }

    @Test
    void taskWeightedPaysFromScoresAsFinalizedNotAsFirstRead() {
        paid(100_000);
        // Đọc lần đầu: điểm 10. Business chấm lại còn 5 ngay trước khi chốt → phải chi theo bản đã chốt.
        var inv = weighted(50_000, task("100", 10));
        campaigns.afterFinalize.put(inv.workspaceId(), List.of(task("100", 5)));
        Payout p = service.payKoc(campaignId, inv.id(), business, TOKEN);
        assertThat(p.getAmount()).isEqualTo(22_500); // 50% của 50.000 = 25.000, trừ phí 10%
        assertThat(p.getPlatformFee()).isEqualTo(2_500);
        assertThat(campaigns.finalized).containsExactly(inv.workspaceId());
    }

    @Test
    void taskWeightedRefusesWhenFinalizedTasksAreNotReady() {
        paid(100_000);
        // Bản đã chốt có task chưa chấm điểm → không tạo lệnh chi dù lần đọc đầu đã đủ điều kiện.
        var inv = weighted(50_000, task("100", 10));
        campaigns.afterFinalize.put(inv.workspaceId(), List.of(task("100", null)));
        assertThatThrownBy(() -> service.payKoc(campaignId, inv.id(), business, TOKEN))
                .hasMessageContaining("chưa chấm điểm");
        assertThat(payouts.created).isEmpty();
    }

    @Test
    void taskWeightedRoundsDownToWholeDong() {
        assertThat(CampaignSettlementService.payoutAmount(true, 100_001,
                List.of(task("33.33", 7), task("66.67", 9)))).isEqualTo(83_334);
        // Giá cố định: task 50% đã xong → 50% thù lao, bỏ qua điểm
        assertThat(CampaignSettlementService.payoutAmount(false, 100_001, List.of(task("50", 1))))
                .isEqualTo(50_000);
    }

    @Test
    void taskWeightedBlocksUntilScoredAndWeightsTotal100() {
        paid(100_000);
        var unscored = weighted(10_000, task("50", 8), task("50", null));
        var partial = weighted(10_000, task("60", 8), task("30", 8));
        var zero = weighted(10_000, task("100", 0));
        Map<UUID, String> reasons = new HashMap<>();
        service.summary(campaignId, business, TOKEN).kocs().forEach(l -> reasons.put(l.invitationId(), l.blockReason()));
        assertThat(reasons.get(unscored.id())).isEqualTo("Còn 1 nhiệm vụ chưa chấm điểm");
        assertThat(reasons.get(partial.id())).contains("đúng 100%").contains("90%");
        assertThat(reasons.get(zero.id())).contains("bằng 0");
        assertThatThrownBy(() -> service.payKoc(campaignId, unscored.id(), business, TOKEN))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("chưa chấm điểm");
        assertThatThrownBy(() -> service.payKoc(campaignId, partial.id(), business, TOKEN))
                .hasMessageContaining("100%");
        assertThat(campaigns.finalized).isEmpty();
        assertThat(payouts.created).isEmpty();
    }

    @Test
    void taskWeightedPaysDoneTasksOnlyAfterCampaignEndsWhenATaskIsOverdue() {
        paid(100_000);
        // 70% điểm 8 đã xong, 30% KOC bỏ dở (OVERDUE, chưa điểm)
        var inv = weighted(50_000, task("70", 8), new CampaignGatewayPort.TaskInfo("OVERDUE",
                new java.math.BigDecimal("30"), null));
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement()
                .satisfies(l -> assertThat(l.blockReason()).contains("1/2"));
        assertThatThrownBy(() -> service.payKoc(campaignId, inv.id(), business, TOKEN))
                .hasMessageContaining("hoàn thành hết");
        assertThat(campaigns.finalized).isEmpty();

        // Chiến dịch kết thúc: task OVERDUE tính 0% → 70% × 8/10 = 56% của 50.000.
        campaigns.status = "COMPLETED";
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement().satisfies(l -> {
            assertThat(l.amount()).isEqualTo(28_000);
            assertThat(l.payable()).isTrue();
        });
        Payout p = service.payKoc(campaignId, inv.id(), business, TOKEN);
        assertThat(p.getAmount()).isEqualTo(25_200); // 28.000 − phí 10%
        assertThat(campaigns.finalized).containsExactly(inv.workspaceId());
    }

    @Test
    void taskWeightedNeverPaysScoreOfTaskThatIsNotDone() {
        assertThat(CampaignSettlementService.payoutAmount(true, 100_000, List.of(task("50", 10),
                new CampaignGatewayPort.TaskInfo("SUBMITTED", new java.math.BigDecimal("50"), 10))))
                .isEqualTo(50_000);
    }

    @Test
    void taskWeightedDoesNotFinalizeWhenCampaignIsNotFunded() {
        var inv = weighted(50_000, task("100", 10));
        assertThatThrownBy(() -> service.payKoc(campaignId, inv.id(), business, TOKEN))
                .hasMessageContaining("chưa được thanh toán");
        assertThat(campaigns.finalized).isEmpty();
    }

    private CampaignGatewayPort.InvitationInfo fixedWeighted(long fee, CampaignGatewayPort.TaskInfo... tasks) {
        var inv = accepted(fee);
        campaigns.tasks.put(inv.workspaceId(), List.of(tasks));
        return inv;
    }

    private static CampaignGatewayPort.TaskInfo fixedTask(String status, String weight) {
        return new CampaignGatewayPort.TaskInfo(status, new java.math.BigDecimal(weight), null);
    }

    @Test
    void fixedPricePaysWeightOfDoneTasksOnlyAfterAllDoneOrCampaignEnded() {
        paid(100_000);
        var inv = fixedWeighted(50_000, fixedTask("DONE", "60"), fixedTask("OVERDUE", "40"));
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement()
                .satisfies(l -> assertThat(l.blockReason()).contains("1/2"));
        assertThatThrownBy(() -> service.payKoc(campaignId, inv.id(), business, TOKEN))
                .hasMessageContaining("hoàn thành hết");

        // Chiến dịch kết thúc: task chưa xong tính 0%, không cần chấm điểm.
        campaigns.status = "COMPLETED";
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement().satisfies(l -> {
            assertThat(l.amount()).isEqualTo(30_000);
            assertThat(l.payable()).isTrue();
        });
        Payout p = service.payKoc(campaignId, inv.id(), business, TOKEN);
        assertThat(p.getAmount()).isEqualTo(27_000); // 30.000 − phí 10%
        assertThat(campaigns.finalized).containsExactly(inv.workspaceId()); // khoá tỷ lệ
    }

    @Test
    void fixedPriceNeedsWeightsTotal100AndSomethingDone() {
        paid(100_000);
        campaigns.status = "COMPLETED";
        var partial = fixedWeighted(10_000, fixedTask("DONE", "50"), fixedTask("DONE", "30"));
        var nothing = fixedWeighted(10_000, fixedTask("OVERDUE", "100"));
        Map<UUID, String> reasons = new HashMap<>();
        service.summary(campaignId, business, TOKEN).kocs().forEach(l -> reasons.put(l.invitationId(), l.blockReason()));
        assertThat(reasons.get(partial.id())).contains("đúng 100%").contains("80%");
        assertThat(reasons.get(nothing.id())).contains("không hoàn thành nhiệm vụ nào");
        // Không ai đủ điều kiện nhận → hoàn tiền không bị chặn vì KOC
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason())
                .isEqualTo("Chưa khai báo tài khoản nhận hoàn tiền");
    }

    @Test
    void platformFeeIsTenPercentRoundedInFavourOfFee() {
        assertThat(CampaignSettlementService.netAmount(10_000_000)).isEqualTo(9_000_000);
        assertThat(CampaignSettlementService.netAmount(10_001)).isEqualTo(9_000);
        assertThat(CampaignSettlementService.netAmount(0)).isZero();
    }

    @Test
    void refundsLeftoverToBusinessAfterCampaignEndsAndKocsPaid() {
        paid(100_000);
        var a = accepted(30_000, "DONE");
        var b = accepted(20_000, "DONE", "IN_PROGRESS"); // chưa xong → không phải trả

        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).contains("kết thúc");
        campaigns.status = "COMPLETED";
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason())
                .isEqualTo("Còn 1 KOC đủ điều kiện nhận thù lao chưa được thanh toán");

        service.payKoc(campaignId, a.id(), business, TOKEN);
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).contains("đang chuyển");
        payouts.created.get(0).forceStatus(PayoutStatus.SUCCEEDED);

        var summary = service.summary(campaignId, business, TOKEN);
        // 100.000 nạp − 30.000 (27.000 cho KOC + 3.000 phí) = 70.000
        assertThat(summary.refundableAmount()).isEqualTo(70_000);
        assertThat(summary.refundBlockReason()).isEqualTo("Chưa khai báo tài khoản nhận hoàn tiền");
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN)).hasMessageContaining("tài khoản");

        businessAccounts.put(businessId, BusinessPayoutAccount.create(businessId, "970415", "0123456789",
                "Công ty ABC", NOW));
        Payout refund = service.refund(campaignId, business, TOKEN);
        assertThat(refund.getAmount()).isEqualTo(70_000);
        assertThat(refund.getPlatformFee()).isZero();
        assertThat(refund.getSourceType()).isEqualTo("CAMPAIGN_REFUND");
        assertThat(refund.getSourceId()).isEqualTo(campaignId.toString());

        summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refund()).isNotNull();
        assertThat(summary.refundableAmount()).isZero();
        assertThat(summary.refundBlockReason()).isEqualTo("Đang hoàn tiền");
        assertThat(summary.kocs()).filteredOn(l -> l.invitationId().equals(b.id())).singleElement()
                .satisfies(l -> assertThat(l.blockReason()).contains("1/2").contains("không có khoản chi"));
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN))
                .isInstanceOf(InvalidPaymentStateException.class);
    }

    // ------------------------------------------------------------------ fakes

    private final class FakeCampaigns implements CampaignGatewayPort {
        final List<InvitationInfo> invitations = new ArrayList<>();
        final Map<UUID, List<CampaignGatewayPort.TaskInfo>> tasks = new HashMap<>();
        final List<UUID> finalized = new ArrayList<>();
        /** Bản task campaign-service trả về sau khi chốt (mô phỏng Business chấm lại điểm ngay trước lúc chốt). */
        final Map<UUID, List<CampaignGatewayPort.TaskInfo>> afterFinalize = new HashMap<>();
        String paymentModel = "FIXED";
        String status = "ACTIVE";

        @Override
        public CampaignInfo campaign(UUID id, String bearerToken) {
            assertThat(bearerToken).isEqualTo(TOKEN);
            return new CampaignInfo(id, businessId, "CMP-0001", "Kem chong nang", status, 100_000L, paymentModel);
        }

        @Override
        public List<InvitationInfo> invitations(UUID id, String bearerToken) {
            return List.copyOf(invitations);
        }

        @Override
        public List<CampaignGatewayPort.TaskInfo> tasks(UUID workspaceId, String bearerToken) {
            return tasks.getOrDefault(workspaceId, List.of());
        }

        @Override
        public void finalizeScores(UUID workspaceId, String bearerToken) {
            assertThat(bearerToken).isEqualTo(TOKEN);
            finalized.add(workspaceId);
            if (afterFinalize.containsKey(workspaceId)) {
                tasks.put(workspaceId, afterFinalize.get(workspaceId));
            }
        }
    }

    private static final class FakePaymentRepo implements PaymentRepositoryPort {
        final List<Payment> all = new ArrayList<>();

        @Override
        public Payment save(Payment payment) {
            all.removeIf(p -> p.getId().equals(payment.getId()));
            all.add(0, payment);
            return payment;
        }

        @Override public Optional<Payment> findById(UUID id) {
            return all.stream().filter(p -> p.getId().equals(id)).findFirst();
        }
        @Override public Optional<Payment> findByIdForUpdate(UUID id) { return findById(id); }
        @Override public Optional<Payment> findByOrderCodeForUpdate(long orderCode) { return Optional.empty(); }
        @Override public boolean existsByOrderCode(long orderCode) { return false; }
        @Override public List<Payment> findByPayer(UUID payerUserId, int limit) { return List.copyOf(all); }

        @Override
        public List<Payment> findByReference(String referenceType, UUID referenceId) {
            return all.stream().filter(p -> referenceType.equals(p.getReferenceType())
                    && referenceId.equals(p.getReferenceId())).toList();
        }

        @Override
        public List<Payment> lockPaidByReference(String referenceType, UUID referenceId) {
            return findByReference(referenceType, referenceId).stream()
                    .filter(p -> p.getStatus() == com.influencer.payment.core.domain.model.PaymentStatus.PAID).toList();
        }
    }

    private static final class FakePayments implements PaymentUseCase {
        private final FakePaymentRepo repo;
        CreatePaymentCommand lastCommand;

        FakePayments(FakePaymentRepo repo) {
            this.repo = repo;
        }

        @Override
        public Payment create(CreatePaymentCommand c, Actor actor) {
            lastCommand = c;
            Payment p = Payment.newPending(repo.all.size() + 100L, actor.userId(), actor.businessProfileId(),
                    c.referenceType(), c.referenceId(), c.amount(), c.description(), NOW.plus(Duration.ofMinutes(15)),
                    NOW);
            p.attachLink("link", "https://pay.payos.vn/x", "qr", NOW);
            return repo.save(p);
        }

        @Override public Payment get(UUID paymentId, Actor actor) { throw new UnsupportedOperationException(); }
        @Override public List<Payment> listMine(Actor actor) { return List.of(); }
        @Override public List<PaymentTransaction> transactions(UUID id, Actor actor) { return List.of(); }
        @Override public Payment cancel(UUID id, String reason, Actor actor) { throw new UnsupportedOperationException(); }
        @Override public Payment sync(UUID id, Actor actor) { throw new UnsupportedOperationException(); }
        @Override public PaymentEventType handleWebhook(PayosWebhook webhook) { throw new UnsupportedOperationException(); }
        @Override public Payment getInternal(UUID id) { throw new UnsupportedOperationException(); }
    }

    private static final class FakePayouts implements PayoutUseCase {
        final List<MutablePayout> created = new ArrayList<>();
        int guardRuns;

        @Override
        public Payout create(CreatePayoutCommand c, String requestedBy) {
            return create(c, requestedBy, null);
        }

        @Override
        public Payout create(CreatePayoutCommand c, String requestedBy, Runnable guardInTx) {
            boolean active = created.stream().anyMatch(p -> c.sourceId().equals(p.payout.getSourceId())
                    && p.status != PayoutStatus.FAILED && p.status != PayoutStatus.CANCELLED);
            if (active) {
                throw new InvalidPaymentStateException("Đã có lệnh chi");
            }
            if (guardInTx != null) {
                guardRuns++;
                guardInTx.run();
            }
            Payout p = Payout.newPending(c.amount(), c.platformFee(), c.description(), c.toBin(), c.toAccountNumber(),
                    c.category(), c.sourceType(), c.sourceId(), c.recipientKocId(), requestedBy, NOW);
            created.add(new MutablePayout(p));
            return p;
        }

        @Override
        public List<Payout> allBySource(String sourceType, Collection<String> sourceIds) {
            List<Payout> out = new ArrayList<>();
            for (int i = created.size() - 1; i >= 0; i--) {
                MutablePayout m = created.get(i);
                if (sourceType.equals(m.payout.getSourceType()) && sourceIds.contains(m.payout.getSourceId())) {
                    out.add(m.view());
                }
            }
            return out;
        }

        @Override public Payout get(UUID id) { throw new UnsupportedOperationException(); }
        @Override public List<Payout> list(PayoutStatus status, int limit) { return List.of(); }
        @Override public List<Payout> succeededBySource(String t, Collection<String> ids) { return List.of(); }
        @Override public List<Payout> byRecipientKoc(UUID kocId) { return List.of(); }
        @Override public List<PayoutEvent> events(UUID id) { return List.of(); }
        @Override public Payout sync(UUID id, String actor) { throw new UnsupportedOperationException(); }
        @Override public int reconcileDue() { return 0; }
        @Override public Map<String, Object> balance() { return Map.of(); }
    }

    private static final class MutablePayout {
        final Payout payout;
        PayoutStatus status;

        MutablePayout(Payout payout) {
            this.payout = payout;
            this.status = payout.getStatus();
        }

        void forceStatus(PayoutStatus s) {
            status = s;
        }

        Payout view() {
            Payout p = payout;
            return Payout.restore(p.getId(), p.getReferenceId(), p.getAmount(), p.getDescription(), p.getToBin(),
                    p.getToAccountNumber(), p.getCategory(), p.getSourceType(), p.getSourceId(),
                    p.getRecipientKocId(), p.getRequestedBy(), p.getCreatedAt(), status, p.getPayosPayoutId(),
                    p.getPayosApprovalState(), p.getPayosTransactionState(), p.getToAccountName(),
                    p.getBankReference(), p.getErrorCode(), p.getErrorMessage(), p.getSubmitAttempts(),
                    p.getLastAttemptAt(), p.getLastSyncedAt(), p.getCompletedAt(), p.getUpdatedAt())
                    .withPlatformFee(p.getPlatformFee());
        }
    }
}
