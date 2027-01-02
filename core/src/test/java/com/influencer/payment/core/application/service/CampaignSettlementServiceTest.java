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
import com.influencer.payment.core.domain.model.PaymentStatus;
import com.influencer.payment.core.domain.model.PaymentTransaction;
import com.influencer.payment.core.domain.model.Payout;
import com.influencer.payment.core.domain.model.PayoutEvent;
import com.influencer.payment.core.domain.model.PayoutStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.ParameterizedTest;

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
    private static final long MIN_PAYOUT = 2_000;
    private static final long MAX_PAYOUT = 50_000_000;
    private static final Duration UNCLAIMED_AFTER = Duration.ofDays(30);
    private static final Duration KPI_GRACE = Duration.ofDays(10);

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
            Clock.fixed(NOW, ZoneOffset.UTC), "https://app/business/campaigns/{campaignId}", MIN_PAYOUT,
            MAX_PAYOUT, UNCLAIMED_AFTER, KPI_GRACE);

    private CampaignGatewayPort.InvitationInfo accepted(long fee, String... taskStatuses) {
        UUID ws = UUID.randomUUID();
        var inv = new CampaignGatewayPort.InvitationInfo(UUID.randomUUID(), UUID.randomUUID(), "ACCEPTED", fee, ws);
        campaigns.invitations.add(inv);
        campaigns.tasks.put(ws, java.util.Arrays.stream(taskStatuses)
                .map(st -> new CampaignGatewayPort.TaskInfo(st, null, null, null, false)).toList());
        accounts.put(inv.kocId(), new KocPayoutAccountPort.PayoutAccount("970415", "0123456789", "TRAN HA LINH"));
        return inv;
    }

    /** Chi KOC một lệnh (khoản dưới hạn mức một lệnh). */
    private Payout payOne(UUID invitationId) {
        List<Payout> created = service.payKoc(campaignId, invitationId, business, TOKEN);
        assertThat(created).hasSize(1);
        return created.get(0);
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

        Payout p = payOne(inv.id());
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

        assertThatThrownBy(() -> payOne(notDone.id()))
                .hasMessageContaining("hoàn thành hết");
        assertThatThrownBy(() -> payOne(noTasks.id()))
                .hasMessageContaining("chưa có nhiệm vụ");
        assertThatThrownBy(() -> payOne(noAccount.id()))
                .hasMessageContaining("tài khoản nhận tiền");
        assertThatThrownBy(() -> payOne(ready.id()))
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
        payOne(a.id());
        assertThatThrownBy(() -> payOne(b.id()))
                .hasMessageContaining("không đủ");
        assertThat(service.summary(campaignId, business, TOKEN).kocs())
                .filteredOn(l -> l.invitationId().equals(b.id()))
                .singleElement().satisfies(l -> assertThat(l.blockReason()).contains("không đủ"));

        // Lệnh chi của a thất bại → tiền được giải phóng, b trả được.
        payouts.created.get(0).forceStatus(PayoutStatus.FAILED);
        assertThat(payOne(b.id()).getAmount()).isEqualTo(27_000);
    }

    @Test
    void rejectsInvitationOfAnotherCampaignOrNotAccepted() {
        paid(100_000);
        assertThatThrownBy(() -> payOne(UUID.randomUUID()))
                .isInstanceOf(OperationNotPermittedException.class);
        var pending = new CampaignGatewayPort.InvitationInfo(UUID.randomUUID(), UUID.randomUUID(), "PENDING", 10_000,
                null);
        campaigns.invitations.add(pending);
        assertThatThrownBy(() -> payOne(pending.id()))
                .hasMessageContaining("chưa nhận lời mời");
    }

    private CampaignGatewayPort.InvitationInfo weighted(long fee, CampaignGatewayPort.TaskInfo... tasks) {
        campaigns.paymentModel = "TASK_WEIGHTED";
        var inv = accepted(fee);
        campaigns.tasks.put(inv.workspaceId(), List.of(tasks));
        return inv;
    }

    private static CampaignGatewayPort.TaskInfo task(String weight, Integer score) {
        return new CampaignGatewayPort.TaskInfo("DONE", weight == null ? null : new java.math.BigDecimal(weight), score,
                null, false);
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
        Payout p = payOne(inv.id());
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
        Payout p = payOne(inv.id());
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
        assertThatThrownBy(() -> payOne(inv.id()))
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
        assertThatThrownBy(() -> payOne(unscored.id()))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("chưa chấm điểm");
        assertThatThrownBy(() -> payOne(partial.id()))
                .hasMessageContaining("100%");
        assertThat(campaigns.finalized).isEmpty();
        assertThat(payouts.created).isEmpty();
    }

    @Test
    void taskWeightedPaysDoneTasksOnlyAfterCampaignEndsWhenATaskIsOverdue() {
        paid(100_000);
        // 70% điểm 8 đã xong, 30% KOC bỏ dở (OVERDUE, chưa điểm)
        var inv = weighted(50_000, task("70", 8), new CampaignGatewayPort.TaskInfo("OVERDUE",
                new java.math.BigDecimal("30"), null, null, false));
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement()
                .satisfies(l -> assertThat(l.blockReason()).contains("1/2"));
        assertThatThrownBy(() -> payOne(inv.id()))
                .hasMessageContaining("hoàn thành hết");
        assertThat(campaigns.finalized).isEmpty();

        // Chiến dịch kết thúc: task OVERDUE tính 0% → 70% × 8/10 = 56% của 50.000.
        campaigns.status = "COMPLETED";
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement().satisfies(l -> {
            assertThat(l.amount()).isEqualTo(28_000);
            assertThat(l.payable()).isTrue();
        });
        Payout p = payOne(inv.id());
        assertThat(p.getAmount()).isEqualTo(25_200); // 28.000 − phí 10%
        assertThat(campaigns.finalized).containsExactly(inv.workspaceId());
    }

    @Test
    void taskWeightedNeverPaysScoreOfTaskThatIsNotDone() {
        assertThat(CampaignSettlementService.payoutAmount(true, 100_000, List.of(task("50", 10),
                new CampaignGatewayPort.TaskInfo("SUBMITTED", new java.math.BigDecimal("50"), 10, null, false))))
                .isEqualTo(50_000);
    }

    @Test
    void taskWeightedDoesNotFinalizeWhenCampaignIsNotFunded() {
        var inv = weighted(50_000, task("100", 10));
        assertThatThrownBy(() -> payOne(inv.id()))
                .hasMessageContaining("chưa được thanh toán");
        assertThat(campaigns.finalized).isEmpty();
    }

    private CampaignGatewayPort.InvitationInfo fixedWeighted(long fee, CampaignGatewayPort.TaskInfo... tasks) {
        var inv = accepted(fee);
        campaigns.tasks.put(inv.workspaceId(), List.of(tasks));
        return inv;
    }

    private static CampaignGatewayPort.TaskInfo fixedTask(String status, String weight) {
        return new CampaignGatewayPort.TaskInfo(status, new java.math.BigDecimal(weight), null, null, false);
    }

    @Test
    void fixedPricePaysWeightOfDoneTasksOnlyAfterAllDoneOrCampaignEnded() {
        paid(100_000);
        var inv = fixedWeighted(50_000, fixedTask("DONE", "60"), fixedTask("OVERDUE", "40"));
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement()
                .satisfies(l -> assertThat(l.blockReason()).contains("1/2"));
        assertThatThrownBy(() -> payOne(inv.id()))
                .hasMessageContaining("hoàn thành hết");

        // Chiến dịch kết thúc: task chưa xong tính 0%, không cần chấm điểm.
        campaigns.status = "COMPLETED";
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement().satisfies(l -> {
            assertThat(l.amount()).isEqualTo(30_000);
            assertThat(l.payable()).isTrue();
        });
        Payout p = payOne(inv.id());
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
        // Đã kết thúc mà tổng tỷ lệ ≠ 100%: Business còn chỉnh được tỷ lệ → giữ tiền, không để hạ tỷ lệ rồi hoàn hết.
        // KOC không xong task nào thì tỷ lệ nào cũng 0đ → không giữ.
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason())
                .isEqualTo("Còn 1 KOC có tổng tỷ lệ nhiệm vụ chưa đúng 100% — chỉnh tỷ lệ để chốt thù lao trước khi"
                        + " hoàn tiền");
        assertThatThrownBy(() -> payOne(partial.id()))
                .hasMessageContaining("đúng 100%");
        assertThat(campaigns.finalized).isEmpty();

        // Chỉnh đủ 100% → thành nợ KOC (50% + 50% = đủ 10.000)
        campaigns.tasks.put(partial.workspaceId(), List.of(fixedTask("DONE", "50"), fixedTask("DONE", "50")));
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason())
                .isEqualTo("Còn 1 KOC đủ điều kiện nhận thù lao chưa được thanh toán");
        assertThat(payOne(partial.id()).getAmount()).isEqualTo(9_000);
    }

    @Test
    void cancelledCampaignPaysDoneWeightWithoutRequiring100() {
        paid(100_000);
        campaigns.status = "CANCELLED"; // dừng / huỷ: trả theo phần task DONE, không đòi tổng 100%
        var inv = fixedWeighted(10_000, fixedTask("DONE", "50"), fixedTask("DONE", "30"));
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.kocs()).singleElement().satisfies(l -> {
            assertThat(l.amount()).isEqualTo(8_000);
            assertThat(l.payable()).isTrue();
        });
        assertThat(summary.refundBlockReason()).isEqualTo("Còn 1 KOC đủ điều kiện nhận thù lao chưa được thanh toán");
        assertThat(summary.topUpAmount()).isZero();
        assertThat(payOne(inv.id()).getAmount()).isEqualTo(7_200);
    }

    @Test
    void taskWeightedWeightTotal90AfterCompletedHoldsMoneyUntilFixed() {
        paid(100_000);
        ended("COMPLETED", NOW.minus(Duration.ofDays(60)));
        var inv = weighted(50_000, task("60", 10), task("30", 5));
        assertThat(reasons().get(inv.id())).contains("đúng 100%").contains("90%");
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundBlockReason()).contains("Còn 1 KOC có tổng tỷ lệ nhiệm vụ chưa đúng 100%");
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN)).hasMessageContaining("tổng tỷ lệ");
        assertThatThrownBy(() -> payOne(inv.id()))
                .hasMessageContaining("đúng 100%");
        assertThat(campaigns.finalized).isEmpty();

        // Vẫn giữ sau khi hết hạn chờ số đo / hạn KOC khai tài khoản (KOC đã có tài khoản)
        assertThat(summary.kocs()).singleElement().satisfies(l -> assertThat(l.noPayout()).isFalse());

        // Chỉnh 60% + 40% → 50.000 × (60% × 1 + 40% × 0,5) = 40.000 là nợ KOC
        campaigns.tasks.put(inv.workspaceId(), List.of(task("60", 10), task("40", 5)));
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason())
                .isEqualTo("Còn 1 KOC đủ điều kiện nhận thù lao chưa được thanh toán");
        assertThat(payOne(inv.id()).getAmount()).isEqualTo(36_000);
    }

    @Test
    void wrongWeightTotalNotHeldWhenNoDoneTaskCanEarnOrCampaignActive() {
        paid(100_000);
        ended("COMPLETED", NOW.minus(Duration.ofDays(60)));
        // Task DONE điểm 0 + task chưa xong: tỷ lệ nào cũng 0đ → không giữ
        weighted(50_000, task("50", 0), kpiTask("OVERDUE", "40", null, null));
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).isNull();
        // Chưa kết thúc: chặn hoàn vì chưa kết thúc (không phải vì tỷ lệ)
        campaigns.status = "ACTIVE";
        campaigns.invitations.clear();
        weighted(50_000, task("90", 10));
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).contains("kết thúc");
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

        payOne(a.id());
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).contains("đang chuyển");
        payouts.created.get(0).forceStatus(PayoutStatus.SUCCEEDED);

        var summary = service.summary(campaignId, business, TOKEN);
        // 100.000 nạp − 30.000 (27.000 cho KOC + 3.000 phí) = 70.000
        assertThat(summary.refundableAmount()).isEqualTo(70_000);
        assertThat(summary.refundBlockReason()).isEqualTo("Chưa khai báo tài khoản nhận hoàn tiền");
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN)).hasMessageContaining("tài khoản");

        businessAccounts.put(businessId, BusinessPayoutAccount.create(businessId, "970415", "0123456789",
                "Công ty ABC", NOW));
        Payout refund = service.refund(campaignId, business, TOKEN).get(0);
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

    // ------------------------------------------------------------------ biên (edge cases)

    private static CampaignGatewayPort.TaskInfo weightedTask(String status, String weight, Integer score) {
        return new CampaignGatewayPort.TaskInfo(status, new java.math.BigDecimal(weight), score, null, false);
    }

    private CampaignSettlementUseCase.KocLine line(UUID invitationId) {
        return service.summary(campaignId, business, TOKEN).kocs().stream()
                .filter(l -> l.invitationId().equals(invitationId)).findFirst().orElseThrow();
    }

    private Map<UUID, String> reasons() {
        Map<UUID, String> reasons = new HashMap<>();
        service.summary(campaignId, business, TOKEN).kocs().forEach(l -> reasons.put(l.invitationId(), l.blockReason()));
        return reasons;
    }

    @Test
    void taskWeightedZeroOrTinyAmountNeverCreatesPayoutNorFinalizes() {
        paid(100_000);
        var zeroFee = weighted(0, task("100", 10));
        var tinyFee = weighted(1, task("100", 9));          // 1 × 90% = 0,9 → làm tròn xuống 0
        var allZero = weighted(50_000, task("50", 0), task("50", 0));
        Map<UUID, String> reasons = reasons();
        for (var inv : List.of(zeroFee, tinyFee, allZero)) {
            assertThat(reasons.get(inv.id())).contains("bằng 0");
            assertThatThrownBy(() -> payOne(inv.id()))
                    .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("bằng 0");
        }
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).allSatisfy(l -> {
            assertThat(l.amount()).isZero();
            assertThat(l.payable()).isFalse();
        });
        assertThat(campaigns.finalized).isEmpty();
        assertThat(payouts.created).isEmpty();
    }

    @Test
    void fixedZeroFeeNeverCreatesPayout() {
        paid(100_000);
        var weightedZero = fixedWeighted(0, fixedTask("DONE", "100"));
        var legacyZero = accepted(0, "DONE");
        for (var inv : List.of(weightedZero, legacyZero)) {
            assertThatThrownBy(() -> payOne(inv.id()))
                    .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("không có khoản chi");
        }
        assertThat(campaigns.finalized).isEmpty();
        assertThat(payouts.created).isEmpty();
    }

    @Test
    void oddFeesAndWeightsRoundDownToWholeDong() {
        // Giá cố định: 100.001 × 66,66% = 66.660,67 → 66.660 (task OVERDUE 33,34% tính 0)
        assertThat(CampaignSettlementService.payoutAmount(false, 100_001, List.of(fixedTask("DONE", "33.33"),
                fixedTask("DONE", "33.33"), fixedTask("OVERDUE", "33.34")))).isEqualTo(66_660);
        assertThat(CampaignSettlementService.payoutAmount(false, 1, List.of(fixedTask("DONE", "100")))).isEqualTo(1);
        assertThat(CampaignSettlementService.payoutAmount(false, 1, List.of(fixedTask("DONE", "99.99"),
                fixedTask("OVERDUE", "0.01")))).isZero();
        // Theo tỷ lệ: 99.999 × 100% × 7/10 = 69.999,3 → 69.999
        assertThat(CampaignSettlementService.payoutAmount(true, 99_999, List.of(task("100", 7)))).isEqualTo(69_999);
        assertThat(CampaignSettlementService.payoutAmount(true, 1, List.of(task("100", 10)))).isEqualTo(1);
        assertThat(CampaignSettlementService.payoutAmount(true, 0, List.of(task("100", 10)))).isZero();
        // Chưa có task → 0 (cả 2 mô hình)
        assertThat(CampaignSettlementService.payoutAmount(true, 50_000, List.of())).isZero();
        assertThat(CampaignSettlementService.payoutAmount(false, 50_000, List.of())).isZero();
        // Phí: phần lẻ thuộc phí, KOC + phí = đúng khoản trừ kinh phí
        assertThat(CampaignSettlementService.netAmount(69_999)).isEqualTo(62_999);
        assertThat(CampaignSettlementService.netAmount(1)).isZero();
        assertThat(CampaignSettlementService.netAmount(11)).isEqualTo(9);
    }

    @Test
    void oddAmountPayoutSplitsNetAndFeeToExactBudgetAmount() {
        paid(100_000);
        var inv = weighted(99_999, task("100", 7)); // 69.999
        Payout p = payOne(inv.id());
        assertThat(p.getAmount()).isEqualTo(62_999);
        assertThat(p.getPlatformFee()).isEqualTo(7_000);
        assertThat(p.getAmount() + p.getPlatformFee()).isEqualTo(69_999);
        assertThat(service.summary(campaignId, business, TOKEN).reservedAmount()).isEqualTo(69_999);
    }

    @Test
    void cancelledCampaignCountsUnfinishedWeightedTasksAsZero() {
        paid(100_000);
        var inv = weighted(50_000, task("70", 8), weightedTask("IN_PROGRESS", "30", null));
        campaigns.status = "cancelled"; // không phân biệt hoa thường
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement().satisfies(l -> {
            assertThat(l.amount()).isEqualTo(28_000);
            assertThat(l.payable()).isTrue();
        });
        assertThat(payOne(inv.id()).getAmount()).isEqualTo(25_200);
    }

    @Test
    void cancelledCampaignCountsUnfinishedFixedTasksAsZero() {
        paid(100_000);
        var inv = fixedWeighted(50_000, fixedTask("DONE", "25"), fixedTask("SUBMITTED", "75"));
        assertThatThrownBy(() -> payOne(inv.id()))
                .hasMessageContaining("1/2");
        campaigns.status = "CANCELLED";
        Payout p = payOne(inv.id());
        assertThat(p.getAmount()).isEqualTo(11_250); // 12.500 − phí 10%
        assertThat(p.getPlatformFee()).isEqualTo(1_250);
    }

    @Test
    void endedCampaignStillBlocksDoneTaskWithoutScore() {
        paid(100_000);
        campaigns.status = "COMPLETED";
        var inv = weighted(50_000, task("60", 8), task("40", null));
        assertThat(reasons().get(inv.id())).isEqualTo("Còn 1 nhiệm vụ chưa chấm điểm");
        assertThatThrownBy(() -> payOne(inv.id()))
                .hasMessageContaining("chưa chấm điểm");
        assertThat(campaigns.finalized).isEmpty();
        assertThat(payouts.created).isEmpty();
    }

    @Test
    void taskWeightedNeedsEveryTaskToHaveWeight() {
        paid(100_000);
        campaigns.status = "COMPLETED";
        var inv = weighted(50_000, task("100", 8), new CampaignGatewayPort.TaskInfo("DONE", null, 8, null, false));
        assertThat(reasons().get(inv.id())).contains("đúng 100%");
        assertThatThrownBy(() -> payOne(inv.id()))
                .hasMessageContaining("100%");
    }

    @Test
    void paysWhenFundsExactlyCoverAmount() {
        paid(50_000);
        var a = accepted(20_000, "DONE");
        var b = accepted(30_000, "DONE");
        payOne(a.id());
        // còn đúng 30.000 = khoản của b
        assertThat(service.summary(campaignId, business, TOKEN).kocs())
                .filteredOn(l -> l.invitationId().equals(b.id())).singleElement()
                .satisfies(l -> assertThat(l.payable()).isTrue());
        assertThat(payOne(b.id()).getAmount()).isEqualTo(27_000);
        assertThat(service.summary(campaignId, business, TOKEN).reservedAmount()).isEqualTo(50_000);
    }

    @Test
    void blocksWhenFundsShortByOneDongBeforeFinalizing() {
        paid(29_999);
        var inv = accepted(30_000, "DONE");
        assertThat(reasons().get(inv.id())).contains("không đủ");
        assertThatThrownBy(() -> payOne(inv.id()))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("không đủ");
        assertThat(campaigns.finalized).isEmpty();
        assertThat(payouts.created).isEmpty();
    }

    @Test
    void onlyPaidInvoicesFundPayouts() {
        Payment open = service.createInvoice(campaignId, business, TOKEN); // PENDING, chưa nhận tiền
        assertThat(open.getStatus()).isEqualTo(com.influencer.payment.core.domain.model.PaymentStatus.PENDING);
        var inv = accepted(30_000, "DONE");
        assertThat(service.summary(campaignId, business, TOKEN).paidAmount()).isZero();
        assertThatThrownBy(() -> payOne(inv.id()))
                .hasMessageContaining("chưa được thanh toán");
        assertThat(payouts.created).isEmpty();
    }

    @Test
    void guardInTransactionCatchesFundsTakenByConcurrentPayout() {
        paid(50_000);
        var a = accepted(30_000, "DONE");
        var b = accepted(30_000, "DONE");
        // Trong lúc chốt điểm cho a, một request khác đã tạo xong lệnh chi cho b.
        campaigns.onFinalize = () -> payouts.create(new CreatePayoutCommand(27_000, "KOCSYNC B", "970415",
                "0123456789", List.of("koc_campaign_fee"), CampaignSettlementUseCase.PAYOUT_SOURCE, b.id().toString(),
                b.kocId(), 3_000), "business:other");
        assertThatThrownBy(() -> payOne(a.id()))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("không đủ");
        assertThat(payouts.created).singleElement()
                .satisfies(m -> assertThat(m.payout.getSourceId()).isEqualTo(b.id().toString()));
        assertThat(service.summary(campaignId, business, TOKEN).reservedAmount()).isEqualTo(30_000);
    }

    @Test
    void oneActivePayoutPerInvitationAndRetryAfterFailedOrCancelled() {
        paid(100_000);
        var inv = accepted(30_000, "DONE");
        payOne(inv.id());
        assertThatThrownBy(() -> payOne(inv.id()))
                .isInstanceOf(InvalidPaymentStateException.class);
        assertThat(payouts.created).hasSize(1);

        payouts.created.get(0).forceStatus(PayoutStatus.CANCELLED);
        assertThat(reasons().get(inv.id())).isNull(); // lệnh trước đã huỷ → trả lại được
        payOne(inv.id());
        payouts.created.get(1).forceStatus(PayoutStatus.FAILED);
        payOne(inv.id());
        assertThat(payouts.created).hasSize(3);

        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.reservedAmount()).isEqualTo(30_000); // chỉ lệnh còn giữ tiền
        assertThat(summary.kocs()).singleElement().satisfies(l -> {
            assertThat(l.payout().getId()).isEqualTo(payouts.created.get(2).payout.getId());
            assertThat(l.blockReason()).isEqualTo("Đang chuyển tiền");
        });

        payouts.created.get(2).forceStatus(PayoutStatus.SUCCEEDED);
        assertThat(reasons().get(inv.id())).isEqualTo("Đã thanh toán");
        assertThatThrownBy(() -> payOne(inv.id()))
                .isInstanceOf(InvalidPaymentStateException.class);
        assertThat(payouts.created).hasSize(3);
        assertThat(service.summary(campaignId, business, TOKEN).paidOutAmount()).isEqualTo(27_000);
    }

    @Test
    void payKocAndRefundOnlyForOwnerBusiness() {
        paid(100_000);
        campaigns.status = "COMPLETED";
        var inv = accepted(30_000, "DONE");
        Actor other = new Actor(UUID.randomUUID(), UUID.randomUUID(), false);
        Actor koc = new Actor(inv.kocId(), null, false);
        Actor adminWithoutBusiness = new Actor(UUID.randomUUID(), null, true);
        for (Actor actor : List.of(other, koc, adminWithoutBusiness)) {
            assertThatThrownBy(() -> service.payKoc(campaignId, inv.id(), actor, TOKEN))
                    .isInstanceOf(OperationNotPermittedException.class);
            assertThatThrownBy(() -> service.refund(campaignId, actor, TOKEN))
                    .isInstanceOf(OperationNotPermittedException.class);
        }
        assertThat(payouts.created).isEmpty();
        assertThat(campaigns.finalized).isEmpty();
    }

    @Test
    void invitationStatusAndWorkspaceEdges() {
        paid(100_000);
        var declined = new CampaignGatewayPort.InvitationInfo(UUID.randomUUID(), UUID.randomUUID(), "DECLINED",
                10_000, UUID.randomUUID());
        var noWorkspace = new CampaignGatewayPort.InvitationInfo(UUID.randomUUID(), UUID.randomUUID(), "ACCEPTED",
                10_000, null);
        campaigns.invitations.add(declined);
        campaigns.invitations.add(noWorkspace);
        accounts.put(noWorkspace.kocId(), new KocPayoutAccountPort.PayoutAccount("970415", "0123456789", "A"));
        assertThatThrownBy(() -> payOne(declined.id()))
                .hasMessageContaining("chưa nhận lời mời");
        assertThatThrownBy(() -> payOne(noWorkspace.id()))
                .hasMessageContaining("chưa có nhiệm vụ");
        // Lời mời không ACCEPTED không có dòng trong bảng chi trả
        assertThat(service.summary(campaignId, business, TOKEN).kocs())
                .extracting(CampaignSettlementUseCase.KocLine::invitationId).containsExactly(noWorkspace.id());

        UUID ws = UUID.randomUUID();
        var lower = new CampaignGatewayPort.InvitationInfo(UUID.randomUUID(), UUID.randomUUID(), "accepted",
                10_000, ws);
        campaigns.invitations.add(lower);
        campaigns.tasks.put(ws, List.of(new CampaignGatewayPort.TaskInfo("done", null, null, null, false)));
        accounts.put(lower.kocId(), new KocPayoutAccountPort.PayoutAccount("970415", "0123456789", "B"));
        assertThat(payOne(lower.id()).getAmount()).isEqualTo(9_000);
    }

    @Test
    void refundBlockedAgainWhenKocPayoutFails() {
        paid(100_000);
        campaigns.status = "COMPLETED";
        businessAccounts.put(businessId, BusinessPayoutAccount.create(businessId, "970415", "0123456789",
                "Công ty ABC", NOW));
        var inv = accepted(30_000, "DONE");
        payOne(inv.id());
        payouts.created.get(0).forceStatus(PayoutStatus.FAILED);

        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundableAmount()).isEqualTo(100_000); // lệnh lỗi không giữ tiền
        assertThat(summary.refundBlockReason()).isEqualTo("Còn 1 KOC đủ điều kiện nhận thù lao chưa được thanh toán");
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("Còn 1 KOC");
        assertThat(payouts.created).hasSize(1);
    }

    @Test
    void refundOnCancelledCampaignAndRetryAfterFailedRefund() {
        paid(60_000);
        paid(40_000);
        campaigns.status = "CANCELLED";
        businessAccounts.put(businessId, BusinessPayoutAccount.create(businessId, "970415", "0123456789",
                "Công ty ABC", NOW));
        assertThat(service.refund(campaignId, business, TOKEN).get(0).getAmount()).isEqualTo(100_000);
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).isEqualTo("Đang hoàn tiền");

        payouts.created.get(0).forceStatus(PayoutStatus.FAILED);
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundBlockReason()).isNull();
        assertThat(summary.refundableAmount()).isEqualTo(100_000);
        assertThat(service.refund(campaignId, business, TOKEN).get(0).getAmount()).isEqualTo(100_000);
        assertThat(payouts.created).hasSize(2);

        payouts.created.get(1).forceStatus(PayoutStatus.SUCCEEDED);
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).isEqualTo("Đã hoàn tiền");
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN))
                .isInstanceOf(InvalidPaymentStateException.class);
    }

    @Test
    void refundRefusedWhenNothingLeftOrNothingPaid() {
        campaigns.status = "COMPLETED";
        businessAccounts.put(businessId, BusinessPayoutAccount.create(businessId, "970415", "0123456789",
                "Công ty ABC", NOW));
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason())
                .isEqualTo("Không còn tiền dư để hoàn");

        paid(30_000);
        var inv = accepted(30_000, "DONE");
        payOne(inv.id());
        payouts.created.get(0).forceStatus(PayoutStatus.SUCCEEDED);
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundableAmount()).isZero();
        assertThat(summary.refundBlockReason()).isEqualTo("Không còn tiền dư để hoàn");
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN))
                .hasMessageContaining("Không còn tiền dư");
        assertThat(payouts.created).hasSize(1);
    }

    @Test
    void refundGuardRejectsWhenBalanceChangedInTransaction() {
        paid(100_000);
        campaigns.status = "COMPLETED";
        businessAccounts.put(businessId, BusinessPayoutAccount.create(businessId, "970415", "0123456789",
                "Công ty ABC", NOW));
        paymentRepo.onLock = () -> paid(10_000); // webhook trễ vừa ghi nhận thêm một invoice
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("vừa thay đổi");
        assertThat(payouts.created).isEmpty();
        assertThat(service.refund(campaignId, business, TOKEN).get(0).getAmount()).isEqualTo(110_000);
    }

    @Test
    void invoiceRefusedForCancelledOrUnbudgetedCampaign() {
        campaigns.budget = null;
        assertThatThrownBy(() -> service.createInvoice(campaignId, business, TOKEN)).hasMessageContaining("ngân sách");
        campaigns.budget = 0L;
        assertThatThrownBy(() -> service.createInvoice(campaignId, business, TOKEN)).hasMessageContaining("ngân sách");
        campaigns.budget = 100_000L;
        campaigns.status = "CANCELLED";
        assertThatThrownBy(() -> service.createInvoice(campaignId, business, TOKEN)).hasMessageContaining("huỷ");
        assertThat(paymentRepo.all).isEmpty();

        // Đã nạp vượt ngân sách (vd. chuyển dư) → không tạo invoice âm
        campaigns.status = "ACTIVE";
        paid(120_000);
        assertThatThrownBy(() -> service.createInvoice(campaignId, business, TOKEN)).hasMessageContaining("đủ");
    }

    @Test
    void neverFinalizesOrSendsPayoutWhoseNetIsZero() {
        paid(100_000);
        var inv = accepted(1, "DONE"); // trừ kinh phí 1đ, KOC nhận 1 × 90% = 0đ
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement()
                .satisfies(l -> assertThat(l.payable()).isFalse());
        assertThatThrownBy(() -> payOne(inv.id()))
                .isInstanceOf(InvalidPaymentStateException.class);
        assertThat(campaigns.finalized).isEmpty();
        assertThat(payouts.created).isEmpty();
    }

    // ------------------------------------------------------------------ mức chi tối thiểu (net sau phí)

    @Test
    void netExactlyAtMinimumIsPayableOneDongBelowIsNot() {
        paid(100_000);
        var atMin = accepted(2_223, "DONE");    // 2.223 × 90% = 2.000,7 → 2.000 = mức tối thiểu
        var belowMin = accepted(2_222, "DONE"); // 1.999,8 → 1.999 < 2.000
        Map<UUID, String> reasons = reasons();
        assertThat(reasons.get(atMin.id())).isNull();
        assertThat(reasons.get(belowMin.id())).contains("1999đ").contains("tối thiểu 2000đ")
                .contains("không có khoản chi");
        var notReady = accepted(1, "DONE", "IN_PROGRESS"); // chưa xong → "chưa chi được", không phải "không có khoản chi"
        assertThat(service.summary(campaignId, business, TOKEN).kocs())
                .extracting(CampaignSettlementUseCase.KocLine::invitationId, CampaignSettlementUseCase.KocLine::noPayout)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple(atMin.id(), false),
                        org.assertj.core.groups.Tuple.tuple(belowMin.id(), true),
                        org.assertj.core.groups.Tuple.tuple(notReady.id(), false));
        assertThat(payOne(atMin.id()).getAmount()).isEqualTo(2_000);
        assertThatThrownBy(() -> payOne(belowMin.id()))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("tối thiểu");
        assertThat(payouts.created).hasSize(1);
    }

    @Test
    void belowMinimumNeverFinalizesScores() {
        paid(100_000);
        // 10.000 × 100% × 2/10 = 2.000 trừ kinh phí → KOC nhận 1.800 < 2.000
        var inv = weighted(10_000, task("100", 2));
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement().satisfies(l -> {
            assertThat(l.netAmount()).isEqualTo(1_800);
            assertThat(l.payable()).isFalse();
            assertThat(l.noPayout()).isTrue();
            assertThat(l.blockReason()).contains("tối thiểu");
        });
        assertThatThrownBy(() -> payOne(inv.id()))
                .hasMessageContaining("tối thiểu");
        assertThat(campaigns.finalized).isEmpty();
        assertThat(payouts.created).isEmpty();
    }

    @Test
    void belowMinimumCheckedAgainOnFinalizedScores() {
        paid(100_000);
        var inv = weighted(10_000, task("100", 10));
        campaigns.afterFinalize.put(inv.workspaceId(), List.of(task("100", 2))); // chấm lại ngay trước lúc chốt
        assertThatThrownBy(() -> payOne(inv.id()))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("tối thiểu");
        assertThat(payouts.created).isEmpty();
    }

    @Test
    void belowMinimumIsNotOwedSoRefundIsAllowed() {
        paid(100_000);
        campaigns.status = "COMPLETED";
        businessAccounts.put(businessId, BusinessPayoutAccount.create(businessId, "970415", "0123456789",
                "Công ty ABC", NOW));
        accepted(1, "DONE");
        accepted(2_000, "DONE");
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundBlockReason()).isNull();
        assertThat(service.refund(campaignId, business, TOKEN).get(0).getAmount()).isEqualTo(100_000);
    }

    @Test
    void rejectsInvalidConstructorLimits() {
        assertThatThrownBy(() -> new CampaignSettlementService(campaigns, kocId -> Optional.empty(),
                null, paymentRepo, payments, payouts, Clock.systemUTC(), null, 0, MAX_PAYOUT, UNCLAIMED_AFTER,
                KPI_GRACE)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> new CampaignSettlementService(campaigns, kocId -> Optional.empty(),
                null, paymentRepo, payments, payouts, Clock.systemUTC(), null, MIN_PAYOUT, MIN_PAYOUT - 1,
                UNCLAIMED_AFTER, KPI_GRACE)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> new CampaignSettlementService(campaigns, kocId -> Optional.empty(),
                null, paymentRepo, payments, payouts, Clock.systemUTC(), null, MIN_PAYOUT, MAX_PAYOUT,
                UNCLAIMED_AFTER, Duration.ofSeconds(-1))).isInstanceOf(RuntimeException.class);
    }

    // ------------------------------------------------------------------ chi KOC vượt hạn mức một lệnh → chia phần

    /** KOC nhận 120.000.000 (kinh phí 133.333.334, phí 13.333.334), đủ tiền nạp. */
    private CampaignGatewayPort.InvitationInfo bigKoc() {
        paid(200_000_000);
        campaigns.budget = 200_000_000L;
        return accepted(133_333_334, "DONE");
    }

    @Test
    void kocAboveMaxIsSplitIntoEqualPartsNotBlocked() {
        var inv = bigKoc();
        var before = line(inv.id());
        assertThat(before.payable()).isTrue();
        assertThat(before.netAmount()).isEqualTo(120_000_000);
        assertThat(before.dueAmount()).isEqualTo(133_333_334);

        List<Payout> parts = service.payKoc(campaignId, inv.id(), business, TOKEN);
        assertThat(parts).extracting(Payout::getAmount).containsExactly(40_000_000L, 40_000_000L, 40_000_000L);
        assertThat(parts).extracting(Payout::getPlatformFee).containsExactly(4_444_445L, 4_444_445L, 4_444_444L);
        assertThat(parts).extracting(Payout::getSourceId).containsExactly(inv.id().toString(), inv.id() + ":2",
                inv.id() + ":3");
        assertThat(parts).allSatisfy(p -> assertThat(p.getDescription()).hasSizeLessThanOrEqualTo(25));
        assertThat(parts.get(2).getDescription()).endsWith(" P3");
        assertThat(parts.stream().mapToLong(Payout::budgetAmount).sum()).isEqualTo(133_333_334);
        assertThat(payouts.guardRuns).isEqualTo(3);
        assertThat(campaigns.finalized).hasSize(1);

        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.reservedAmount()).isEqualTo(133_333_334);
        assertThat(summary.platformFeeAmount()).isEqualTo(13_333_334);
        assertThat(summary.kocDueAmount()).isEqualTo(133_333_334);
        assertThat(summary.kocs()).singleElement().satisfies(l -> {
            assertThat(l.payouts()).hasSize(3);
            assertThat(l.dueAmount()).isZero();
            assertThat(l.payable()).isFalse();
            assertThat(l.blockReason()).isEqualTo("Đang chuyển tiền");
        });
        assertThatThrownBy(() -> service.payKoc(campaignId, inv.id(), business, TOKEN))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("Đang chuyển tiền");
        assertThat(payouts.created).hasSize(3);
    }

    @Test
    void reversedPartIsRepaidAloneAndOthersKept() {
        var inv = bigKoc();
        service.payKoc(campaignId, inv.id(), business, TOKEN);
        payouts.created.get(0).forceStatus(PayoutStatus.SUCCEEDED);
        payouts.created.get(1).forceStatus(PayoutStatus.REVERSED, NOW.minus(Duration.ofDays(1)));
        payouts.created.get(2).forceStatus(PayoutStatus.PROCESSING);

        var l = line(inv.id());
        assertThat(l.dueAmount()).isEqualTo(44_444_445);
        assertThat(l.payable()).isTrue(); // phần 3 đang chuyển không chặn chi lại phần 2
        assertThat(l.payout().getStatus()).isEqualTo(PayoutStatus.REVERSED);
        assertThat(service.summary(campaignId, business, TOKEN).reservedAmount()).isEqualTo(88_888_889);

        List<Payout> again = service.payKoc(campaignId, inv.id(), business, TOKEN);
        assertThat(again).singleElement().satisfies(p -> {
            assertThat(p.getSourceId()).isEqualTo(inv.id() + ":2");
            assertThat(p.getAmount()).isEqualTo(40_000_000);
            assertThat(p.getPlatformFee()).isEqualTo(4_444_445);
        });
        assertThat(payouts.created).hasSize(4);
        payouts.created.get(2).forceStatus(PayoutStatus.SUCCEEDED);
        payouts.created.get(3).forceStatus(PayoutStatus.SUCCEEDED);
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.paidOutAmount()).isEqualTo(120_000_000);
        assertThat(summary.reservedAmount()).isEqualTo(133_333_334);
        assertThat(summary.kocs()).singleElement().satisfies(x -> {
            assertThat(x.blockReason()).isEqualTo("Đã thanh toán");
            assertThat(x.payouts()).hasSize(3).allMatch(p -> p.getStatus() == PayoutStatus.SUCCEEDED);
        });
        assertThatThrownBy(() -> service.payKoc(campaignId, inv.id(), business, TOKEN))
                .hasMessageContaining("đã được thanh toán");
    }

    @Test
    void partInProgressBlocksRefundAndMissingPartIsOwed() {
        var inv = bigKoc();
        service.payKoc(campaignId, inv.id(), business, TOKEN);
        ended("COMPLETED", NOW.minus(Duration.ofDays(1)));
        payouts.created.forEach(m -> m.forceStatus(PayoutStatus.SUCCEEDED));
        payouts.created.get(1).forceStatus(PayoutStatus.FAILED, NOW.minus(Duration.ofDays(1)));
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundBlockReason()).contains("Còn 1 KOC"); // phần lỗi chưa quá hạn → vẫn nợ
        assertThat(summary.refundableAmount()).isEqualTo(200_000_000 - 88_888_889);
        payouts.created.get(1).forceStatus(PayoutStatus.PENDING);
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason())
                .isEqualTo("Còn khoản chi cho KOC đang chuyển");
        assertThat(inv).isNotNull();
    }

    @Test
    void failedPartExpiresAfterUnclaimedPeriodLikeSinglePayout() {
        var inv = bigKoc();
        service.payKoc(campaignId, inv.id(), business, TOKEN);
        payouts.created.forEach(m -> m.forceStatus(PayoutStatus.SUCCEEDED));
        payouts.created.get(2).forceStatus(PayoutStatus.REVERSED, NOW.minus(UNCLAIMED_AFTER));
        ended("COMPLETED", NOW.minus(Duration.ofDays(40)));
        var l = line(inv.id());
        assertThat(l.released()).isTrue();
        assertThat(l.dueAmount()).isEqualTo(44_444_444);
        assertThat(l.payable()).isTrue(); // Business chưa hoàn → vẫn chi lại được phần lỗi
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundBlockReason()).isNull();
        assertThat(summary.refundableAmount()).isEqualTo(200_000_000 - 88_888_890);
        service.refund(campaignId, business, TOKEN);
        assertThat(line(inv.id()).blockReason()).isEqualTo("Khoản này đã hoàn cho Business");
        assertThatThrownBy(() -> service.payKoc(campaignId, inv.id(), business, TOKEN))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessage("Khoản này đã hoàn cho Business");
    }

    @Test
    void cancelledPartIsNotSubjectToUnclaimedExpiry() {
        var inv = bigKoc();
        service.payKoc(campaignId, inv.id(), business, TOKEN);
        payouts.created.forEach(m -> m.forceStatus(PayoutStatus.SUCCEEDED));
        payouts.created.get(2).forceStatus(PayoutStatus.CANCELLED, NOW.minus(Duration.ofDays(90)));
        ended("COMPLETED", NOW.minus(Duration.ofDays(90)));
        assertThat(line(inv.id()).released()).isFalse();
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).contains("Còn 1 KOC");
    }

    @Test
    void fundsTakenMidBatchStopsAndLeavesMissingPartsToPayLater() {
        var inv = bigKoc();
        var other = accepted(80_000_000, "DONE");
        // Lệnh phần 1 vừa lưu thì lệnh khác chen vào lấy tiền → phần 2 không đủ → dừng, giữ phần 1
        paymentRepo.onLock = () -> paymentRepo.onLock = () -> payouts.create(new CreatePayoutCommand(72_000_000,
                "X", "970415", "0123456789", List.of(), CampaignSettlementUseCase.PAYOUT_SOURCE,
                other.id().toString(), other.kocId(), 8_000_000), "test");
        assertThat(service.payKoc(campaignId, inv.id(), business, TOKEN)).singleElement()
                .satisfies(p -> assertThat(p.getSourceId()).isEqualTo(inv.id().toString()));
        var l = line(inv.id());
        assertThat(l.dueAmount()).isEqualTo(88_888_889);
        assertThat(l.payouts()).hasSize(1);
        assertThat(l.blockReason()).contains("không đủ");
    }

    @Test
    void splitPayoutSharesFeeAndKeepsTotals() {
        assertThat(CampaignSettlementService.splitPayout(120_000_000, 13_333_334, 50_000_000))
                .extracting(CampaignSettlementService.Part::net).containsExactly(40_000_000L, 40_000_000L,
                        40_000_000L);
        assertThat(CampaignSettlementService.splitPayout(50_000_000, 5_555_556, 50_000_000)).singleElement()
                .satisfies(pt -> {
                    assertThat(pt.slot()).isEqualTo(1);
                    assertThat(pt.budget()).isEqualTo(55_555_556);
                });
        // 50.000.001 → 2 phần 25.000.001 / 25.000.000; phí 1 → phần đầu
        assertThat(CampaignSettlementService.splitPayout(50_000_001, 1, 50_000_000))
                .extracting(CampaignSettlementService.Part::budget).containsExactly(25_000_002L, 25_000_000L);
        assertThat(CampaignSettlementService.splitPayout(0, 0, 50_000_000)).isEmpty();
    }

    @Test
    void endedCampaignAwaitingScoresOrKpiStillHoldsMoney() {
        paid(100_000);
        campaigns.status = "COMPLETED";
        businessAccounts.put(businessId, BusinessPayoutAccount.create(businessId, "970415", "0123456789",
                "Công ty ABC", NOW));
        var unscored = weighted(30_000, task("100", null));
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundBlockReason()).contains("Còn 1 KOC chưa chốt được thù lao");
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN)).hasMessageContaining("chưa chốt");

        // Task KPI chưa có số đo khi đã kết thúc quá thời gian chờ: tính 0% (chốt điểm sẽ gán 0%), phần còn lại là nợ
        campaigns.endedAt = NOW.minus(KPI_GRACE);
        weighted(30_000, kpiTask("50", null), task("50", 10));
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason())
                .isEqualTo("Còn 1 KOC đủ điều kiện nhận thù lao chưa được thanh toán");

        // Chấm xong nhưng điểm 0 → chắc chắn không có khoản chi → không còn giữ
        campaigns.tasks.clear();
        campaigns.tasks.put(unscored.workspaceId(), List.of(task("100", 0)));
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).isNull();
    }

    // ------------------------------------------------------------------ campaign huỷ: lời mời bị huỷ theo (rule 4)

    private CampaignGatewayPort.InvitationInfo cancelledWithWorkspace(long fee, CampaignGatewayPort.TaskInfo... tasks) {
        campaigns.paymentModel = "TASK_WEIGHTED";
        UUID ws = UUID.randomUUID();
        var inv = new CampaignGatewayPort.InvitationInfo(UUID.randomUUID(), UUID.randomUUID(), "CANCELLED", fee, ws);
        campaigns.invitations.add(inv);
        campaigns.tasks.put(ws, List.of(tasks));
        accounts.put(inv.kocId(), new KocPayoutAccountPort.PayoutAccount("970415", "0123456789", "TRAN HA LINH"));
        return inv;
    }

    @Test
    void cancelledCampaignStillPaysDoneTasksOfCancelledInvitations() {
        paid(100_000);
        campaigns.status = "CANCELLED";
        businessAccounts.put(businessId, BusinessPayoutAccount.create(businessId, "970415", "0123456789",
                "Công ty ABC", NOW));
        // 50.000 × (60% × 10/10) = 30.000; task OVERDUE tính 0%
        var inv = cancelledWithWorkspace(50_000, task("60", 10),
                new CampaignGatewayPort.TaskInfo("OVERDUE", new java.math.BigDecimal("40"), null, null, false));
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.kocs()).singleElement().satisfies(l -> {
            assertThat(l.invitationId()).isEqualTo(inv.id());
            assertThat(l.amount()).isEqualTo(30_000);
            assertThat(l.payable()).isTrue();
        });
        assertThat(summary.refundBlockReason()).isEqualTo("Còn 1 KOC đủ điều kiện nhận thù lao chưa được thanh toán");
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN)).hasMessageContaining("Còn 1 KOC");

        assertThat(payOne(inv.id()).getAmount()).isEqualTo(27_000);
        assertThat(campaigns.finalized).containsExactly(inv.workspaceId());
        payouts.created.get(0).forceStatus(PayoutStatus.SUCCEEDED);
        // Hoàn phần dư đã trừ phần của KOC
        assertThat(service.refund(campaignId, business, TOKEN).get(0).getAmount()).isEqualTo(70_000);
    }

    @Test
    void cancelledInvitationIgnoredWithoutWorkspaceOrWhenCampaignNotCancelled() {
        paid(100_000);
        campaigns.status = "CANCELLED";
        var noWorkspace = new CampaignGatewayPort.InvitationInfo(UUID.randomUUID(), UUID.randomUUID(), "CANCELLED",
                10_000, null);
        campaigns.invitations.add(noWorkspace);
        var declined = new CampaignGatewayPort.InvitationInfo(UUID.randomUUID(), UUID.randomUUID(), "DECLINED",
                10_000, UUID.randomUUID());
        campaigns.invitations.add(declined);
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).isEmpty();
        assertThatThrownBy(() -> payOne(noWorkspace.id()))
                .hasMessageContaining("chưa nhận lời mời");
        assertThatThrownBy(() -> payOne(declined.id()))
                .hasMessageContaining("chưa nhận lời mời");

        // Campaign chưa huỷ (vd. COMPLETED / ACTIVE): lời mời CANCELLED (KOC / Business huỷ riêng) không được chi
        for (String status : List.of("COMPLETED", "ACTIVE")) {
            campaigns.status = status;
            campaigns.invitations.clear();
            var cancelled = cancelledWithWorkspace(10_000, task("100", 10));
            assertThat(service.summary(campaignId, business, TOKEN).kocs()).isEmpty();
            assertThatThrownBy(() -> payOne(cancelled.id()))
                    .hasMessageContaining("chưa nhận lời mời");
        }
        assertThat(campaigns.finalized).isEmpty();
        assertThat(payouts.created).isEmpty();
    }

    @Test
    void cancelledCampaignCancelledInvitationAwaitingScoreHoldsRefund() {
        paid(100_000);
        campaigns.status = "CANCELLED";
        businessAccounts.put(businessId, BusinessPayoutAccount.create(businessId, "970415", "0123456789",
                "Công ty ABC", NOW));
        cancelledWithWorkspace(30_000, task("100", null));
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).contains("chưa chốt được");
    }

    // ------------------------------------------------------------------ ended: task KPI chưa có số đo = 0% (rule 6)

    @Test
    void endedCampaignDoesNotBlockKpiTaskWithoutPercentBeforeFinalize() {
        paid(100_000);
        campaigns.status = "COMPLETED";
        campaigns.endedAt = NOW.minus(KPI_GRACE).minusSeconds(1); // đã qua thời gian chờ số đo
        // 50.000 × (50% × 80% + 50% × 0% chưa có số đo) = 20.000
        var inv = weighted(50_000, kpiTask("50", "80"), kpiTask("50", null));
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement().satisfies(l -> {
            assertThat(l.blockReason()).isNull();
            assertThat(l.amount()).isEqualTo(20_000);
        });
        // campaign-service gán 0% lúc chốt
        campaigns.afterFinalize.put(inv.workspaceId(), List.of(kpiTask("50", "80"), kpiTask("50", "0")));
        assertThat(payOne(inv.id()).getAmount()).isEqualTo(18_000);
        assertThat(campaigns.finalized).containsExactly(inv.workspaceId());
    }

    @Test
    void endedCampaignAllKpiWithoutPercentIsNoPayoutAndNeverFinalized() {
        paid(100_000);
        campaigns.status = "CANCELLED";
        var inv = weighted(50_000, kpiTask("100", null));
        // Đã kết thúc, chưa có số đo: chốt sẽ gán 0% → 0đ → biết chắc không có khoản chi, không chốt
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement()
                .satisfies(l -> assertThat(l.noPayout()).isTrue());
        assertThatThrownBy(() -> payOne(inv.id()))
                .hasMessageContaining("không có khoản chi");
        assertThat(campaigns.finalized).isEmpty();
    }

    @Test
    void activeCampaignStillBlocksKpiTaskWithoutPercent() {
        paid(100_000);
        var inv = weighted(50_000, kpiTask("50", "80"), kpiTask("50", null));
        assertThat(reasons().get(inv.id())).contains("chưa có % KPI");
        assertThatThrownBy(() -> payOne(inv.id()))
                .hasMessageContaining("chưa có % KPI");
        assertThat(campaigns.finalized).isEmpty();
    }

    @Test
    void endedCampaignFinalizedTaskLosingPercentIsRecheckedAfterFinalize() {
        paid(100_000);
        campaigns.status = "COMPLETED";
        var inv = weighted(50_000, kpiTask("100", "80"));
        campaigns.afterFinalize.put(inv.workspaceId(), List.of(task("100", null))); // bản chốt: task chấm tay chưa điểm
        assertThatThrownBy(() -> payOne(inv.id()))
                .hasMessageContaining("chưa chấm điểm");
        assertThat(payouts.created).isEmpty();
    }

    // ------------------------------------------------------------------ COMPLETED: chờ số đo KPI (kpiSettleGrace)

    @Test
    void completedCampaignWithinKpiGraceHoldsMoneyAndBlocksPay() {
        paid(100_000);
        // Kết thúc 20/11 17:00 (VN) → chờ số đo tới 17:00 30/11/2026; NOW = 29/11 17:00 (VN)
        ended("COMPLETED", Instant.parse("2026-11-20T10:00:00Z"));
        var inv = weighted(50_000, kpiTask("50", "80"), kpiTask("50", null));
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.kocs()).singleElement().satisfies(l -> {
            assertThat(l.payable()).isFalse();
            assertThat(l.noPayout()).isFalse();
            assertThat(l.blockReason()).isEqualTo(
                    "Còn 1 nhiệm vụ chưa có % KPI đạt (chờ số đo KPI tới 17:00 30/11/2026)");
        });
        assertThat(summary.refundBlockReason()).contains("Còn 1 KOC chưa chốt được thù lao");
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN)).hasMessageContaining("chưa chốt");
        assertThatThrownBy(() -> payOne(inv.id()))
                .isInstanceOf(InvalidPaymentStateException.class)
                .hasMessageContaining("chờ số đo KPI tới 17:00 30/11/2026");
        assertThat(campaigns.finalized).isEmpty();
        assertThat(payouts.created).isEmpty();
    }

    @Test
    void kpiGraceBoundaryOneSecondShortHoldsExactAndAfterSettleAtZero() {
        paid(100_000);
        var inv = weighted(50_000, kpiTask("50", "80"), kpiTask("50", null));

        ended("COMPLETED", NOW.minus(KPI_GRACE).plusSeconds(1)); // thiếu 1 giây
        assertThat(reasons().get(inv.id())).contains("chờ số đo KPI tới");
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).contains("chưa chốt được");

        for (Instant endedAt : List.of(NOW.minus(KPI_GRACE), NOW.minus(KPI_GRACE).minus(Duration.ofDays(3)))) {
            campaigns.endedAt = endedAt; // đúng mốc / quá mốc → 0%
            var summary = service.summary(campaignId, business, TOKEN);
            assertThat(summary.kocs()).singleElement().satisfies(l -> {
                assertThat(l.blockReason()).isNull();
                assertThat(l.amount()).isEqualTo(20_000); // 50% × 80% của 50.000
            });
            assertThat(summary.refundBlockReason())
                    .isEqualTo("Còn 1 KOC đủ điều kiện nhận thù lao chưa được thanh toán");
        }
        campaigns.afterFinalize.put(inv.workspaceId(), List.of(kpiTask("50", "80"), kpiTask("50", "0")));
        assertThat(payOne(inv.id()).getAmount()).isEqualTo(18_000);
    }

    @Test
    void kpiGraceAllKpiWithoutPercentHeldThenNoPayoutAfterGrace() {
        paid(100_000);
        ended("COMPLETED", NOW.minus(Duration.ofDays(1)));
        var inv = weighted(50_000, kpiTask("100", null));
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement()
                .satisfies(l -> assertThat(l.noPayout()).isFalse());
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).contains("chưa chốt được");

        campaigns.endedAt = NOW.minus(KPI_GRACE); // hết chờ: 0% → 0đ → không có khoản chi, hoàn được
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement()
                .satisfies(l -> assertThat(l.noPayout()).isTrue());
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).isNull();
        assertThatThrownBy(() -> payOne(inv.id()))
                .hasMessageContaining("không có khoản chi");
        assertThat(campaigns.finalized).isEmpty();
    }

    @Test
    void completedWithUnknownEndTimeKeepsWaitingForKpi() {
        paid(100_000);
        ended("COMPLETED", null);
        var inv = weighted(50_000, kpiTask("50", "80"), kpiTask("50", null));
        assertThat(reasons().get(inv.id())).contains("chưa rõ lúc chiến dịch kết thúc");
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).contains("chưa chốt được");
        assertThatThrownBy(() -> payOne(inv.id()))
                .hasMessageContaining("chờ số đo KPI");
        assertThat(campaigns.finalized).isEmpty();
    }

    @Test
    void cancelledCampaignSettlesMissingKpiAtZeroImmediately() {
        paid(100_000);
        ended("CANCELLED", NOW); // workspace huỷ: job không ghi số đo nữa → không chờ
        var inv = weighted(50_000, kpiTask("50", "80"), kpiTask("50", null));
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement()
                .satisfies(l -> assertThat(l.payable()).isTrue());
        assertThat(inv).isNotNull();
    }

    @Test
    void zeroKpiGraceSettlesRightAtEnd() {
        paid(100_000);
        ended("COMPLETED", NOW);
        weighted(50_000, kpiTask("50", "80"), kpiTask("50", null));
        assertThat(newService(UNCLAIMED_AFTER, Duration.ZERO).summary(campaignId, business, TOKEN).kocs())
                .singleElement().satisfies(l -> assertThat(l.payable()).isTrue());
    }

    @Test
    void kocWithoutAccountPastUnclaimedPeriodNotHeldWhileAwaitingKpi() {
        paid(100_000);
        var grace = newService(UNCLAIMED_AFTER, Duration.ofDays(60)); // chờ số đo dài hơn hạn khai tài khoản
        ended("COMPLETED", NOW.minus(UNCLAIMED_AFTER));
        var inv = weighted(50_000, kpiTask("100", null));
        accounts.remove(inv.kocId());
        assertThat(grace.summary(campaignId, business, TOKEN).refundBlockReason()).isNull();
        accounts.put(inv.kocId(), new KocPayoutAccountPort.PayoutAccount("970415", "0123456789", "TRAN HA LINH"));
        assertThat(grace.summary(campaignId, business, TOKEN).refundBlockReason()).contains("chưa chốt được");
    }

    // ------------------------------------------------------------------ lệnh chi bị ngân hàng trả lại (REVERSED)

    @Test
    void reversedPayoutReleasesFundsAndAllowsNewPayout() {
        paid(100_000);
        campaigns.status = "COMPLETED";
        businessAccounts.put(businessId, BusinessPayoutAccount.create(businessId, "970415", "0123456789",
                "Công ty ABC", NOW));
        var inv = accepted(30_000, "DONE");
        payOne(inv.id());
        payouts.created.get(0).forceStatus(PayoutStatus.SUCCEEDED);
        assertThat(reasons().get(inv.id())).isEqualTo("Đã thanh toán");

        payouts.created.get(0).forceStatus(PayoutStatus.REVERSED);
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.reservedAmount()).isZero();
        assertThat(summary.paidOutAmount()).isZero();
        assertThat(summary.platformFeeAmount()).isZero();
        assertThat(summary.kocs()).singleElement().satisfies(l -> {
            assertThat(l.blockReason()).isNull();
            assertThat(l.payable()).isTrue();
        });
        // Còn nợ KOC → chưa hoàn tiền được
        assertThat(summary.refundBlockReason()).isEqualTo("Còn 1 KOC đủ điều kiện nhận thù lao chưa được thanh toán");

        Payout again = payOne(inv.id());
        assertThat(again.getAmount()).isEqualTo(27_000);
        assertThat(payouts.created).hasSize(2);
        summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.reservedAmount()).isEqualTo(30_000);
        assertThat(summary.kocs()).singleElement().satisfies(l -> {
            assertThat(l.payout().getId()).isEqualTo(again.getId());
            assertThat(l.blockReason()).isEqualTo("Đang chuyển tiền");
        });
    }

    @Test
    void reversedRefundCanBeRefundedAgain() {
        paid(50_000);
        campaigns.status = "CANCELLED";
        businessAccounts.put(businessId, BusinessPayoutAccount.create(businessId, "970415", "0123456789",
                "Công ty ABC", NOW));
        service.refund(campaignId, business, TOKEN);
        payouts.created.get(0).forceStatus(PayoutStatus.SUCCEEDED);
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).isEqualTo("Đã hoàn tiền");
        payouts.created.get(0).forceStatus(PayoutStatus.REVERSED);
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundBlockReason()).isNull();
        assertThat(summary.refundableAmount()).isEqualTo(50_000);
        assertThat(service.refund(campaignId, business, TOKEN).get(0).getAmount()).isEqualTo(50_000);
    }

    // ------------------------------------------------------------------ KOC không khai tài khoản quá hạn

    private CampaignGatewayPort.InvitationInfo acceptedWithoutAccount(long fee) {
        var inv = accepted(fee, "DONE");
        accounts.remove(inv.kocId());
        return inv;
    }

    private void ended(String status, Instant endedAt) {
        campaigns.status = status;
        campaigns.endedAt = endedAt;
        businessAccounts.put(businessId, BusinessPayoutAccount.create(businessId, "970415", "0123456789",
                "Công ty ABC", NOW));
    }

    @Test
    void kocWithoutAccountStillOwedBeforeUnclaimedPeriodEnds() {
        paid(100_000);
        ended("COMPLETED", NOW.minus(UNCLAIMED_AFTER).plusSeconds(1));
        var inv = acceptedWithoutAccount(30_000);
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundBlockReason()).isEqualTo("Còn 1 KOC đủ điều kiện nhận thù lao chưa được thanh toán");
        assertThat(reasons().get(inv.id())).isEqualTo("KOC chưa khai báo tài khoản nhận tiền");
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN)).hasMessageContaining("Còn 1 KOC");
    }

    @Test
    void kocWithoutAccountNoLongerOwedOnceUnclaimedPeriodEnds() {
        paid(100_000);
        ended("CANCELLED", NOW.minus(UNCLAIMED_AFTER)); // đúng 30 ngày → hết giữ
        var inv = acceptedWithoutAccount(30_000);
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundBlockReason()).isNull();
        assertThat(summary.refundableAmount()).isEqualTo(100_000);
        assertThat(reasons().get(inv.id())).contains("chưa khai báo tài khoản").contains("30 ngày");
        assertThat(service.refund(campaignId, business, TOKEN).get(0).getAmount()).isEqualTo(100_000);

        assertThat(reasons().get(inv.id())).startsWith("Khoản này đã hoàn cho Business — KOC chưa khai báo tài khoản");
        // KOC khai tài khoản sau khi Business đã hoàn → thiếu kinh phí, không chốt điểm, không tạo lệnh chi
        accounts.put(inv.kocId(), new KocPayoutAccountPort.PayoutAccount("970415", "0123456789", "TRAN HA LINH"));
        assertThat(reasons().get(inv.id())).isEqualTo("Khoản này đã hoàn cho Business");
        assertThat(line(inv.id()).released()).isTrue();
        assertThatThrownBy(() -> payOne(inv.id()))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessage("Khoản này đã hoàn cho Business");
        // Đã hoàn: không còn là nợ KOC → không đòi nạp thêm
        assertThat(service.summary(campaignId, business, TOKEN).topUpAmount()).isZero();
        assertThat(service.summary(campaignId, business, TOKEN).kocDueAmount()).isZero();
        assertThat(payouts.created).hasSize(1);
        assertThat(campaigns.finalized).isEmpty();
    }

    @Test
    void kocDeclaringAccountAfterPeriodButBeforeRefundIsOwedAgain() {
        paid(100_000);
        ended("COMPLETED", NOW.minus(UNCLAIMED_AFTER).minusSeconds(1));
        var inv = acceptedWithoutAccount(30_000);
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).isNull();
        accounts.put(inv.kocId(), new KocPayoutAccountPort.PayoutAccount("970415", "0123456789", "TRAN HA LINH"));
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).contains("Còn 1 KOC");
        assertThat(payOne(inv.id()).getAmount()).isEqualTo(27_000);
    }

    @Test
    void unknownEndTimeOrActiveCampaignKeepsMoneyForKoc() {
        paid(100_000);
        acceptedWithoutAccount(30_000);
        ended("COMPLETED", null); // campaign-service không trả lúc kết thúc → giữ tiền cho KOC
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).contains("Còn 1 KOC");
        campaigns.status = "ACTIVE"; // chưa kết thúc: endedAt (nếu có) bị bỏ qua
        campaigns.endedAt = NOW.minus(Duration.ofDays(365));
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).contains("kết thúc");
    }

    @Test
    void zeroUnclaimedPeriodReleasesImmediatelyAfterEnd() {
        var immediate = newService(Duration.ZERO);
        paid(100_000);
        acceptedWithoutAccount(30_000);
        ended("COMPLETED", NOW);
        assertThat(immediate.summary(campaignId, business, TOKEN).refundBlockReason()).isNull();
    }

    @Test
    void unclaimedPeriodUnderOneDayIsShownInHours() {
        paid(100_000);
        var inv = acceptedWithoutAccount(30_000);
        ended("COMPLETED", NOW.minus(Duration.ofDays(1)));
        assertThat(newService(Duration.ofHours(12)).summary(campaignId, business, TOKEN).kocs()).singleElement()
                .satisfies(l -> assertThat(l.blockReason()).contains("quá 12 giờ"));
        assertThat(inv).isNotNull();
    }

    private CampaignSettlementService newService(Duration unclaimedAfter) {
        return newService(unclaimedAfter, KPI_GRACE);
    }

    private CampaignSettlementService newService(Duration unclaimedAfter, Duration kpiGrace) {
        return new CampaignSettlementService(campaigns, kocId -> Optional.ofNullable(accounts.get(kocId)),
                new BusinessPayoutAccountRepositoryPort() {
                    @Override
                    public Optional<BusinessPayoutAccount> findByBusinessId(UUID id) {
                        return Optional.ofNullable(businessAccounts.get(id));
                    }

                    @Override
                    public BusinessPayoutAccount save(BusinessPayoutAccount account, String actor) {
                        return account;
                    }
                }, paymentRepo, payments, payouts, Clock.fixed(NOW, ZoneOffset.UTC), null, MIN_PAYOUT,
                MAX_PAYOUT, unclaimedAfter, kpiGrace);
    }

    // ------------------------------------------------------------------ KPI (% đạt lượt xem / like)

    /** Task DONE có mục tiêu KPI; percent null = chưa có số liệu (chờ đăng + 7 ngày). Điểm bị bỏ qua. */
    private static CampaignGatewayPort.TaskInfo kpiTask(String weight, String percent) {
        return kpiTask("DONE", weight, percent, null);
    }

    private static CampaignGatewayPort.TaskInfo kpiTask(String status, String weight, String percent, Integer score) {
        return new CampaignGatewayPort.TaskInfo(status, new java.math.BigDecimal(weight), score,
                percent == null ? null : new java.math.BigDecimal(percent), true);
    }

    @Test
    void kpiTaskPaysWeightTimesAchievedPercent() {
        // campaign-service đã gộp views / likes / cả hai thành một % đạt (trần 100%) → payment chỉ dùng % đó.
        // Chỉ lượt xem: đạt 12.000/20.000 = 60% → 100% × 60% của 50.000.
        assertThat(CampaignSettlementService.payoutAmount(true, 50_000, List.of(kpiTask("100", "60"))))
                .isEqualTo(30_000);
        // Chỉ lượt like: 800/1.000 = 80%.
        assertThat(CampaignSettlementService.payoutAmount(true, 50_000, List.of(kpiTask("100", "80"))))
                .isEqualTo(40_000);
        // Cả hai: views 100% (vượt, kẹp trần) + likes 50% → trung bình 75%.
        assertThat(CampaignSettlementService.payoutAmount(true, 50_000, List.of(kpiTask("100", "75"))))
                .isEqualTo(37_500);
        // Hai task KPI 40% / 60%: 40% × 85,5% + 60% × 100% = 94,2%.
        assertThat(CampaignSettlementService.payoutAmount(true, 100_000,
                List.of(kpiTask("40", "85.5"), kpiTask("60", "100")))).isEqualTo(94_200);
    }

    @Test
    void kpiTaskBoundsZeroAndFullPercent() {
        assertThat(CampaignSettlementService.payoutAmount(true, 50_000, List.of(kpiTask("100", "0")))).isZero();
        assertThat(CampaignSettlementService.payoutAmount(true, 50_000, List.of(kpiTask("100", "100"))))
                .isEqualTo(50_000);
        assertThat(CampaignSettlementService.payoutAmount(true, 50_000, List.of(kpiTask("100", "0.01"))))
                .isEqualTo(5);
    }

    @Test
    void kpiPercentOutOfRangeIsClampedSoNeverPaysAboveTaskWeight() {
        // campaign-service không cho % ngoài 0–100; phòng dữ liệu lỗi: 150% tính 100%, âm tính 0%.
        assertThat(CampaignSettlementService.payoutAmount(true, 50_000, List.of(kpiTask("100", "150"))))
                .isEqualTo(50_000);
        assertThat(CampaignSettlementService.payoutAmount(true, 50_000,
                List.of(kpiTask("50", "-20"), kpiTask("50", "100")))).isEqualTo(25_000);
    }

    @Test
    void kpiFractionalAmountRoundsDownOnlyOnce() {
        // 33,33% × 66,67% + 66,67% × 33,33% = 0,44442222 → 100.001 × 0,444422... = 44.442,6 → 44.442.
        // (Làm tròn từng task rồi cộng sẽ ra số khác — chỉ làm tròn xuống ở cuối.)
        assertThat(CampaignSettlementService.payoutAmount(true, 100_001,
                List.of(kpiTask("33.33", "66.67"), kpiTask("66.67", "33.33")))).isEqualTo(44_442);
        // 1 × 99,99% = 0,9999 → 0
        assertThat(CampaignSettlementService.payoutAmount(true, 1, List.of(kpiTask("100", "99.99")))).isZero();
        // 7 × 50% × 50% = 1,75 → 1
        assertThat(CampaignSettlementService.payoutAmount(true, 7, List.of(kpiTask("50", "50"), kpiTask("50", "0"))))
                .isEqualTo(1);
    }

    @Test
    void kpiTaskIgnoresScoreAndManualTaskIgnoresPercent() {
        // Task KPI có điểm (dữ liệu cũ) → vẫn dùng % đạt; task chấm tay không có kpi → dùng điểm, bỏ qua %.
        assertThat(CampaignSettlementService.payoutAmount(true, 10_000, List.of(kpiTask("DONE", "100", "30", 10))))
                .isEqualTo(3_000);
        var manual = new CampaignGatewayPort.TaskInfo("DONE", new java.math.BigDecimal("100"), 5,
                new java.math.BigDecimal("100"), false);
        assertThat(CampaignSettlementService.payoutAmount(true, 10_000, List.of(manual))).isEqualTo(5_000);
    }

    @Test
    void kpiNeverPaysTaskThatIsNotDoneAndFixedModelIgnoresKpi() {
        assertThat(CampaignSettlementService.payoutAmount(true, 100_000,
                List.of(kpiTask("50", "100"), kpiTask("SUBMITTED", "50", "100", null)))).isEqualTo(50_000);
        // Giá cố định: Σ tỷ lệ task DONE, bỏ qua % KPI.
        assertThat(CampaignSettlementService.payoutAmount(false, 100_000,
                List.of(kpiTask("50", "10"), kpiTask("SUBMITTED", "50", "100", null)))).isEqualTo(50_000);
    }

    @Test
    void mixedKpiAndScoredTasksPayAndFinalize() {
        paid(100_000);
        // 60% chấm tay điểm 7 (42%) + 40% KPI đạt 85,5% (34,2%) = 76,2% của 50.000 = 38.100
        var inv = weighted(50_000, task("60", 7), kpiTask("40", "85.5"));
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement().satisfies(l -> {
            assertThat(l.amount()).isEqualTo(38_100);
            assertThat(l.payable()).isTrue();
            assertThat(l.blockReason()).isNull();
        });
        Payout p = payOne(inv.id());
        assertThat(p.getAmount()).isEqualTo(34_290); // 38.100 − phí 10%
        assertThat(p.getPlatformFee()).isEqualTo(3_810);
        assertThat(campaigns.finalized).containsExactly(inv.workspaceId());
    }

    @Test
    void kpiDoneTaskWithoutPercentBlocksSummaryAndPay() {
        paid(100_000);
        var waiting = weighted(10_000, task("50", 8), kpiTask("50", null));
        var both = weighted(10_000, task("40", null), kpiTask("30", null), kpiTask("30", "90"));
        Map<UUID, String> reasons = reasons();
        assertThat(reasons.get(waiting.id())).contains("1 nhiệm vụ chưa có % KPI").doesNotContain("chấm điểm");
        assertThat(reasons.get(both.id())).contains("1 nhiệm vụ chưa chấm điểm").contains("1 nhiệm vụ chưa có % KPI");
        assertThat(service.summary(campaignId, business, TOKEN).kocs())
                .allSatisfy(l -> assertThat(l.payable()).isFalse());
        assertThatThrownBy(() -> payOne(waiting.id()))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("chưa có % KPI");
        assertThat(campaigns.finalized).isEmpty();
        assertThat(payouts.created).isEmpty();
    }

    @Test
    void kpiTaskWithScoreButNoPercentStillBlocks() {
        // Task KPI không được chi theo điểm (dù dữ liệu có điểm) — phải có % đạt.
        paid(100_000);
        var inv = weighted(10_000, kpiTask("DONE", "100", null, 10));
        assertThat(reasons().get(inv.id())).contains("chưa có % KPI");
        assertThatThrownBy(() -> payOne(inv.id()))
                .hasMessageContaining("chưa có % KPI");
        assertThat(payouts.created).isEmpty();
    }

    @Test
    void kpiZeroPercentEverywhereHasNoPayout() {
        paid(100_000);
        var inv = weighted(50_000, kpiTask("50", "0"), task("50", 0));
        assertThat(reasons().get(inv.id())).contains("bằng 0").contains("KPI");
        assertThatThrownBy(() -> payOne(inv.id()))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("bằng 0");
        assertThat(campaigns.finalized).isEmpty();
        assertThat(payouts.created).isEmpty();
    }

    @Test
    void kpiPaysFromPercentAsFinalizedNotAsFirstRead() {
        paid(100_000);
        // Đọc lần đầu đạt 100%; Business chỉnh tay còn 40% ngay trước khi chốt → chi theo bản đã chốt.
        var inv = weighted(50_000, kpiTask("100", "100"));
        campaigns.afterFinalize.put(inv.workspaceId(), List.of(kpiTask("100", "40")));
        Payout p = payOne(inv.id());
        assertThat(p.getAmount()).isEqualTo(18_000); // 20.000 − phí 10%
        assertThat(p.getPlatformFee()).isEqualTo(2_000);
    }

    @Test
    void kpiRefusesWhenFinalizedTaskLostItsPercent() {
        paid(100_000);
        var inv = weighted(50_000, kpiTask("100", "100"));
        campaigns.afterFinalize.put(inv.workspaceId(), List.of(kpiTask("100", null)));
        assertThatThrownBy(() -> payOne(inv.id()))
                .hasMessageContaining("chưa có % KPI");
        assertThat(payouts.created).isEmpty();
    }

    @Test
    void kpiOverdueTaskCountsZeroAfterCampaignEndsWithoutNeedingPercent() {
        paid(100_000);
        // KPI task OVERDUE (chưa DONE, không có %) không chặn khi chiến dịch đã kết thúc, tính 0%.
        var inv = weighted(50_000, kpiTask("70", "50"), kpiTask("OVERDUE", "30", null, null));
        assertThat(reasons().get(inv.id())).contains("1/2");
        campaigns.status = "COMPLETED";
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement().satisfies(l -> {
            assertThat(l.amount()).isEqualTo(17_500); // 70% × 50% của 50.000
            assertThat(l.payable()).isTrue();
        });
        assertThat(payOne(inv.id()).getAmount()).isEqualTo(15_750);
    }

    // ------------------------------------------------------------------ dừng / huỷ giữa chừng: trả theo phần DONE

    @Test
    void stoppedCampaignPays60PercentWhenOnly60PercentDone() {
        paid(100_000);
        ended("CANCELLED", NOW);
        // 60% DONE điểm 10, 40% chưa làm (campaign dừng → không làm tiếp được) → 60% × 50.000
        var inv = cancelledWithWorkspace(50_000, task("60", 10),
                new CampaignGatewayPort.TaskInfo("PENDING", new java.math.BigDecimal("40"), null, null, false));
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.kocs()).singleElement().satisfies(l -> {
            assertThat(l.amount()).isEqualTo(30_000);
            assertThat(l.netAmount()).isEqualTo(27_000);
            assertThat(l.taskDone()).isEqualTo(1);
            assertThat(l.payable()).isTrue();
        });
        assertThat(summary.topUpAmount()).isZero();
        assertThat(payOne(inv.id()).getAmount()).isEqualTo(27_000);
        assertThat(campaigns.finalized).containsExactly(inv.workspaceId());
    }

    @Test
    void stoppedCampaignWithTaskWeightBelow100AndNoUndoneTasks() {
        paid(100_000);
        ended("CANCELLED", NOW);
        // Chỉ có task 30% DONE (tổng tỷ lệ 30%) → 30% × điểm 5/10 × 100.000 = 15.000
        var inv = cancelledWithWorkspace(100_000, task("30", 5));
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement()
                .satisfies(l -> assertThat(l.amount()).isEqualTo(15_000));
        assertThat(payOne(inv.id()).getAmount()).isEqualTo(13_500);
    }

    @Test
    void completedCampaignStillRequires100() {
        paid(100_000);
        ended("COMPLETED", NOW);
        var inv = weighted(50_000, task("60", 10));
        assertThat(reasons().get(inv.id())).contains("đúng 100%");
        assertThatThrownBy(() -> payOne(inv.id())).hasMessageContaining("100%");
    }

    @Test
    void stoppedCampaignHoldsMoneyUntilDoneTaskScored() {
        paid(100_000);
        ended("CANCELLED", NOW);
        var inv = cancelledWithWorkspace(50_000, task("60", null),
                new CampaignGatewayPort.TaskInfo("IN_PROGRESS", new java.math.BigDecimal("40"), null, null, false));
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundBlockReason()).contains("Còn 1 KOC chưa chốt được thù lao");
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN)).hasMessageContaining("chưa chốt");
        assertThatThrownBy(() -> payOne(inv.id()))
                .hasMessageContaining("chưa chấm điểm");
        // Business chấm 7 → 60% × 0,7 × 50.000 = 21.000
        campaigns.tasks.put(inv.workspaceId(), List.of(task("60", 7),
                new CampaignGatewayPort.TaskInfo("IN_PROGRESS", new java.math.BigDecimal("40"), null, null, false)));
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement()
                .satisfies(l -> assertThat(l.amount()).isEqualTo(21_000));
        assertThat(payOne(inv.id()).getAmount()).isEqualTo(18_900);
    }

    @Test
    void stoppedCampaignWithoutTasksOrDoneTasksOwesNothingAndRefundsAll() {
        paid(100_000);
        ended("CANCELLED", NOW);
        cancelledWithWorkspace(50_000); // chưa giao task nào
        cancelledWithWorkspace(50_000,
                new CampaignGatewayPort.TaskInfo("PENDING", new java.math.BigDecimal("100"), null, null, false));
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.topUpAmount()).isZero();
        assertThat(summary.refundBlockReason()).isNull();
        assertThat(service.refund(campaignId, business, TOKEN)).singleElement()
                .satisfies(p -> assertThat(p.getAmount()).isEqualTo(100_000));
    }

    @Test
    void stoppedCampaignUnderfundedInvoicesOnlyTheShortfall() {
        paid(10_000);
        ended("CANCELLED", NOW);
        // KOC A: 30.000 (60% của 50.000); KOC B: 20.000 (100% × 0,5 × 40.000) → cần 50.000, đã nạp 10.000
        var a = cancelledWithWorkspace(50_000, task("60", 10));
        cancelledWithWorkspace(40_000, task("100", 5));
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.topUpAmount()).isEqualTo(40_000);
        assertThat(summary.refundBlockReason()).isEqualTo("Còn 2 KOC đủ điều kiện nhận thù lao chưa được thanh toán");
        assertThat(reasons().get(a.id())).isEqualTo("Số tiền đã thanh toán cho chiến dịch không đủ");

        Payment invoice = service.createInvoice(campaignId, business, TOKEN);
        assertThat(invoice.getAmount()).isEqualTo(40_000);
        assertThat(service.createInvoice(campaignId, business, TOKEN).getId()).isEqualTo(invoice.getId()); // dùng lại
        paid(40_000);
        assertThat(service.summary(campaignId, business, TOKEN).topUpAmount()).isZero();
        assertThatThrownBy(() -> service.createInvoice(campaignId, business, TOKEN))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("không cần nạp thêm");

        // Trả A → còn nợ B: vẫn không hoàn được; trả B → không còn dư
        payOne(a.id());
        payouts.created.get(0).forceStatus(PayoutStatus.SUCCEEDED);
        assertThat(service.summary(campaignId, business, TOKEN).topUpAmount()).isZero();
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN)).hasMessageContaining("Còn 1 KOC");
    }

    @Test
    void stoppedCampaignTopUpCountsPayoutsAlreadyReserved() {
        paid(30_000);
        ended("CANCELLED", NOW);
        var a = cancelledWithWorkspace(50_000, task("60", 10)); // 30.000
        cancelledWithWorkspace(50_000, task("40", 10)); // 20.000
        payOne(a.id()); // giữ 30.000
        assertThat(service.summary(campaignId, business, TOKEN).topUpAmount()).isEqualTo(20_000);
        // A bị trả lại → lại nợ A: thiếu 50.000
        payouts.created.get(0).forceStatus(PayoutStatus.REVERSED);
        assertThat(service.summary(campaignId, business, TOKEN).topUpAmount()).isEqualTo(20_000);
        paid(20_000);
        assertThat(service.summary(campaignId, business, TOKEN).topUpAmount()).isZero();
    }

    @Test
    void budgetChangeCancelsStaleOpenInvoiceBeforeNewOne() {
        Payment old = service.createInvoice(campaignId, business, TOKEN); // 100.000, chưa trả
        campaigns.budget = 150_000L; // Business tăng ngân sách khi link cũ còn hạn
        Payment fresh = service.createInvoice(campaignId, business, TOKEN);
        assertThat(fresh.getAmount()).isEqualTo(150_000);
        assertThat(payments.cancelled).containsExactly(old.getId()); // không để 2 link cùng trả được
        assertThat(service.summary(campaignId, business, TOKEN).openInvoice().getId()).isEqualTo(fresh.getId());
        // Cùng số → dùng lại link, không huỷ thêm
        assertThat(service.createInvoice(campaignId, business, TOKEN).getId()).isEqualTo(fresh.getId());
        assertThat(payments.cancelled).containsExactly(old.getId());
    }

    // ------------------------------------------------------------------ hoá đơn nạp tiền về trễ

    /** Hoá đơn đã huỷ / hết hạn mà PayOS vẫn báo đã nhận tiền (như PaymentService.handleWebhook). */
    private static void latePay(Payment invoice) {
        invoice.markPaid("FT-LATE", NOW, NOW);
    }

    @Test
    void lateCancelledInvoiceCountsOnceAndReplacesStaleOpenLink() {
        Payment old = service.createInvoice(campaignId, business, TOKEN); // 100.000
        campaigns.budget = 150_000L;
        Payment fresh = service.createInvoice(campaignId, business, TOKEN); // 150.000, link cũ bị huỷ
        assertThat(paymentRepo.findById(old.getId()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.CANCELLED);

        latePay(old); // Business đã trả link cũ trước khi bị huỷ
        assertThat(old.isLatePaid()).isTrue();
        assertThat(old.getLateFromStatus()).isEqualTo(PaymentStatus.CANCELLED);
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.paidAmount()).isEqualTo(100_000); // tính vào số đã nạp
        // Link 150.000 vẫn trả về (FE tự so với phần còn thiếu 50.000); tạo hoá đơn sẽ thay link
        assertThat(summary.openInvoice().getId()).isEqualTo(fresh.getId());

        // Webhook lặp: đã PAID → không cộng lần hai
        assertThatThrownBy(() -> latePay(old)).isInstanceOf(InvalidPaymentStateException.class);
        assertThat(service.summary(campaignId, business, TOKEN).paidAmount()).isEqualTo(100_000);

        Payment rest = service.createInvoice(campaignId, business, TOKEN);
        assertThat(rest.getAmount()).isEqualTo(50_000);
        assertThat(payments.cancelled).containsExactly(old.getId(), fresh.getId());
        assertThat(service.summary(campaignId, business, TOKEN).openInvoice().getId()).isEqualTo(rest.getId());
    }

    @Test
    void lateInvoiceFullyFundingCampaignCancelsOpenLink() {
        Payment old = service.createInvoice(campaignId, business, TOKEN); // 100.000
        payments.cancel(old.getId(), "đổi ý", business);
        Payment fresh = service.createInvoice(campaignId, business, TOKEN); // 100.000 mới
        latePay(old);

        assertThatThrownBy(() -> service.createInvoice(campaignId, business, TOKEN))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("đủ");
        // Link mới còn mở bị huỷ → Business không trả thêm 100.000 lần nữa
        assertThat(paymentRepo.findById(fresh.getId()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.CANCELLED);
        assertThat(service.summary(campaignId, business, TOKEN).openInvoice()).isNull();
        assertThat(service.summary(campaignId, business, TOKEN).paidAmount()).isEqualTo(100_000);
    }

    @Test
    void cancelFailureOfOpenLinkDoesNotHideFullyFundedMessage() {
        Payment old = service.createInvoice(campaignId, business, TOKEN);
        payments.cancel(old.getId(), "đổi ý", business);
        service.createInvoice(campaignId, business, TOKEN);
        latePay(old);
        payments.failCancel = true; // PayOS lỗi khi huỷ link
        assertThatThrownBy(() -> service.createInvoice(campaignId, business, TOKEN))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessageContaining("đủ");
    }

    @Test
    void lateInvoiceAfterRefundDoneIsRefundableAgain() {
        paid(100_000);
        ended("COMPLETED", NOW.minus(Duration.ofDays(1)));
        assertThat(service.refund(campaignId, business, TOKEN)).singleElement()
                .satisfies(r -> assertThat(r.getAmount()).isEqualTo(100_000));
        payouts.created.get(0).forceStatus(PayoutStatus.SUCCEEDED);
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).isEqualTo("Đã hoàn tiền");

        // Hoá đơn EXPIRED về trễ sau khi đã hoàn xong
        Payment expired = Payment.newPending(77L, business.userId(), businessId,
                CampaignSettlementUseCase.INVOICE_REFERENCE, campaignId, 40_000, "KOCSYNC", NOW.minusSeconds(60),
                NOW.minus(Duration.ofMinutes(16)));
        expired.applyGatewayStatus(PaymentStatus.EXPIRED, NOW);
        paymentRepo.save(expired);
        latePay(expired);
        assertThat(expired.getLateFromStatus()).isEqualTo(PaymentStatus.EXPIRED);

        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.paidAmount()).isEqualTo(140_000);
        assertThat(summary.refundableAmount()).isEqualTo(40_000);
        assertThat(summary.refundBlockReason()).isNull();
        Payout again = service.refund(campaignId, business, TOKEN).get(0);
        assertThat(again.getAmount()).isEqualTo(40_000);
        assertThat(again.getSourceId()).isEqualTo(campaignId + ":2"); // không đè lệnh hoàn đã chạy
        payouts.created.get(1).forceStatus(PayoutStatus.SUCCEEDED);
        summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundableAmount()).isZero();
        assertThat(summary.refundedAmount()).isEqualTo(140_000);
        assertThat(summary.refundBlockReason()).isEqualTo("Đã hoàn tiền");
    }

    @Test
    void lateInvoiceOnCancelledCampaignAfterRefundIsRefundableOnce() {
        paid(50_000);
        ended("CANCELLED", NOW);
        service.refund(campaignId, business, TOKEN);
        payouts.created.get(0).forceStatus(PayoutStatus.SUCCEEDED);
        Payment cancelledLink = Payment.newPending(78L, business.userId(), businessId,
                CampaignSettlementUseCase.INVOICE_REFERENCE, campaignId, 30_000, "KOCSYNC",
                NOW.plus(Duration.ofMinutes(15)), NOW);
        cancelledLink.cancel("đổi ý", business.userId(), NOW);
        paymentRepo.save(cancelledLink);
        latePay(cancelledLink);

        assertThat(service.summary(campaignId, business, TOKEN).topUpAmount()).isZero();
        assertThat(service.refund(campaignId, business, TOKEN).get(0).getAmount()).isEqualTo(30_000);
        // Đang hoàn phần trễ → không hoàn lần hai
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN)).hasMessageContaining("Đang hoàn");
        payouts.created.get(1).forceStatus(PayoutStatus.SUCCEEDED);
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN)).hasMessageContaining("Đã hoàn tiền");
    }

    @Test
    void lateInvoiceBelowMinimumAfterRefundStaysBlocked() {
        paid(50_000);
        ended("COMPLETED", NOW.minus(Duration.ofDays(1)));
        service.refund(campaignId, business, TOKEN);
        payouts.created.get(0).forceStatus(PayoutStatus.SUCCEEDED);
        Payment tiny = Payment.newPending(79L, business.userId(), businessId,
                CampaignSettlementUseCase.INVOICE_REFERENCE, campaignId, MIN_PAYOUT - 1, "KOCSYNC", null, NOW);
        tiny.cancel("x", business.userId(), NOW);
        paymentRepo.save(tiny);
        latePay(tiny);
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).contains("dưới mức chi tối thiểu");
    }

    @Test
    void stoppedCampaignCancelsStaleBudgetInvoiceBeforeTopUp() {
        Payment budgetLink = service.createInvoice(campaignId, business, TOKEN); // 100.000 theo ngân sách, chưa trả
        ended("CANCELLED", NOW);
        cancelledWithWorkspace(50_000, task("60", 10)); // nợ 30.000
        Payment topUp = service.createInvoice(campaignId, business, TOKEN);
        assertThat(topUp.getAmount()).isEqualTo(30_000);
        assertThat(payments.cancelled).containsExactly(budgetLink.getId());
        assertThat(service.summary(campaignId, business, TOKEN).openInvoice().getId()).isEqualTo(topUp.getId());
    }

    @Test
    void failedPayoutExpiryUsesCompletedAtNotLaterSync() {
        paid(200_000);
        var inv = kocWithFailedPayout(PayoutStatus.FAILED, NOW.minus(UNCLAIMED_AFTER));
        ended("COMPLETED", NOW.minus(Duration.ofDays(40)));
        // Sync / webhook lặp lại đổi updatedAt nhưng không đổi lúc thất bại (completedAt) → vẫn nhả tiền
        var m = payouts.created.get(0);
        m.updatedAt = null;
        m.completedAt = NOW.minus(UNCLAIMED_AFTER);
        m.syncedUpdatedAt = NOW;
        assertThat(line(inv.id()).released()).isTrue();
    }

    @Test
    void weightAbove100OnCancelledNeverPaysMoreThanFee() {
        paid(200_000);
        ended("CANCELLED", NOW);
        var inv = cancelledWithWorkspace(50_000, task("80", 10), task("40", 10)); // dữ liệu lỗi 120%
        assertThat(service.summary(campaignId, business, TOKEN).kocs()).singleElement()
                .satisfies(l -> assertThat(l.amount()).isEqualTo(50_000));
        assertThat(inv).isNotNull();
    }

    @Test
    void stoppedCampaignNothingOwedCannotInvoice() {
        paid(10_000);
        ended("CANCELLED", NOW);
        assertThatThrownBy(() -> service.createInvoice(campaignId, business, TOKEN))
                .hasMessageContaining("không cần nạp thêm");
        paymentRepo.all.clear();
        cancelledWithWorkspace(50_000, task("100", 10));
        assertThat(service.createInvoice(campaignId, business, TOKEN).getAmount()).isEqualTo(50_000);
    }

    @Test
    void refundAfterPayingKocsOnStoppedCampaignExcludesKocShare() {
        paid(100_000);
        ended("CANCELLED", NOW);
        var inv = cancelledWithWorkspace(50_000, task("60", 10));
        payOne(inv.id());
        payouts.created.get(0).forceStatus(PayoutStatus.SUCCEEDED);
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundableAmount()).isEqualTo(70_000);
        assertThat(service.refund(campaignId, business, TOKEN)).singleElement()
                .satisfies(p -> assertThat(p.getAmount()).isEqualTo(70_000));
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).isEqualTo("Đang hoàn tiền");
    }

    // ------------------------------------------------------------------ hoàn tiền chia theo hạn mức một lệnh chi

    @Test
    void splitRefundMath() {
        assertThat(CampaignSettlementService.splitRefund(300_000_000, 50_000_000)).hasSize(6)
                .containsOnly(50_000_000L);
        assertThat(CampaignSettlementService.splitRefund(100_001_000, 50_000_000))
                .containsExactly(33_333_667L, 33_333_667L, 33_333_666L);
        assertThat(CampaignSettlementService.splitRefund(50_000_000, 50_000_000)).containsExactly(50_000_000L);
        assertThat(CampaignSettlementService.splitRefund(50_000_001, 50_000_000))
                .containsExactly(25_000_001L, 25_000_000L);
        assertThat(CampaignSettlementService.splitRefund(49_999_999, 50_000_000)).containsExactly(49_999_999L);
        assertThat(CampaignSettlementService.splitRefund(0, 50_000_000)).isEmpty();
    }

    @Test
    void refund300MillionCreatesSixPartsEachAtMax() {
        paid(300_000_000);
        ended("COMPLETED", NOW);
        List<Payout> parts = service.refund(campaignId, business, TOKEN);
        assertThat(parts).hasSize(6).allSatisfy(p -> {
            assertThat(p.getAmount()).isEqualTo(MAX_PAYOUT);
            assertThat(p.getSourceType()).isEqualTo("CAMPAIGN_REFUND");
        });
        assertThat(parts).extracting(Payout::getSourceId).containsExactly(campaignId.toString(),
                campaignId + ":2", campaignId + ":3", campaignId + ":4", campaignId + ":5", campaignId + ":6");
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refunds()).hasSize(6);
        assertThat(summary.refundingAmount()).isEqualTo(300_000_000);
        assertThat(summary.refundableAmount()).isZero();
        assertThat(summary.refundBlockReason()).isEqualTo("Đang hoàn tiền");
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN)).hasMessage("Đang hoàn tiền");

        payouts.created.forEach(m -> m.forceStatus(PayoutStatus.SUCCEEDED));
        summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundedAmount()).isEqualTo(300_000_000);
        assertThat(summary.refundingAmount()).isZero();
        assertThat(summary.refundBlockReason()).isEqualTo("Đã hoàn tiền");
    }

    @Test
    void refundOddAmountCreatesThreeEvenParts() {
        paid(100_001_000);
        ended("COMPLETED", NOW);
        assertThat(service.refund(campaignId, business, TOKEN)).extracting(Payout::getAmount)
                .containsExactly(33_333_667L, 33_333_667L, 33_333_666L);
        assertThat(payouts.guardRuns).isEqualTo(3);
    }

    @Test
    void refundExactlyMaxOrBelowIsOnePart() {
        paid(MAX_PAYOUT);
        ended("COMPLETED", NOW);
        assertThat(service.refund(campaignId, business, TOKEN)).singleElement().satisfies(p -> {
            assertThat(p.getAmount()).isEqualTo(MAX_PAYOUT);
            assertThat(p.getSourceId()).isEqualTo(campaignId.toString());
        });
    }

    @Test
    void refundBelowMinimumIsBlocked() {
        paid(1_500);
        ended("COMPLETED", NOW);
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason())
                .isEqualTo("Số dư 1500đ dưới mức chi tối thiểu 2000đ — không hoàn được");
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN)).hasMessageContaining("tối thiểu");
    }

    @Test
    void failedRefundPartIsRetriedForOnlyThatPart() {
        paid(150_000_000);
        ended("COMPLETED", NOW);
        service.refund(campaignId, business, TOKEN);
        payouts.created.get(0).forceStatus(PayoutStatus.SUCCEEDED);
        payouts.created.get(1).forceStatus(PayoutStatus.FAILED); // vd. PayOS "vượt hạn mức/ngày"
        // Phần 3 còn đang chuyển → chờ
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).isEqualTo("Đang hoàn tiền");
        payouts.created.get(2).forceStatus(PayoutStatus.SUCCEEDED);
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundBlockReason()).isNull();
        assertThat(summary.refundableAmount()).isEqualTo(50_000_000);
        assertThat(summary.refundedAmount()).isEqualTo(100_000_000);
        assertThat(summary.refunds()).hasSize(3);

        List<Payout> retry = service.refund(campaignId, business, TOKEN);
        assertThat(retry).singleElement().satisfies(p -> {
            assertThat(p.getAmount()).isEqualTo(50_000_000);
            assertThat(p.getSourceId()).isEqualTo(campaignId + ":2"); // dùng lại chỗ của phần lỗi
        });
        summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundableAmount()).isZero();
        assertThat(summary.refundingAmount()).isEqualTo(50_000_000);
        assertThat(summary.refunds()).hasSize(4);
    }

    @Test
    void failedFirstPartOfLegacySingleRefundIsRetriedOnCampaignIdSource() {
        paid(100_000);
        ended("COMPLETED", NOW);
        service.refund(campaignId, business, TOKEN);
        payouts.created.get(0).forceStatus(PayoutStatus.REVERSED);
        assertThat(service.refund(campaignId, business, TOKEN)).singleElement()
                .satisfies(p -> assertThat(p.getSourceId()).isEqualTo(campaignId.toString()));
    }

    @Test
    void refundGuardStopsWhenBalanceChangesBeforeFirstPart() {
        paid(120_000_000);
        ended("COMPLETED", NOW);
        paymentRepo.onLock = () -> paid(1_000);
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN)).hasMessageContaining("vừa thay đổi");
        assertThat(payouts.created).isEmpty();
        // Tải lại: hoàn đủ 120.001.000 thành 3 phần, không bao giờ quá số còn lại
        List<Payout> parts = service.refund(campaignId, business, TOKEN);
        assertThat(parts.stream().mapToLong(Payout::getAmount).sum()).isEqualTo(120_001_000);
        assertThat(parts).allSatisfy(p -> assertThat(p.getAmount()).isLessThanOrEqualTo(MAX_PAYOUT));
    }

    @Test
    void refundStillBlockedWhileKocOwed() {
        paid(300_000_000);
        ended("COMPLETED", NOW);
        accepted(1_000_000, "DONE");
        assertThatThrownBy(() -> service.refund(campaignId, business, TOKEN)).hasMessageContaining("Còn 1 KOC");
        assertThat(payouts.created).isEmpty();
    }

    // ------------------------------------------------------------------ chi KOC bị trả lại quá hạn

    private static final String FAILED_EXPIRED = "Chi bị trả lại, quá hạn 30 ngày — đã nhả tiền cho Business";

    /** KOC DONE đủ 100.000 (giá cố định cũ), đã khai tài khoản; lệnh chi đầu bị {@code status} lúc {@code at}. */
    private CampaignGatewayPort.InvitationInfo kocWithFailedPayout(PayoutStatus status, Instant at) {
        var inv = accepted(100_000, "DONE");
        campaigns.status = "ACTIVE";
        payOne(inv.id());
        payouts.created.get(payouts.created.size() - 1).forceStatus(status, at);
        return inv;
    }

    @ParameterizedTest
    @EnumSource(value = PayoutStatus.class, names = {"FAILED", "REVERSED"})
    void failedPayoutOlderThanUnclaimedReleasesMoney(PayoutStatus status) {
        paid(200_000);
        var inv = kocWithFailedPayout(status, NOW.minus(UNCLAIMED_AFTER)); // đúng mốc → hết giữ
        ended("COMPLETED", NOW.minus(Duration.ofDays(40)));
        var summary = service.summary(campaignId, business, TOKEN);
        // Đã nhả (không còn là nợ, hoàn được) nhưng Business chưa hoàn → tiền vẫn còn, vẫn chi lại được
        assertThat(summary.kocs()).singleElement().satisfies(l -> {
            assertThat(l.released()).isTrue();
            assertThat(l.payable()).isTrue();
            assertThat(l.blockReason()).isNull();
        });
        assertThat(summary.refundBlockReason()).isNull();
        assertThat(service.refund(campaignId, business, TOKEN)).singleElement()
                .satisfies(p -> assertThat(p.getAmount()).isEqualTo(200_000));
        // Đã hoàn → chặn theo đơn, không chốt điểm, không tạo lệnh chi
        int finalized = campaigns.finalized.size();
        assertThat(reasons().get(inv.id())).isEqualTo("Khoản này đã hoàn cho Business");
        assertThatThrownBy(() -> payOne(inv.id()))
                .isInstanceOf(InvalidPaymentStateException.class).hasMessage("Khoản này đã hoàn cho Business");
        assertThat(campaigns.finalized).hasSize(finalized);
    }

    @Test
    void failedPayoutOneSecondBeforeDeadlineStillOwed() {
        paid(200_000);
        var inv = kocWithFailedPayout(PayoutStatus.FAILED, NOW.minus(UNCLAIMED_AFTER).plusSeconds(1));
        ended("COMPLETED", NOW.minus(Duration.ofDays(40)));
        assertThat(reasons().get(inv.id())).isNull();
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason())
                .isEqualTo("Còn 1 KOC đủ điều kiện nhận thù lao chưa được thanh toán");
    }

    @Test
    void failedPayoutDeadlineCountsFromCampaignEndWhenLater() {
        paid(200_000);
        var inv = kocWithFailedPayout(PayoutStatus.FAILED, NOW.minus(Duration.ofDays(60)));
        ended("COMPLETED", NOW.minus(UNCLAIMED_AFTER).plusSeconds(1)); // kết thúc sau lúc lỗi, chưa đủ 30 ngày
        assertThat(reasons().get(inv.id())).isNull();
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).contains("Còn 1 KOC");
        assertThat(line(inv.id()).released()).isFalse();
        ended("COMPLETED", NOW.minus(UNCLAIMED_AFTER));
        assertThat(line(inv.id()).released()).isTrue();
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).isNull();
        // Không biết lúc kết thúc → coi như chưa quá hạn
        ended("COMPLETED", null);
        assertThat(line(inv.id()).released()).isFalse();
        assertThat(reasons().get(inv.id())).isNull();
    }

    @Test
    void newPayoutBeforeDeadlineKeepsKocOwed() {
        paid(200_000);
        var inv = kocWithFailedPayout(PayoutStatus.FAILED, NOW.minus(Duration.ofDays(45)));
        // KOC sửa tài khoản, Business chi lại (trước hạn) → lệnh mới lại lỗi gần đây → vẫn nợ
        payOne(inv.id());
        payouts.created.get(1).forceStatus(PayoutStatus.FAILED, NOW.minus(Duration.ofDays(1)));
        ended("COMPLETED", NOW.minus(Duration.ofDays(50)));
        assertThat(reasons().get(inv.id())).isNull();
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).contains("Còn 1 KOC");
        // Lệnh mới đang chạy → giữ tiền, chặn hoàn
        payouts.created.get(1).forceStatus(PayoutStatus.PROCESSING);
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason())
                .isEqualTo("Còn khoản chi cho KOC đang chuyển");
    }

    @Test
    void succeededPayoutIsNotAffectedByFailedExpiry() {
        paid(200_000);
        var inv = kocWithFailedPayout(PayoutStatus.SUCCEEDED, NOW.minus(Duration.ofDays(90)));
        ended("COMPLETED", NOW.minus(Duration.ofDays(90)));
        assertThat(reasons().get(inv.id())).isEqualTo("Đã thanh toán");
        assertThat(service.summary(campaignId, business, TOKEN).refundableAmount()).isEqualTo(100_000);
    }

    @Test
    void failedPayoutOnActiveCampaignNeverExpires() {
        paid(200_000);
        var inv = kocWithFailedPayout(PayoutStatus.FAILED, NOW.minus(Duration.ofDays(90)));
        assertThat(reasons().get(inv.id())).isNull();
    }

    @Test
    void releasedFailedPayoutNeverEatsMoneyOwedToOtherKocs() {
        paid(150_000);
        var a = kocWithFailedPayout(PayoutStatus.FAILED, NOW.minus(UNCLAIMED_AFTER)); // 100.000, đã nhả
        var b = accepted(60_000, "DONE"); // còn nợ
        ended("COMPLETED", NOW.minus(Duration.ofDays(40)));
        // 150.000 − nợ b 60.000 = 90.000 < 100.000 → a không chi được, chưa có hoàn tiền
        assertThat(line(a.id()).payable()).isFalse();
        assertThat(line(a.id()).blockReason()).isEqualTo(FAILED_EXPIRED);
        int finalized = campaigns.finalized.size();
        assertThatThrownBy(() -> payOne(a.id())).isInstanceOf(InvalidPaymentStateException.class)
                .hasMessageContaining("đang giữ để trả các KOC khác");
        assertThat(campaigns.finalized).hasSize(finalized);
        assertThat(payouts.created).hasSize(1);
        // b vẫn được trả; sau đó a cũng không đủ (90.000 còn lại)
        assertThat(line(b.id()).payable()).isTrue();
        assertThat(payOne(b.id()).getAmount()).isEqualTo(54_000);
        assertThatThrownBy(() -> payOne(a.id())).hasMessageContaining("không đủ");
    }

    @Test
    void releasedFailedPayoutPaysExactlyWhenLeftoverCoversIt() {
        paid(160_000);
        var a = kocWithFailedPayout(PayoutStatus.REVERSED, NOW.minus(UNCLAIMED_AFTER));
        var b = accepted(60_000, "DONE");
        ended("COMPLETED", NOW.minus(Duration.ofDays(40)));
        // 160.000 − 60.000 = 100.000 = đúng khoản a
        assertThat(line(a.id()).payable()).isTrue();
        assertThat(payOne(a.id()).getAmount()).isEqualTo(90_000);
        assertThat(payOne(b.id()).getAmount()).isEqualTo(54_000);
    }

    @Test
    void lateAccountAfterRefundPaidOnlyWhileMoneyLeftInOrder() {
        campaigns.budget = 200_000L;
        paid(100_000);
        ended("CANCELLED", NOW.minus(UNCLAIMED_AFTER));
        var x = acceptedWithoutAccount(30_000);
        var y = acceptedWithoutAccount(50_000);
        assertThat(service.refund(campaignId, business, TOKEN).get(0).getAmount()).isEqualTo(100_000);
        payouts.created.get(0).forceStatus(PayoutStatus.SUCCEEDED);
        paid(60_000); // nạp thêm sau khi hoàn
        accounts.put(x.kocId(), new KocPayoutAccountPort.PayoutAccount("970415", "0123456789", "A"));
        accounts.put(y.kocId(), new KocPayoutAccountPort.PayoutAccount("970415", "0123456789", "B"));
        var summary = service.summary(campaignId, business, TOKEN);
        // x (30.000) còn tiền phủ → nợ như thường; y (50.000) không còn đủ → đã hoàn cho Business, không đòi nạp
        assertThat(summary.kocs()).filteredOn(l -> l.invitationId().equals(x.id())).singleElement()
                .satisfies(l -> {
                    assertThat(l.payable()).isTrue();
                    assertThat(l.released()).isFalse();
                });
        assertThat(summary.kocs()).filteredOn(l -> l.invitationId().equals(y.id())).singleElement()
                .satisfies(l -> {
                    assertThat(l.payable()).isFalse();
                    assertThat(l.released()).isTrue();
                    assertThat(l.blockReason()).isEqualTo("Khoản này đã hoàn cho Business");
                });
        assertThat(summary.refundBlockReason()).isEqualTo("Còn 1 KOC đủ điều kiện nhận thù lao chưa được thanh toán");
        assertThat(summary.topUpAmount()).isZero();
        assertThat(summary.kocDueAmount()).isEqualTo(30_000);
        assertThatThrownBy(() -> payOne(y.id())).hasMessage("Khoản này đã hoàn cho Business");
        assertThat(payOne(x.id()).getAmount()).isEqualTo(27_000);
        assertThat(service.summary(campaignId, business, TOKEN).refundableAmount()).isEqualTo(30_000);
    }

    @Test
    void lateAccountWithoutAnyRefundIsOwedAsBefore() {
        paid(100_000);
        ended("COMPLETED", NOW.minus(Duration.ofDays(60)));
        var inv = accepted(30_000, "DONE"); // có tài khoản, Business chưa trả sau 60 ngày
        assertThat(line(inv.id()).released()).isFalse();
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).contains("Còn 1 KOC");
        assertThat(payOne(inv.id()).getAmount()).isEqualTo(27_000);
    }

    @Test
    void releasedPayoutWaitsWhileAnotherKocAwaitsWeights() {
        paid(200_000);
        var a = kocWithFailedPayout(PayoutStatus.FAILED, NOW.minus(UNCLAIMED_AFTER)); // 100.000, đã nhả
        var b = accepted(50_000);
        campaigns.tasks.put(b.workspaceId(), List.of(
                new CampaignGatewayPort.TaskInfo("DONE", new java.math.BigDecimal("50"), null, null, false),
                new CampaignGatewayPort.TaskInfo("DONE", new java.math.BigDecimal("40"), null, null, false)));
        ended("COMPLETED", NOW.minus(Duration.ofDays(40)));
        // b chờ chỉnh tỷ lệ (chưa biết số tiền) → a chưa được dùng tiền
        assertThat(line(a.id()).blockReason()).isEqualTo(CampaignSettlementService.HELD_FOR_PENDING);
        assertThat(service.summary(campaignId, business, TOKEN).refundBlockReason()).contains("tổng tỷ lệ");
        int finalized = campaigns.finalized.size();
        assertThatThrownBy(() -> payOne(a.id())).hasMessage(CampaignSettlementService.HELD_FOR_PENDING);
        assertThat(campaigns.finalized).hasSize(finalized);
        // b chốt 100% → a chi được (200.000 − 50.000 ≥ 100.000)
        campaigns.tasks.put(b.workspaceId(), List.of(
                new CampaignGatewayPort.TaskInfo("DONE", new java.math.BigDecimal("60"), null, null, false),
                new CampaignGatewayPort.TaskInfo("DONE", new java.math.BigDecimal("40"), null, null, false)));
        assertThat(line(a.id()).payable()).isTrue();
        assertThat(payOne(a.id()).getAmount()).isEqualTo(90_000);
    }

    @Test
    void concurrentRequestCreatingSamePartIsRejectedAfterLock() {
        paid(100_000);
        var inv = accepted(30_000, "DONE");
        // Request song song lưu lệnh cho đúng phần này ngay trước khi request này lấy khoá
        paymentRepo.onLock = () -> payouts.create(new CreatePayoutCommand(27_000, "X", "970415", "0123456789",
                List.of(), CampaignSettlementUseCase.PAYOUT_SOURCE, inv.id().toString(), inv.kocId(), 3_000), "other");
        assertThatThrownBy(() -> payOne(inv.id())).isInstanceOf(InvalidPaymentStateException.class)
                .hasMessageContaining("Đã có lệnh chi cho phần này");
        assertThat(payouts.created).hasSize(1);
        assertThat(service.summary(campaignId, business, TOKEN).reservedAmount()).isEqualTo(30_000);
    }

    @Test
    void heldPartNotMatchingCurrentSplitIsNeverTopUpped() {
        var inv = bigKoc();
        // Dữ liệu lệch: phần 1 đã chi 50.000.000 (không khớp kế hoạch 3 × 40.000.000)
        payouts.create(new CreatePayoutCommand(50_000_000, "X", "970415", "0123456789", List.of(),
                CampaignSettlementUseCase.PAYOUT_SOURCE, inv.id().toString(), inv.kocId(), 0), "old");
        assertThatThrownBy(() -> service.payKoc(campaignId, inv.id(), business, TOKEN))
                .hasMessageContaining("đã đổi so với các phần đã chi");
        assertThat(payouts.created).hasSize(1);
    }

    // ------------------------------------------------------------------ tổng phải trả KOC (chiến dịch đã dừng)

    @Test
    void kocDueAmountIsPaidPlusInFlightPlusOwedWithoutRefunds() {
        paid(100_000);
        var a = accepted(30_000, "DONE");
        var b = accepted(20_000, "DONE");
        var c = accepted(10_000, "DONE");
        payOne(a.id());
        payouts.created.get(0).forceStatus(PayoutStatus.SUCCEEDED);
        payOne(b.id()); // đang chuyển
        ended("CANCELLED", NOW);
        var summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.kocDueAmount()).isEqualTo(60_000);
        assertThat(summary.budget()).isEqualTo(100_000);
        // lệnh chi lỗi không tính; lệnh hoàn tiền không tính
        payouts.created.get(1).forceStatus(PayoutStatus.FAILED, NOW);
        assertThat(service.summary(campaignId, business, TOKEN).kocDueAmount()).isEqualTo(60_000); // b lại là nợ
        payOne(b.id());
        payouts.created.get(2).forceStatus(PayoutStatus.SUCCEEDED);
        payOne(c.id());
        payouts.created.get(3).forceStatus(PayoutStatus.SUCCEEDED);
        service.refund(campaignId, business, TOKEN);
        summary = service.summary(campaignId, business, TOKEN);
        assertThat(summary.refundingAmount()).isEqualTo(40_000);
        assertThat(summary.kocDueAmount()).isEqualTo(60_000);
    }

    @Test
    void kocDueAmountZeroWhenNothingOwed() {
        paid(100_000);
        ended("CANCELLED", NOW);
        accepted(30_000, "SUBMITTED"); // không task DONE → không có khoản chi
        assertThat(service.summary(campaignId, business, TOKEN).kocDueAmount()).isZero();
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
        Long budget = 100_000L;
        /** Lúc kết thúc / huỷ campaign-service trả về (null = không biết). */
        Instant endedAt;
        /** Chạy một lần ngay khi chốt điểm (mô phỏng request song song chen vào giữa kiểm tiền và transaction). */
        Runnable onFinalize;

        @Override
        public CampaignInfo campaign(UUID id, String bearerToken) {
            assertThat(bearerToken).isEqualTo(TOKEN);
            return new CampaignInfo(id, businessId, "CMP-0001", "Kem chong nang", status, budget, paymentModel,
                    endedAt);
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
            if (onFinalize != null) {
                Runnable r = onFinalize;
                onFinalize = null;
                r.run();
            }
            if (afterFinalize.containsKey(workspaceId)) {
                tasks.put(workspaceId, afterFinalize.get(workspaceId));
            }
        }
    }

    private static final class FakePaymentRepo implements PaymentRepositoryPort {
        final List<Payment> all = new ArrayList<>();
        /** Chạy một lần khi khoá invoice trong transaction (mô phỏng số dư đổi giữa lúc tính và lúc ghi). */
        Runnable onLock;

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
            if (onLock != null) {
                Runnable r = onLock;
                onLock = null;
                r.run();
            }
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
        @Override public CampaignFunding campaignFunding(UUID campaignId) { throw new UnsupportedOperationException(); }
        @Override public List<PaymentTransaction> transactions(UUID id, Actor actor) { return List.of(); }
        final List<UUID> cancelled = new ArrayList<>();
        boolean failCancel;

        @Override
        public Payment cancel(UUID id, String reason, Actor actor) {
            if (failCancel) {
                throw new com.influencer.payment.core.domain.exception.PayosException("PayOS lỗi");
            }
            cancelled.add(id);
            Payment p = repo.findById(id).orElseThrow();
            p.cancel(reason, actor.userId(), NOW);
            return repo.save(p);
        }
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
                    && !p.status.releasesFunds());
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
                String sid = m.payout.getSourceId();
                String base = sid != null && sid.contains(":") ? sid.substring(0, sid.indexOf(':')) : sid;
                if (sourceType.equals(m.payout.getSourceType()) && (sourceIds.contains(sid) || sourceIds.contains(base))) {
                    out.add(m.view());
                }
            }
            return out;
        }

        @Override
        public List<Payout> allBySourceFamily(String sourceType, String baseId) {
            List<Payout> out = new ArrayList<>();
            for (int i = created.size() - 1; i >= 0; i--) {
                MutablePayout m = created.get(i);
                String sid = m.payout.getSourceId();
                if (sourceType.equals(m.payout.getSourceType()) && sid != null
                        && (sid.equals(baseId) || sid.startsWith(baseId + ":"))) {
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
        /** Lúc lệnh chi chuyển trạng thái (null = giữ gốc): đặt cả completedAt lẫn updatedAt. */
        Instant updatedAt;
        /** Ghi đè riêng completedAt / updatedAt (mô phỏng sync sau khi đã ở trạng thái cuối). */
        Instant completedAt;
        Instant syncedUpdatedAt;

        MutablePayout(Payout payout) {
            this.payout = payout;
            this.status = payout.getStatus();
        }

        void forceStatus(PayoutStatus s) {
            status = s;
        }

        void forceStatus(PayoutStatus s, Instant at) {
            status = s;
            updatedAt = at;
        }

        Payout view() {
            Payout p = payout;
            return Payout.restore(p.getId(), p.getReferenceId(), p.getAmount(), p.getDescription(), p.getToBin(),
                    p.getToAccountNumber(), p.getCategory(), p.getSourceType(), p.getSourceId(),
                    p.getRecipientKocId(), p.getRequestedBy(), p.getCreatedAt(), status, p.getPayosPayoutId(),
                    p.getPayosApprovalState(), p.getPayosTransactionState(), p.getToAccountName(),
                    p.getBankReference(), p.getErrorCode(), p.getErrorMessage(), p.getSubmitAttempts(),
                    p.getLastAttemptAt(), p.getLastSyncedAt(),
                    completedAt != null ? completedAt : updatedAt != null ? updatedAt : p.getCompletedAt(),
                    syncedUpdatedAt != null ? syncedUpdatedAt : updatedAt != null ? updatedAt : p.getUpdatedAt())
                    .withPlatformFee(p.getPlatformFee());
        }
    }
}
