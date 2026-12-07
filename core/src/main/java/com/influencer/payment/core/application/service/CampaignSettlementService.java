package com.influencer.payment.core.application.service;

import com.influencer.payment.core.application.port.in.Actor;
import com.influencer.payment.core.application.port.in.CampaignSettlementUseCase;
import com.influencer.payment.core.application.port.in.CreatePaymentCommand;
import com.influencer.payment.core.application.port.in.CreatePayoutCommand;
import com.influencer.payment.core.application.port.in.PaymentUseCase;
import com.influencer.payment.core.application.port.in.PayoutUseCase;
import com.influencer.payment.core.application.port.out.CampaignGatewayPort;
import com.influencer.payment.core.application.port.out.CampaignGatewayPort.CampaignInfo;
import com.influencer.payment.core.application.port.out.CampaignGatewayPort.InvitationInfo;
import com.influencer.payment.core.application.port.out.CampaignGatewayPort.TaskInfo;
import com.influencer.payment.core.application.port.out.KocPayoutAccountPort;
import com.influencer.payment.core.application.port.out.PaymentRepositoryPort;
import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;
import com.influencer.payment.core.domain.exception.OperationNotPermittedException;
import com.influencer.payment.core.domain.model.Payment;
import com.influencer.payment.core.domain.model.PaymentStatus;
import com.influencer.payment.core.domain.model.Payout;
import com.influencer.payment.core.domain.model.PayoutStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Thanh toán theo campaign:
 * <ol>
 *   <li>Business trả invoice PayOS cho phần ngân sách chưa trả (tiền vào tài khoản chung của platform).</li>
 *   <li>KOC xong hết task của mình (ít nhất 1 task, tất cả DONE) → business bấm chi. Mỗi lời mời chi một lần:
 *       campaign giá cố định chi đúng {@code offeredFee}; campaign theo tỷ lệ task chi
 *       {@code offeredFee × Σ(tỷ lệ % × điểm / 10)} (làm tròn xuống đồng) — cần mọi task có điểm, tổng tỷ lệ
 *       = 100%, và điểm được chốt bên campaign-service ngay trước khi tạo lệnh chi.</li>
 *   <li>Tổng lệnh chi chưa thất bại / huỷ không vượt tổng invoice đã PAID. Kiểm tra trong cùng transaction
 *       với việc lưu lệnh chi, sau khi khoá các invoice PAID → hai lần bấm song song không chi quá.</li>
 * </ol>
 */
public class CampaignSettlementService implements CampaignSettlementUseCase {

    /** Lệnh chi không còn giữ tiền (giống chống chi trùng của PayoutService). */
    private static final Set<PayoutStatus> RELEASED = EnumSet.of(PayoutStatus.FAILED, PayoutStatus.CANCELLED);

    private final CampaignGatewayPort campaigns;
    private final KocPayoutAccountPort accounts;
    private final PaymentRepositoryPort paymentRepository;
    private final PaymentUseCase payments;
    private final PayoutUseCase payouts;
    private final Clock clock;
    private final String returnUrlTemplate;

    @SuppressWarnings("java:S107")
    public CampaignSettlementService(CampaignGatewayPort campaigns, KocPayoutAccountPort accounts,
                                     PaymentRepositoryPort paymentRepository, PaymentUseCase payments,
                                     PayoutUseCase payouts, Clock clock, String returnUrlTemplate) {
        this.campaigns = Objects.requireNonNull(campaigns);
        this.accounts = Objects.requireNonNull(accounts);
        this.paymentRepository = Objects.requireNonNull(paymentRepository);
        this.payments = Objects.requireNonNull(payments);
        this.payouts = Objects.requireNonNull(payouts);
        this.clock = Objects.requireNonNull(clock);
        this.returnUrlTemplate = returnUrlTemplate;
    }

    @Override
    public Summary summary(UUID campaignId, Actor actor, String bearerToken) {
        CampaignInfo campaign = requireOwnCampaign(campaignId, actor, bearerToken);
        List<Payment> invoices = paymentRepository.findByReference(INVOICE_REFERENCE, campaignId);
        long paid = paidAmount(invoices);
        List<InvitationInfo> all = campaigns.invitations(campaignId, bearerToken);
        List<InvitationInfo> accepted = all.stream().filter(i -> "ACCEPTED".equalsIgnoreCase(i.status())).toList();
        Map<String, Payout> latest = latestPayoutBySource(ids(all));

        long reserved = 0;
        long paidOut = 0;
        for (Payout p : latest.values()) {
            if (!RELEASED.contains(p.getStatus())) {
                reserved += p.getAmount();
            }
            if (p.getStatus() == PayoutStatus.SUCCEEDED) {
                paidOut += p.getAmount();
            }
        }

        List<KocLine> lines = new ArrayList<>();
        for (InvitationInfo inv : accepted) {
            List<TaskInfo> tasks = tasksOf(inv, bearerToken);
            int done = (int) tasks.stream().filter(TaskInfo::done).count();
            long amount = payoutAmount(campaign.taskWeighted(), inv.offeredFee(), tasks);
            boolean hasAccount = accounts.find(inv.kocId()).isPresent();
            Payout payout = latest.get(inv.id().toString());
            String reason = blockReason(campaign.taskWeighted(), tasks, amount, hasAccount, payout, paid,
                    paid - reserved);
            lines.add(new KocLine(inv.id(), inv.kocId(), inv.offeredFee(), amount, tasks.size(), done, hasAccount,
                    payout, reason == null, reason));
        }
        return new Summary(campaignId, campaign.budget(), paid, reserved, paidOut, openInvoice(invoices), lines);
    }

    @Override
    public Payment createInvoice(UUID campaignId, Actor actor, String bearerToken) {
        CampaignInfo campaign = requireOwnCampaign(campaignId, actor, bearerToken);
        if ("CANCELLED".equalsIgnoreCase(campaign.status())) {
            throw new InvalidPaymentStateException("Chiến dịch đã huỷ — không tạo hoá đơn");
        }
        if (campaign.budget() == null || campaign.budget() <= 0) {
            throw new InvalidPaymentStateException("Chiến dịch chưa có ngân sách");
        }
        List<Payment> invoices = paymentRepository.findByReference(INVOICE_REFERENCE, campaignId);
        long due = campaign.budget() - paidAmount(invoices);
        if (due <= 0) {
            throw new InvalidPaymentStateException("Chiến dịch đã được thanh toán đủ ngân sách");
        }
        Payment open = openInvoice(invoices);
        if (open != null && open.getAmount() == due) {
            return open;
        }
        String returnUrl = returnUrlTemplate == null || returnUrlTemplate.isBlank() ? null
                : returnUrlTemplate.replace("{campaignId}", campaignId.toString());
        return payments.create(new CreatePaymentCommand(due, invoiceDescription(campaign), INVOICE_REFERENCE,
                campaignId, returnUrl, returnUrl, null), actor);
    }

    @Override
    public Payout payKoc(UUID campaignId, UUID invitationId, Actor actor, String bearerToken) {
        CampaignInfo campaign = requireOwnCampaign(campaignId, actor, bearerToken);
        boolean weighted = campaign.taskWeighted();
        List<InvitationInfo> all = campaigns.invitations(campaignId, bearerToken);
        InvitationInfo inv = all.stream().filter(i -> i.id().equals(invitationId)).findFirst()
                .orElseThrow(() -> new OperationNotPermittedException("Lời mời không thuộc chiến dịch này"));
        if (!"ACCEPTED".equalsIgnoreCase(inv.status())) {
            throw new InvalidPaymentStateException("KOC chưa nhận lời mời");
        }
        List<TaskInfo> tasks = tasksOf(inv, bearerToken);
        if (tasks.isEmpty() || tasks.stream().anyMatch(t -> !t.done())) {
            throw new InvalidPaymentStateException("KOC chưa hoàn thành hết nhiệm vụ trong chiến dịch");
        }
        requireScored(weighted, tasks, payoutAmount(weighted, inv.offeredFee(), tasks));
        KocPayoutAccountPort.PayoutAccount account = accounts.find(inv.kocId())
                .orElseThrow(() -> new InvalidPaymentStateException("KOC chưa khai báo tài khoản nhận tiền"));
        List<String> campaignSources = ids(all);

        if (weighted) {
            // Kiểm tiền trước khi chốt điểm: không khoá điểm khi chắc chắn chưa chi được.
            long paid = paidAmount(paymentRepository.findByReference(INVOICE_REFERENCE, campaignId));
            requireFunds(paid, reserved(campaignSources), payoutAmount(true, inv.offeredFee(), tasks));
            campaigns.finalizeScores(inv.workspaceId(), bearerToken);
            tasks = tasksOf(inv, bearerToken); // đọc lại bản đã chốt
            requireScored(true, tasks, payoutAmount(true, inv.offeredFee(), tasks));
        }
        long amount = payoutAmount(weighted, inv.offeredFee(), tasks);
        CreatePayoutCommand command = new CreatePayoutCommand(amount, payoutDescription(invitationId),
                account.bankBin(), account.accountNumber(), List.of("koc_campaign_fee"), PAYOUT_SOURCE,
                invitationId.toString(), inv.kocId());
        return payouts.create(command, "business:" + actor.userId(), () -> {
            long paid = paidAmount(paymentRepository.lockPaidByReference(INVOICE_REFERENCE, campaignId));
            requireFunds(paid, reserved(campaignSources), amount);
        });
    }

    /**
     * Số tiền chi cho KOC. Giá cố định: {@code offeredFee}. Theo tỷ lệ task:
     * {@code offeredFee × Σ(tỷ lệ % × điểm) / 1000} (100% × điểm 10 = đủ thù lao), làm tròn xuống đồng;
     * task chưa có tỷ lệ / điểm tính 0.
     */
    static long payoutAmount(boolean taskWeighted, long offeredFee, List<TaskInfo> tasks) {
        if (!taskWeighted) {
            return offeredFee;
        }
        BigDecimal earned = tasks.stream()
                .filter(t -> t.weightPercent() != null && t.score() != null)
                .map(t -> t.weightPercent().multiply(BigDecimal.valueOf(t.score())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return BigDecimal.valueOf(offeredFee).multiply(earned)
                .divide(BigDecimal.valueOf(1000), 0, RoundingMode.DOWN).longValueExact();
    }

    // ------------------------------------------------------------------ helpers

    private List<TaskInfo> tasksOf(InvitationInfo inv, String bearerToken) {
        return inv.workspaceId() == null ? List.of() : campaigns.tasks(inv.workspaceId(), bearerToken);
    }

    /** Tổng lệnh chi còn giữ tiền của campaign. */
    private long reserved(List<String> campaignSources) {
        return payouts.allBySource(PAYOUT_SOURCE, campaignSources).stream()
                .filter(p -> !RELEASED.contains(p.getStatus())).mapToLong(Payout::getAmount).sum();
    }

    private static void requireFunds(long paid, long reserved, long amount) {
        if (reserved + amount > paid) {
            throw new InvalidPaymentStateException(paid == 0
                    ? "Chiến dịch chưa được thanh toán — thanh toán chiến dịch trước khi trả KOC"
                    : "Số tiền đã thanh toán cho chiến dịch không đủ để trả KOC này");
        }
    }

    private static void requireScored(boolean weighted, List<TaskInfo> tasks, long amount) {
        String reason = weighted ? scoringReason(tasks, amount) : null;
        if (reason != null) {
            throw new InvalidPaymentStateException(reason);
        }
    }

    /** Mô hình task_weighted: lý do chưa chi được vì điểm / tỷ lệ; null khi đủ. */
    private static String scoringReason(List<TaskInfo> tasks, long amount) {
        long unscored = tasks.stream().filter(t -> t.score() == null).count();
        if (unscored > 0) {
            return "Còn " + unscored + " nhiệm vụ chưa chấm điểm";
        }
        BigDecimal total = tasks.stream().map(TaskInfo::weightPercent).filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (tasks.stream().anyMatch(t -> t.weightPercent() == null) || total.compareTo(BigDecimal.valueOf(100)) != 0) {
            return "Tổng tỷ lệ các nhiệm vụ phải đúng 100% (hiện tại " + total.stripTrailingZeros().toPlainString()
                    + "%)";
        }
        if (amount <= 0) {
            return "Điểm các nhiệm vụ đều bằng 0 — không có khoản chi";
        }
        return null;
    }

    private CampaignInfo requireOwnCampaign(UUID campaignId, Actor actor, String bearerToken) {
        if (actor.businessProfileId() == null) {
            throw new OperationNotPermittedException("Chỉ doanh nghiệp chủ chiến dịch");
        }
        CampaignInfo campaign = campaigns.campaign(campaignId, bearerToken);
        if (!actor.businessProfileId().equals(campaign.businessId())) {
            throw new OperationNotPermittedException("Không phải chiến dịch của doanh nghiệp này");
        }
        return campaign;
    }

    /** Mọi lời mời của campaign (mọi trạng thái) — để cộng đủ tiền lệnh chi đang giữ. */
    private static List<String> ids(List<InvitationInfo> invitations) {
        return invitations.stream().map(i -> i.id().toString()).toList();
    }

    private Map<String, Payout> latestPayoutBySource(List<String> sourceIds) {
        Map<String, Payout> latest = new LinkedHashMap<>();
        // allBySource trả mới nhất trước → giữ bản đầu tiên, nhưng ưu tiên lệnh chi còn giữ tiền.
        for (Payout p : payouts.allBySource(PAYOUT_SOURCE, sourceIds)) {
            Payout cur = latest.get(p.getSourceId());
            if (cur == null || (RELEASED.contains(cur.getStatus()) && !RELEASED.contains(p.getStatus()))) {
                latest.put(p.getSourceId(), p);
            }
        }
        return latest;
    }

    private static long paidAmount(List<Payment> invoices) {
        return invoices.stream().filter(p -> p.getStatus() == PaymentStatus.PAID).mapToLong(Payment::getAmount).sum();
    }

    private Payment openInvoice(List<Payment> invoices) {
        Instant now = clock.instant();
        return invoices.stream()
                .filter(p -> p.getStatus() == PaymentStatus.PENDING && p.getCheckoutUrl() != null)
                .filter(p -> p.getExpiredAt() == null || p.getExpiredAt().isAfter(now))
                .findFirst().orElse(null);
    }

    private static String blockReason(boolean weighted, List<TaskInfo> tasks, long amount, boolean hasAccount,
                                      Payout payout, long paid, long available) {
        if (payout != null && !RELEASED.contains(payout.getStatus())) {
            return payout.getStatus() == PayoutStatus.SUCCEEDED ? "Đã thanh toán" : "Đang chuyển tiền";
        }
        if (tasks.isEmpty()) {
            return "KOC chưa có nhiệm vụ nào";
        }
        long done = tasks.stream().filter(TaskInfo::done).count();
        if (done < tasks.size()) {
            return "KOC chưa hoàn thành hết nhiệm vụ (" + done + "/" + tasks.size() + ")";
        }
        if (weighted) {
            String reason = scoringReason(tasks, amount);
            if (reason != null) {
                return reason;
            }
        }
        if (!hasAccount) {
            return "KOC chưa khai báo tài khoản nhận tiền";
        }
        if (paid == 0) {
            return "Chiến dịch chưa được thanh toán";
        }
        if (amount > available) {
            return "Số tiền đã thanh toán cho chiến dịch không đủ";
        }
        return null;
    }

    /** PayOS: tối đa 25 ký tự không dấu. */
    private static String invoiceDescription(CampaignInfo campaign) {
        String code = Optional.ofNullable(campaign.code()).orElse("")
                .replaceAll("[^A-Za-z0-9]", "").toUpperCase();
        if (code.isEmpty()) {
            code = campaign.id().toString().replace("-", "").substring(0, 8).toUpperCase();
        }
        String text = "KOCSYNC " + code;
        return text.length() > 25 ? text.substring(0, 25) : text;
    }

    private static String payoutDescription(UUID invitationId) {
        return "KOCSYNC " + invitationId.toString().replace("-", "").substring(0, 12).toUpperCase();
    }
}
