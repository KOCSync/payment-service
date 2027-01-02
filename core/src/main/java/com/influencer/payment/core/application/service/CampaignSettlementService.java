package com.influencer.payment.core.application.service;

import com.influencer.payment.core.application.port.in.Actor;
import com.influencer.payment.core.application.port.in.CampaignSettlementUseCase;
import com.influencer.payment.core.application.port.in.CreatePaymentCommand;
import com.influencer.payment.core.application.port.in.CreatePayoutCommand;
import com.influencer.payment.core.application.port.in.PaymentUseCase;
import com.influencer.payment.core.application.port.in.PayoutUseCase;
import com.influencer.payment.core.application.port.out.BusinessPayoutAccountRepositoryPort;
import com.influencer.payment.core.application.port.out.CampaignGatewayPort;
import com.influencer.payment.core.application.port.out.CampaignGatewayPort.CampaignInfo;
import com.influencer.payment.core.application.port.out.CampaignGatewayPort.InvitationInfo;
import com.influencer.payment.core.application.port.out.CampaignGatewayPort.TaskInfo;
import com.influencer.payment.core.application.port.out.KocPayoutAccountPort;
import com.influencer.payment.core.application.port.out.PaymentRepositoryPort;
import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;
import com.influencer.payment.core.domain.exception.PayosException;
import com.influencer.payment.core.domain.exception.OperationNotPermittedException;
import com.influencer.payment.core.domain.model.BusinessPayoutAccount;
import com.influencer.payment.core.domain.model.Payment;
import com.influencer.payment.core.domain.model.PaymentStatus;
import com.influencer.payment.core.domain.model.Payout;
import com.influencer.payment.core.domain.model.PayoutStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Thanh toán theo campaign:
 * <ol>
 *   <li>Business trả invoice PayOS cho phần ngân sách chưa trả (tiền vào tài khoản chung của platform).</li>
 *   <li>Mỗi task có tỷ lệ % thù lao (tổng 100%). Mỗi lời mời chi một lần. Giá cố định: chi
 *       {@code offeredFee × Σ tỷ lệ task DONE} — bấm được khi KOC xong hết hoặc chiến dịch đã kết thúc / huỷ
 *       (task chưa xong tính 0%), không chấm điểm; dữ liệu cũ chưa có tỷ lệ thì xong hết = đủ thù lao.
 *       Theo tỷ lệ task: KOC xong hết task (ít nhất 1, tất cả DONE), hoặc chiến dịch đã kết thúc / huỷ (task chưa
 *       xong tính 0%, vd. KOC bỏ dở / OVERDUE) → chi
 *       {@code offeredFee × Σ(tỷ lệ % / 100 × hệ số)} (làm tròn xuống đồng), hệ số = % KPI đạt / 100 với task có
 *       mục tiêu lượt xem / like, ngược lại điểm / 10 — cần mọi task DONE có điểm (hoặc % KPI), tổng tỷ lệ
 *       = 100% (trừ chiến dịch huỷ / dừng giữa chừng: task không DONE tính 0%, không đòi tổng 100%), và điểm được chốt
 *       bên campaign-service ngay trước khi tạo lệnh chi.</li>
 *   <li>Phí nền tảng {@value CampaignSettlementUseCase#PLATFORM_FEE_PERCENT}%: KOC thực nhận 90% khoản trên, nhưng
 *       kinh phí chiến dịch vẫn trừ đủ 100% (lệnh chi lưu {@code amount} = thực nhận, {@code platformFee} = phần
 *       giữ lại).</li>
 *   <li>Tổng tiền đã trừ (lệnh chi chưa thất bại / huỷ, tính cả phí, cộng hoàn tiền) không vượt tổng invoice đã
 *       PAID. Kiểm tra trong cùng transaction với việc lưu lệnh chi, sau khi khoá các invoice PAID → hai lần bấm
 *       song song không chi quá.</li>
 *   <li>KOC thực nhận (sau phí) dưới mức chi tối thiểu ({@code PAYOUT_MIN_AMOUNT}) hoặc bằng 0 → không có khoản
 *       chi: chặn ngay ở summary / payKoc (không chốt điểm) và không tính là còn nợ KOC.</li>
 *   <li>Lệnh chi FAILED / CANCELLED / REVERSED (ngân hàng trả lại) không giữ tiền → tạo được lệnh chi mới.</li>
 *   <li>Chiến dịch kết thúc / huỷ và mọi KOC đã hoàn thành đều đã được trả → doanh nghiệp nhận lại phần dư vào
 *       tài khoản nhận hoàn tiền đã khai. KOC đủ điều kiện nhưng chưa khai tài khoản nhận tiền sau
 *       {@code unclaimedAfter} (mặc định 30 ngày) kể từ khi chiến dịch kết thúc thì không còn tính là nợ → Business
 *       hoàn được cả phần đó; KOC khai tài khoản sau khi đã hoàn thì lệnh chi bị chặn vì thiếu kinh phí.</li>
 *   <li>Chiến dịch COMPLETED: task KPI DONE chưa có % đạt chỉ tính 0% khi đã qua {@code kpiSettleGrace} (mặc định
 *       10 ngày) kể từ lúc kết thúc — job KPI vẫn ghi % sau khi kết thúc (đăng + 7 ngày); không biết lúc kết thúc thì
 *       coi như chưa qua. Trong thời gian chờ: giữ tiền (chặn hoàn) và chưa chi / chưa chốt điểm. Chiến dịch huỷ
 *       (workspace huỷ, job không ghi số đo nữa) tính 0% ngay như trước.</li>
 *   <li>Chiến dịch COMPLETED mà tổng tỷ lệ task của KOC ≠ 100% (còn task DONE có thể được trả): giữ tiền, chặn hoàn
 *       cho tới khi Business chỉnh tỷ lệ (workspace đã đóng vẫn chỉnh được) — không để hạ tỷ lệ rồi hoàn hết. Chiến dịch
 *       huỷ không chỉnh được tỷ lệ nữa: KOC nhận theo phần task DONE, không đòi tổng 100%.</li>
 *   <li>Chiến dịch huỷ / dừng mà số đã nạp thiếu để trả KOC phần đã làm: Business tạo hoá đơn nạp đúng phần thiếu
 *       ({@code topUpAmount}); hoàn tiền không bao giờ lấy phần đang nợ KOC.</li>
 *   <li>Hoá đơn đã huỷ / hết hạn mà tiền vẫn về (thanh toán trễ): vẫn PAID, tính vào số đã nạp đúng một lần. Link
 *       đang mở có số tiền không còn khớp phần phải nạp thì không đưa ra ở summary; nạp đủ rồi thì tạo hoá đơn huỷ link
 *       đang mở. Chiến dịch đã kết thúc và đã hoàn xong: khoản trễ thành số dư hoàn được → Business bấm hoàn tiếp
 *       (lệnh hoàn mới dùng sourceId còn trống).</li>
 *   <li>Hoàn tiền chia thành {@code ceil(dư / PAYOUT_MAX_AMOUNT)} lệnh đều nhau (mỗi lệnh ≤ hạn mức một lệnh chi
 *       PayOS); phần thất bại / bị trả lại thì hoàn lại đúng phần còn thiếu.</li>
 *   <li>Lệnh chi KOC gần nhất FAILED / REVERSED, KOC đã khai tài khoản mà không có lệnh mới: quá
 *       {@code unclaimedAfter} kể từ MAX(lúc chiến dịch kết thúc, lúc lệnh đó thất bại) thì không còn giữ tiền cho KOC
 *       (chia nhiều phần: xét trên các phần lỗi còn thiếu; CANCELLED không áp hạn này).</li>
 *   <li>KOC thực nhận vượt {@code PAYOUT_MAX_AMOUNT} → chia {@code ceil(net / max)} lệnh đều nhau (sourceId =
 *       invitationId, invitationId:2, ...; phí chia đều theo phần); phần nào thất bại / bị trả lại thì chi lại đúng phần
 *       đó.</li>
 *   <li>Khoản đã nhả (quá hạn giữ tiền, hoặc KOC khai tài khoản muộn sau khi Business đã hoàn) — kiểm theo đơn: tiền
 *       còn lại sau khi trừ đã chi / đã và đang hoàn / nợ các KOC khác còn phủ khoản này thì vẫn chi được (không lấn
 *       sang phần nợ KOC khác); không phủ mà đã có hoàn tiền → chặn "Khoản này đã hoàn cho Business".</li>
 * </ol>
 */
public class CampaignSettlementService implements CampaignSettlementUseCase {

    private static final System.Logger LOG = System.getLogger(CampaignSettlementService.class.getName());

    /** Lệnh chi không còn giữ tiền (giống chống chi trùng của PayoutService): FAILED / CANCELLED / REVERSED. */
    private static final Set<PayoutStatus> RELEASED = EnumSet.copyOf(
            java.util.Arrays.stream(PayoutStatus.values()).filter(PayoutStatus::releasesFunds).toList());

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    /** Khoản KOC đã nhả (quá hạn giữ tiền) mà tiền đã hoàn cho Business. */
    static final String REFUNDED_TO_BUSINESS = "Khoản này đã hoàn cho Business";
    /** Khoản đã nhả chờ các KOC đang chờ chấm điểm / % KPI / chỉnh tỷ lệ chốt thù lao trước. */
    static final String HELD_FOR_PENDING = "Còn KOC chờ chốt thù lao (chấm điểm / % KPI / tỷ lệ) — khoản đã quá hạn"
            + " giữ tiền này chi được sau khi các KOC đó chốt xong";
    private static final DateTimeFormatter VN_TIME = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy")
            .withZone(ZoneId.of("Asia/Ho_Chi_Minh"));

    private final CampaignGatewayPort campaigns;
    private final KocPayoutAccountPort accounts;
    private final BusinessPayoutAccountRepositoryPort businessAccounts;
    private final PaymentRepositoryPort paymentRepository;
    private final PaymentUseCase payments;
    private final PayoutUseCase payouts;
    private final Clock clock;
    private final String returnUrlTemplate;
    /** KOC thực nhận tối thiểu của một lệnh chi (= PAYOUT_MIN_AMOUNT của PayoutService). */
    private final long minPayoutAmount;
    /**
     * Hạn mức một lệnh chuyển PayOS (= PAYOUT_MAX_AMOUNT, so trên số tiền lệnh chuyển thực tế): chi KOC / hoàn tiền
     * vượt mức thì chia nhiều lệnh đều nhau.
     */
    private final long maxPayoutAmount;
    /** Sau khoảng này kể từ khi chiến dịch kết thúc, KOC chưa khai tài khoản nhận tiền không còn được giữ tiền. */
    private final Duration unclaimedAfter;
    /** Chiến dịch COMPLETED: chờ số đo KPI trong khoảng này kể từ lúc kết thúc rồi mới tính task chưa có % là 0%. */
    private final Duration kpiSettleGrace;

    @SuppressWarnings("java:S107")
    public CampaignSettlementService(CampaignGatewayPort campaigns, KocPayoutAccountPort accounts,
                                     BusinessPayoutAccountRepositoryPort businessAccounts,
                                     PaymentRepositoryPort paymentRepository, PaymentUseCase payments,
                                     PayoutUseCase payouts, Clock clock, String returnUrlTemplate,
                                     long minPayoutAmount, long maxPayoutAmount, Duration unclaimedAfter,
                                     Duration kpiSettleGrace) {
        this.campaigns = Objects.requireNonNull(campaigns);
        this.accounts = Objects.requireNonNull(accounts);
        this.businessAccounts = Objects.requireNonNull(businessAccounts);
        this.paymentRepository = Objects.requireNonNull(paymentRepository);
        this.payments = Objects.requireNonNull(payments);
        this.payouts = Objects.requireNonNull(payouts);
        this.clock = Objects.requireNonNull(clock);
        this.returnUrlTemplate = returnUrlTemplate;
        if (minPayoutAmount < 1 || maxPayoutAmount < minPayoutAmount) {
            throw new IllegalArgumentException("Cần 1 <= minPayoutAmount <= maxPayoutAmount");
        }
        if (unclaimedAfter == null || unclaimedAfter.isNegative()) {
            throw new IllegalArgumentException("unclaimedAfter phải >= 0");
        }
        if (kpiSettleGrace == null || kpiSettleGrace.isNegative()) {
            throw new IllegalArgumentException("kpiSettleGrace phải >= 0");
        }
        this.minPayoutAmount = minPayoutAmount;
        this.maxPayoutAmount = maxPayoutAmount;
        this.unclaimedAfter = unclaimedAfter;
        this.kpiSettleGrace = kpiSettleGrace;
    }

    @Override
    public Summary summary(UUID campaignId, Actor actor, String bearerToken) {
        return summarize(requireOwnCampaign(campaignId, actor, bearerToken), bearerToken);
    }

    private Summary summarize(CampaignInfo campaign, String bearerToken) {
        return settle(campaign, campaigns.invitations(campaign.id(), bearerToken), bearerToken).summary();
    }

    /**
     * Tính toàn bộ thanh toán của chiến dịch: dòng từng KOC, tiền đã trừ / còn nợ KOC / hoàn được, và (cho payKoc)
     * khoản nào đã nhả cho Business.
     */
    @SuppressWarnings("java:S3776")
    private Settlement settle(CampaignInfo campaign, List<InvitationInfo> all, String bearerToken) {
        UUID campaignId = campaign.id();
        List<Payment> invoices = paymentRepository.findByReference(INVOICE_REFERENCE, campaignId);
        long paid = paidAmount(invoices);
        List<InvitationInfo> accepted = all.stream().filter(i -> settled(campaign, i)).toList();
        Map<String, Map<Integer, Payout>> slotsByInvitation = latestPayoutSlots(ids(all));

        long reserved = 0;
        long kocReserved = 0;
        long paidOut = 0;
        long fees = 0;
        for (Map<Integer, Payout> slots : slotsByInvitation.values()) {
            for (Payout p : slots.values()) {
                if (!RELEASED.contains(p.getStatus())) {
                    reserved += p.budgetAmount();
                    kocReserved += p.budgetAmount();
                    fees += p.getPlatformFee();
                }
                if (p.getStatus() == PayoutStatus.SUCCEEDED) {
                    paidOut += p.getAmount();
                }
            }
        }
        List<Payout> refunds = payouts.allBySourceFamily(REFUND_SOURCE, campaignId.toString());
        long refunded = 0;
        long refunding = 0;
        for (Payout r : refunds) {
            if (!RELEASED.contains(r.getStatus())) {
                reserved += r.budgetAmount();
                if (r.getStatus() == PayoutStatus.SUCCEEDED) {
                    refunded += r.getAmount();
                } else {
                    refunding += r.getAmount();
                }
            }
        }
        // Đã (đang) hoàn cho Business: khoản KOC nào không còn tiền phủ thì tiền đó đã về Business.
        boolean hasRefund = refunded + refunding > 0;
        Payout refund = representativeRefund(refunds);
        boolean unclaimedExpired = unclaimedExpired(campaign);

        // Lượt 1: số tiền, phần còn phải chi, loại dòng của từng KOC.
        List<Draft> drafts = new ArrayList<>();
        long normalOwed = 0;
        for (InvitationInfo inv : accepted) {
            List<TaskInfo> tasks = tasksOf(inv, bearerToken);
            long amount = payoutAmount(campaign.taskWeighted(), inv.offeredFee(), tasks);
            long net = netAmount(amount);
            boolean hasAccount = accounts.find(inv.kocId()).isPresent();
            Map<Integer, Payout> slots = slotsByInvitation.getOrDefault(inv.id().toString(), Map.of());
            List<Part> plan = amount > 0 ? splitPayout(net, amount - net, maxPayoutAmount) : List.of();
            List<Part> missing = plan.stream().filter(pt -> !holds(slots.get(pt.slot()))).toList();
            long due = missing.stream().mapToLong(Part::budget).sum();
            // Không có khoản chi: nhiệm vụ chưa sẵn sàng, hoặc KOC thực nhận dưới mức tối thiểu.
            String noPayout = Optional.ofNullable(taskReason(campaign, tasks, amount)).orElse(belowMinimum(net));
            // Lệnh chi (các phần còn thiếu) bị ngân hàng từ chối / trả lại mà quá hạn không có lệnh mới → thôi giữ.
            boolean failedExpired = hasAccount && due > 0 && noPayout == null
                    && missing.stream().allMatch(pt -> failedPayoutExpired(campaign, slots.get(pt.slot())));
            boolean noAccountReleased = !hasAccount && unclaimedExpired && due > 0 && noPayout == null;
            // Chưa có phần nào giữ tiền (chưa chi / mọi phần lỗi), hoặc còn phần phải chi.
            boolean unpaid = due > 0 || slots.values().stream().noneMatch(CampaignSettlementService::holds);
            // KOC khai tài khoản sau hạn giữ tiền mà Business đã hoàn: chỉ trả nếu tiền còn (xét ở lượt 2).
            boolean late = hasRefund && hasAccount && unclaimedExpired && due > 0 && noPayout == null
                    && !failedExpired;
            Draft d = new Draft(inv, tasks, amount, net, hasAccount, slots, due, unpaid, noPayout, failedExpired,
                    noAccountReleased, late, unclaimedExpired);
            drafts.add(d);
            if (d.keep() && noPayout == null && !late) {
                normalOwed += due;
            }
        }

        // KOC chờ chấm điểm / % KPI / chỉnh tỷ lệ: chưa biết số tiền nhưng vẫn giữ tiền (chặn hoàn).
        int awaitingRating = 0;
        int awaitingWeights = 0;
        for (Draft d : drafts) {
            if (d.keep() && d.noPayout() != null && ended(campaign) && campaign.taskWeighted()
                    && unratedReason(campaign, d.tasks()) != null) {
                // Chiến dịch đã kết thúc nhưng task DONE còn chờ chấm điểm / % KPI (trong thời gian chờ số đo): chưa
                // biết số tiền → vẫn giữ tiền, không để Business hoàn trước rồi KOC hết kinh phí.
                awaitingRating++;
            } else if (d.keep() && d.noPayout() != null && "COMPLETED".equalsIgnoreCase(campaign.status())
                    && weightsPending(campaign, d.tasks())) {
                // Tổng tỷ lệ ≠ 100% sau khi kết thúc: Business vẫn chỉnh được tỷ lệ → giữ tiền, không để hạ tỷ lệ
                // rồi hoàn hết.
                awaitingWeights++;
            }
        }
        boolean awaiting = awaitingRating + awaitingWeights > 0;

        // Lượt 2: tiền còn lại sau khi trừ đã chi / đã hoàn / nợ KOC thường → phủ khoản đã nhả nào được.
        long remaining = paid - reserved - normalOwed;
        Map<UUID, Long> owed = new LinkedHashMap<>();
        Set<UUID> guarded = new java.util.HashSet<>();
        Set<UUID> refundedAway = new java.util.HashSet<>();
        Set<UUID> heldForPending = new java.util.HashSet<>();
        Map<UUID, Long> available = new HashMap<>();
        for (Draft d : drafts) {
            UUID id = d.inv().id();
            if (d.late()) {
                guarded.add(id);
                available.put(id, remaining);
                if (d.due() <= remaining) {
                    remaining -= d.due();
                    owed.put(id, d.due());
                } else {
                    refundedAway.add(id);
                }
            } else if (d.keep() && d.noPayout() == null) {
                owed.put(id, d.due());
            }
        }
        for (Draft d : drafts) {
            UUID id = d.inv().id();
            if (d.failedExpired() || d.noAccountReleased()) {
                guarded.add(id);
                available.put(id, remaining);
                if (d.due() > remaining && hasRefund) {
                    refundedAway.add(id);
                } else if (awaiting) {
                    // Chưa biết KOC đang chờ chốt sẽ nhận bao nhiêu → khoản đã nhả chưa được dùng phần tiền đó.
                    heldForPending.add(id);
                }
            }
        }

        List<KocLine> lines = new ArrayList<>();
        long owedAmount = owed.values().stream().mapToLong(Long::longValue).sum();
        for (Draft d : drafts) {
            UUID id = d.inv().id();
            List<TaskInfo> tasks = d.tasks();
            long avail = available.getOrDefault(id, paid - reserved);
            String reason = blockReason(d.noPayout(), d.due(), d.hasAccount(), unclaimedExpired, d.slots(), paid,
                    avail);
            if (refundedAway.contains(id)) {
                reason = d.hasAccount() ? REFUNDED_TO_BUSINESS : REFUNDED_TO_BUSINESS + " — KOC chưa khai báo tài khoản"
                        + " nhận tiền quá " + humanize(unclaimedAfter) + " sau khi chiến dịch kết thúc";
            } else if (d.failedExpired() && reason != null && d.due() > avail) {
                reason = "Chi bị trả lại, quá hạn " + humanize(unclaimedAfter) + " — đã nhả tiền cho Business";
            } else if (heldForPending.contains(id) && reason == null) {
                reason = HELD_FOR_PENDING;
            }
            // Nhiệm vụ sẵn sàng (bỏ qua kiểm số tiền) mà KOC nhận dưới mức tối thiểu → chắc chắn không có khoản chi.
            boolean noPayoutDue = taskReason(campaign, tasks, 1) == null && belowMinimum(d.net()) != null;
            boolean released = d.failedExpired() || d.noAccountReleased() || refundedAway.contains(id);
            List<Payout> parts = List.copyOf(d.slots().values());
            lines.add(new KocLine(id, d.inv().kocId(), d.inv().offeredFee(), d.amount(), d.amount() - d.net(),
                    d.net(), tasks.size(), (int) tasks.stream().filter(TaskInfo::done).count(), d.hasAccount(),
                    representative(d.slots(), d.due()), reason == null, reason, noPayoutDue, parts, d.due(),
                    released));
        }
        long refundable = Math.max(0, paid - reserved);
        boolean hasRefundAccount = businessAccounts.findByBusinessId(campaign.businessId()).isPresent();
        String refundReason = refundBlockReason(campaign, lines, owed.size(), awaitingRating, awaitingWeights,
                refunding, refunded, refundable, hasRefundAccount);
        // Chiến dịch huỷ / dừng: phải trả KOC phần đã làm — thiếu bao nhiêu thì Business nạp thêm đúng bấy nhiêu.
        long topUp = cancelled(campaign) ? Math.max(0, reserved + owedAmount - paid) : 0;
        Summary summary = new Summary(campaignId, campaign.budget(), paid, reserved, paidOut, fees,
                PLATFORM_FEE_PERCENT, openInvoice(invoices), lines, refund, refundable, hasRefundAccount, refundReason,
                refunds, refunded, refunding, topUp, kocReserved + owedAmount);
        Map<UUID, Draft> byId = new HashMap<>();
        drafts.forEach(d -> byId.put(d.inv().id(), d));
        return new Settlement(summary, byId, owed, guarded, refundedAway, heldForPending, hasRefund);
    }

    @Override
    public Payment createInvoice(UUID campaignId, Actor actor, String bearerToken) {
        CampaignInfo campaign = requireOwnCampaign(campaignId, actor, bearerToken);
        List<Payment> invoices = paymentRepository.findByReference(INVOICE_REFERENCE, campaignId);
        long due;
        if (cancelled(campaign)) {
            // Huỷ / dừng giữa chừng: chỉ nạp đúng phần thiếu để trả KOC theo nhiệm vụ đã hoàn thành.
            due = summarize(campaign, bearerToken).topUpAmount();
            if (due <= 0) {
                cancelStaleInvoice(invoices, "Chiến dịch đã huỷ — số đã nạp đủ trả KOC", actor);
                throw new InvalidPaymentStateException(
                        "Chiến dịch đã huỷ — số đã nạp đủ trả KOC, không cần nạp thêm");
            }
        } else {
            if (campaign.budget() == null || campaign.budget() <= 0) {
                throw new InvalidPaymentStateException("Chiến dịch chưa có ngân sách");
            }
            due = campaign.budget() - paidAmount(invoices);
            if (due <= 0) {
                cancelStaleInvoice(invoices, "Chiến dịch đã được nạp đủ ngân sách", actor);
                throw new InvalidPaymentStateException("Chiến dịch đã được thanh toán đủ ngân sách");
            }
        }
        Payment open = openInvoice(invoices);
        if (open != null && open.getAmount() == due) {
            return open;
        }
        if (open != null) {
            // Link cũ còn hạn với số khác (ngân sách đổi / chiến dịch dừng): huỷ trước khi tạo link mới để Business không
            // trả cả hai link (nạp thừa, tiền kẹt tới khi quyết toán).
            payments.cancel(open.getId(), cancelled(campaign)
                    ? "Chiến dịch đã dừng — thay bằng hoá đơn nạp phần thiếu"
                    : "Ngân sách chiến dịch đã đổi — thay bằng hoá đơn mới", actor);
        }
        String returnUrl = returnUrlTemplate == null || returnUrlTemplate.isBlank() ? null
                : returnUrlTemplate.replace("{campaignId}", campaignId.toString());
        return payments.create(new CreatePaymentCommand(due, invoiceDescription(campaign), INVOICE_REFERENCE,
                campaignId, returnUrl, returnUrl, null), actor);
    }

    @Override
    public List<Payout> payKoc(UUID campaignId, UUID invitationId, Actor actor, String bearerToken) {
        CampaignInfo campaign = requireOwnCampaign(campaignId, actor, bearerToken);
        boolean weighted = campaign.taskWeighted();
        List<InvitationInfo> all = campaigns.invitations(campaignId, bearerToken);
        InvitationInfo inv = all.stream().filter(i -> i.id().equals(invitationId)).findFirst()
                .orElseThrow(() -> new OperationNotPermittedException("Lời mời không thuộc chiến dịch này"));
        if (!settled(campaign, inv)) {
            throw new InvalidPaymentStateException("KOC chưa nhận lời mời");
        }
        List<TaskInfo> tasks = tasksOf(inv, bearerToken);
        requirePayable(campaign, tasks, payoutAmount(weighted, inv.offeredFee(), tasks));
        KocPayoutAccountPort.PayoutAccount account = accounts.find(inv.kocId())
                .orElseThrow(() -> new InvalidPaymentStateException("KOC chưa khai báo tài khoản nhận tiền"));
        List<String> campaignSources = ids(all);

        // Kiểm theo đơn trước khi chốt: khoản đã nhả mà tiền đã hoàn cho Business → chặn; còn tiền thì chỉ được dùng
        // phần không nợ KOC khác. Không khoá tỷ lệ / điểm khi chắc chắn chưa chi được.
        Settlement s = settle(campaign, all, bearerToken);
        Draft line = s.drafts().get(invitationId);
        if (line.due() <= 0) {
            throw new InvalidPaymentStateException(line.slots().values().stream()
                    .anyMatch(p -> holds(p) && p.getStatus() != PayoutStatus.SUCCEEDED)
                    ? "Đang chuyển tiền cho KOC này" : "KOC đã được thanh toán");
        }
        if (s.refundedAway().contains(invitationId)) {
            throw new InvalidPaymentStateException(REFUNDED_TO_BUSINESS);
        }
        if (s.heldForPending().contains(invitationId)) {
            throw new InvalidPaymentStateException(HELD_FOR_PENDING);
        }
        // Phòng số tiền đổi sau khi đã chi một phần (điểm / tỷ lệ đã chốt nên không xảy ra): phần đang giữ tiền phải
        // khớp kế hoạch chia hiện tại, không thì chi thêm có thể vượt khoản gốc.
        List<Part> planBefore = splitPayout(line.net(), line.amount() - line.net(), maxPayoutAmount);
        requirePlanMatches(line.slots(), planBefore);
        boolean guarded = s.guarded().contains(invitationId);
        long owedOthers = guarded ? s.owed().entrySet().stream().filter(e -> !e.getKey().equals(invitationId))
                .mapToLong(Map.Entry::getValue).sum() : 0;
        boolean refundedAway = guarded && s.hasRefund();
        long paidBefore = paidAmount(paymentRepository.findByReference(INVOICE_REFERENCE, campaignId));
        requireFunds(paidBefore, reserved(campaignId, campaignSources), owedOthers, line.due(), refundedAway);
        campaigns.finalizeScores(inv.workspaceId(), bearerToken);
        tasks = tasksOf(inv, bearerToken); // đọc lại bản đã chốt
        requirePayable(campaign, tasks, payoutAmount(weighted, inv.offeredFee(), tasks));
        // Kinh phí trừ đủ khoản gốc; KOC nhận phần sau phí nền tảng. Vượt hạn mức một lệnh → chia nhiều phần, chỉ tạo
        // các phần chưa giữ tiền (chưa tạo / thất bại / bị trả lại).
        long amount = payoutAmount(weighted, inv.offeredFee(), tasks);
        long net = netAmount(amount);
        List<Part> plan = splitPayout(net, amount - net, maxPayoutAmount);
        requirePlanMatches(line.slots(), plan);
        List<Part> parts = plan.stream().filter(pt -> !holds(line.slots().get(pt.slot()))).toList();
        long rest = parts.stream().mapToLong(Part::budget).sum();
        List<Payout> created = new ArrayList<>();
        for (Part part : parts) {
            long expectedRest = rest; // phần này + các phần sau
            String sourceId = partSourceId(invitationId.toString(), part.slot());
            CreatePayoutCommand command = new CreatePayoutCommand(part.net(),
                    payoutDescription(invitationId, part.slot()), account.bankBin(), account.accountNumber(),
                    List.of("koc_campaign_fee"), PAYOUT_SOURCE, sourceId, inv.kocId(), part.fee());
            try {
                created.add(payouts.create(command, "business:" + actor.userId(), () -> {
                    long paid = paidAmount(paymentRepository.lockPaidByReference(INVOICE_REFERENCE, campaignId));
                        // Kiểm lại sau khi khoá: request song song có thể vừa tạo lệnh cho đúng phần này.
                    if (payouts.allBySource(PAYOUT_SOURCE, List.of(sourceId)).stream()
                            .anyMatch(p -> sourceId.equals(p.getSourceId()) && holds(p))) {
                        throw new InvalidPaymentStateException("Đã có lệnh chi cho phần này — tải lại rồi thử lại");
                    }
                    requireFunds(paid, reserved(campaignId, campaignSources), owedOthers, expectedRest,
                            refundedAway);
                }));
            } catch (InvalidPaymentStateException e) {
                if (created.isEmpty()) {
                    throw e;
                }
                // Số dư đổi giữa chừng: dừng, phần còn lại hiện ở summary để Business bấm chi tiếp.
                break;
            }
            rest -= part.budget();
        }
        return created;
    }

    @Override
    public List<Payout> refund(UUID campaignId, Actor actor, String bearerToken) {
        CampaignInfo campaign = requireOwnCampaign(campaignId, actor, bearerToken);
        Summary summary = summarize(campaign, bearerToken);
        if (summary.refundBlockReason() != null) {
            throw new InvalidPaymentStateException(summary.refundBlockReason());
        }
        BusinessPayoutAccount account = businessAccounts.findByBusinessId(campaign.businessId())
                .orElseThrow(() -> new InvalidPaymentStateException("Chưa khai báo tài khoản nhận hoàn tiền"));
        long total = summary.refundableAmount();
        List<String> campaignSources = ids(campaigns.invitations(campaignId, bearerToken));
        // Phần đang giữ tiền (đang chuyển / đã hoàn) chiếm sourceId của nó; phần mới dùng sourceId còn trống.
        Set<String> busy = new java.util.HashSet<>();
        summary.refunds().stream().filter(r -> !RELEASED.contains(r.getStatus()))
                .forEach(r -> busy.add(r.getSourceId()));
        List<Payout> created = new ArrayList<>();
        long rest = total;
        int slot = 1;
        for (long part : splitRefund(total, maxPayoutAmount)) {
            String sourceId = refundSourceId(campaignId, slot++);
            while (busy.contains(sourceId)) {
                sourceId = refundSourceId(campaignId, slot++);
            }
            long expectedRest = rest; // phần này + các phần sau = đúng số dư còn lại lúc tạo
            CreatePayoutCommand command = new CreatePayoutCommand(part, refundDescription(campaign),
                    account.getBankBin(), account.getAccountNumber(), List.of("campaign_refund"), REFUND_SOURCE,
                    sourceId, null);
            try {
                created.add(payouts.create(command, "business:" + actor.userId(), () -> {
                    long paid = paidAmount(paymentRepository.lockPaidByReference(INVOICE_REFERENCE, campaignId));
                    if (reserved(campaignId, campaignSources) + expectedRest != paid) {
                        throw new InvalidPaymentStateException("Số dư chiến dịch vừa thay đổi — tải lại rồi thử lại");
                    }
                }));
            } catch (InvalidPaymentStateException e) {
                if (created.isEmpty()) {
                    throw e;
                }
                // Số dư đổi giữa chừng (guard): dừng, phần còn lại hiện ở summary để Business bấm hoàn tiếp.
                break;
            }
            rest -= part;
        }
        return created;
    }

    /**
     * Chia {@code total} thành {@code ceil(total / max)} phần đều nhau (chênh nhau tối đa 1đ, phần lớn trước), mỗi
     * phần ≤ max. Với max ≥ 2 × mức chi tối thiểu thì mọi phần (khi có ≥ 2 phần) đều > max / 2 nên không có phần lẻ
     * dưới mức tối thiểu; 1 phần thì = total.
     */
    static List<Long> splitRefund(long total, long max) {
        if (total <= 0) {
            return List.of();
        }
        long count = (total + max - 1) / max;
        long base = total / count;
        long extra = total % count;
        List<Long> parts = new ArrayList<>();
        for (long i = 0; i < count; i++) {
            parts.add(base + (i < extra ? 1 : 0));
        }
        return parts;
    }

    /** Phần 1 giữ sourceId = campaignId (tương thích lệnh hoàn cũ), phần n ≥ 2 = campaignId:n. */
    static String refundSourceId(UUID campaignId, int slot) {
        return partSourceId(campaignId.toString(), slot);
    }

    /** sourceId của phần {@code slot}: phần 1 = {@code baseId} (tương thích lệnh một phần cũ), phần n ≥ 2 = baseId:n. */
    static String partSourceId(String baseId, int slot) {
        return slot <= 1 ? baseId : baseId + ":" + slot;
    }

    /**
     * Chia khoản chi KOC (KOC thực nhận {@code net}, phí {@code fee}) thành các phần như hoàn tiền: net chia
     * {@link #splitRefund(long, long)} theo hạn mức một lệnh {@code max}; phí chia đều cùng số phần (chênh tối đa 1đ) →
     * tổng net / phí / kinh phí bằng đúng khoản gốc. Phần i có slot i + 1.
     */
    static List<Part> splitPayout(long net, long fee, long max) {
        List<Long> nets = splitRefund(net, max);
        int count = nets.size();
        List<Part> parts = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            long feePart = fee / count + (i < fee % count ? 1 : 0);
            parts.add(new Part(i + 1, nets.get(i), feePart));
        }
        return parts;
    }

    /** Một phần của khoản chi KOC: KOC nhận {@code net}, phí {@code fee}; kinh phí trừ {@code net + fee}. */
    record Part(int slot, long net, long fee) {
        long budget() {
            return net + fee;
        }
    }

    /** Dòng KOC đang tính (lượt 1 của {@link #settle}). */
    private record Draft(InvitationInfo inv, List<TaskInfo> tasks, long amount, long net, boolean hasAccount,
                         Map<Integer, Payout> slots, long due, boolean unpaid, String noPayout,
                         boolean failedExpired, boolean noAccountReleased, boolean late, boolean unclaimedExpired) {
        /** Còn giữ tiền cho KOC: chưa chi đủ, và chưa quá hạn (chưa khai tài khoản / chi lỗi quá hạn). */
        boolean keep() {
            return unpaid && (hasAccount || !unclaimedExpired) && !failedExpired;
        }
    }

    /**
     * @param owed         khoản còn nợ KOC (gồm KOC khai tài khoản muộn mà tiền còn phủ), theo lời mời
     * @param guarded      khoản đã nhả / khai muộn: chỉ chi được phần tiền không nợ KOC khác
     * @param refundedAway khoản đã nhả mà tiền đã hoàn cho Business
     * @param heldForPending khoản đã nhả chưa chi được vì còn KOC chờ chốt thù lao (chờ chấm / % KPI / tỷ lệ)
     */
    private record Settlement(Summary summary, Map<UUID, Draft> drafts, Map<UUID, Long> owed, Set<UUID> guarded,
                              Set<UUID> refundedAway, Set<UUID> heldForPending, boolean hasRefund) {
    }

    /** KOC thực nhận sau phí nền tảng, làm tròn xuống đồng (phần lẻ thuộc phí). */
    static long netAmount(long amount) {
        return Math.multiplyExact(amount, 100L - PLATFORM_FEE_PERCENT) / 100;
    }

    /**
     * Số tiền trừ kinh phí cho KOC, làm tròn xuống đồng.
     * <ul>
     *   <li>Giá cố định: {@code offeredFee × Σ tỷ lệ % task DONE / 100} (task chưa xong 0%). Dữ liệu cũ chưa task nào
     *       có tỷ lệ: đủ {@code offeredFee} khi xong hết, ngược lại 0.</li>
     *   <li>Theo tỷ lệ task: {@code offeredFee × Σ(tỷ lệ % / 100 × hệ số)}, hệ số = % KPI đạt / 100 (task KPI) hoặc
     *       điểm / 10 (task chấm tay) — 100% × điểm 10 (hoặc đạt 100% KPI) = đủ thù lao; task chưa có tỷ lệ / điểm /
     *       % KPI tính 0. Tính chính xác bằng BigDecimal, chỉ làm tròn xuống đồng ở cuối → task chấm tay cho kết quả
     *       y hệt công thức cũ {@code offeredFee × Σ(tỷ lệ % × điểm) / 1000}.</li>
     * </ul>
     */
    static long payoutAmount(boolean taskWeighted, long offeredFee, List<TaskInfo> tasks) {
        if (!taskWeighted) {
            if (legacyFixed(tasks)) {
                return !tasks.isEmpty() && tasks.stream().allMatch(TaskInfo::done) ? offeredFee : 0;
            }
            BigDecimal done = tasks.stream().filter(TaskInfo::done).map(TaskInfo::weightPercent)
                    .filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add)
                    .min(HUNDRED); // phòng dữ liệu lỗi: không bao giờ chi quá thù lao (campaign huỷ không kiểm 100%)
            return BigDecimal.valueOf(offeredFee).multiply(done)
                    .divide(BigDecimal.valueOf(100), 0, RoundingMode.DOWN).longValueExact();
        }
        BigDecimal earned = tasks.stream()
                .filter(t -> t.done() && t.weightPercent() != null)
                .map(t -> t.weightPercent().movePointLeft(2).multiply(factor(t)))
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .min(BigDecimal.ONE); // phòng dữ liệu lỗi tổng tỷ lệ > 100%
        return BigDecimal.valueOf(offeredFee).multiply(earned).setScale(0, RoundingMode.DOWN).longValueExact();
    }

    /**
     * Hệ số chi của task DONE (0–1, chính xác): % KPI đạt / 100 với task KPI, điểm / 10 với task chấm tay; chưa có
     * giá trị → 0. % KPI ngoài 0–100 (campaign-service không cho, phòng dữ liệu lỗi) bị kẹp về 0–100 → không bao giờ
     * chi vượt tỷ lệ của task.
     */
    private static BigDecimal factor(TaskInfo t) {
        if (t.kpi()) {
            BigDecimal p = t.achievedPercent();
            return p == null ? BigDecimal.ZERO : p.max(BigDecimal.ZERO).min(HUNDRED).movePointLeft(2);
        }
        return t.score() == null ? BigDecimal.ZERO : BigDecimal.valueOf(t.score()).movePointLeft(1);
    }

    /** Task DONE chưa có căn cứ chi: task KPI chưa có % đạt, task chấm tay chưa có điểm. */
    private static boolean unrated(TaskInfo t) {
        return t.done() && (t.kpi() ? t.achievedPercent() == null : t.score() == null);
    }

    // ------------------------------------------------------------------ helpers

    private List<TaskInfo> tasksOf(InvitationInfo inv, String bearerToken) {
        return inv.workspaceId() == null ? List.of() : campaigns.tasks(inv.workspaceId(), bearerToken);
    }

    /** Tiền đã trừ khỏi số đã nạp: lệnh chi KOC còn giữ tiền (gồm phí) + lệnh hoàn tiền còn giữ tiền. */
    private long reserved(UUID campaignId, List<String> campaignSources) {
        long koc = campaignSources.isEmpty() ? 0 : payouts.allBySource(PAYOUT_SOURCE, campaignSources).stream()
                .filter(p -> !RELEASED.contains(p.getStatus())).mapToLong(Payout::budgetAmount).sum();
        long refund = payouts.allBySourceFamily(REFUND_SOURCE, campaignId.toString()).stream()
                .filter(p -> !RELEASED.contains(p.getStatus())).mapToLong(Payout::budgetAmount).sum();
        return koc + refund;
    }

    /** Lệnh hoàn tiền tiêu biểu: phần đang chuyển, rồi phần đã hoàn, rồi phần mới nhất (danh sách mới nhất trước). */
    private static Payout representativeRefund(List<Payout> refunds) {
        return refunds.stream().filter(p -> !RELEASED.contains(p.getStatus()) && p.getStatus() != PayoutStatus.SUCCEEDED)
                .findFirst()
                .or(() -> refunds.stream().filter(p -> p.getStatus() == PayoutStatus.SUCCEEDED).findFirst())
                .orElse(refunds.isEmpty() ? null : refunds.get(0));
    }

    @SuppressWarnings("java:S107")
    private String refundBlockReason(CampaignInfo campaign, List<KocLine> lines, int owed, int awaitingRating,
                                     int awaitingWeights, long refunding, long refunded, long refundable,
                                     boolean hasAccount) {
        if (refunding > 0) {
            return "Đang hoàn tiền";
        }
        if (!ended(campaign)) {
            return "Chỉ hoàn tiền dư khi chiến dịch đã kết thúc hoặc đã huỷ";
        }
        if (lines.stream().flatMap(l -> l.payouts().stream())
                .anyMatch(p -> holds(p) && p.getStatus() != PayoutStatus.SUCCEEDED)) {
            return "Còn khoản chi cho KOC đang chuyển";
        }
        if (owed > 0) {
            return "Còn " + owed + " KOC đủ điều kiện nhận thù lao chưa được thanh toán";
        }
        if (awaitingRating > 0) {
            return "Còn " + awaitingRating + " KOC chưa chốt được thù lao (nhiệm vụ chờ chấm điểm / % KPI đạt)";
        }
        if (awaitingWeights > 0) {
            return "Còn " + awaitingWeights + " KOC có tổng tỷ lệ nhiệm vụ chưa đúng 100% — chỉnh tỷ lệ để chốt thù lao"
                    + " trước khi hoàn tiền";
        }
        if (refundable <= 0) {
            return refunded > 0 ? "Đã hoàn tiền" : "Không còn tiền dư để hoàn";
        }
        if (refundable < minPayoutAmount) {
            return "Số dư " + refundable + "đ dưới mức chi tối thiểu " + minPayoutAmount + "đ — không hoàn được";
        }
        if (!hasAccount) {
            return "Chưa khai báo tài khoản nhận hoàn tiền";
        }
        return null;
    }

    /**
     * Lệnh chi KOC gần nhất bị ngân hàng từ chối / trả lại (FAILED / REVERSED) và đã quá {@code unclaimedAfter} kể từ
     * MAX(lúc chiến dịch kết thúc, lúc lệnh đó chuyển trạng thái) → không giữ tiền cho KOC nữa. Không biết một trong
     * hai mốc thì coi như chưa quá hạn.
     */
    private boolean failedPayoutExpired(CampaignInfo campaign, Payout payout) {
        if (payout == null || (payout.getStatus() != PayoutStatus.FAILED && payout.getStatus() != PayoutStatus.REVERSED)
                || !ended(campaign) || campaign.endedAt() == null) {
            return false;
        }
        // completedAt = lúc chuyển sang trạng thái cuối (applyRemote đặt lại khi SUCCEEDED → REVERSED); updatedAt đổi cả
        // khi sync / webhook lặp lại trên lệnh đã cuối nên chỉ dùng khi thiếu completedAt.
        Instant failedAt = payout.getCompletedAt() != null ? payout.getCompletedAt() : payout.getUpdatedAt();
        if (failedAt == null) {
            return false;
        }
        Instant from = failedAt.isAfter(campaign.endedAt()) ? failedAt : campaign.endedAt();
        return !clock.instant().isBefore(from.plus(unclaimedAfter));
    }

    /**
     * {@code owedOthers}: phần nợ KOC khác mà khoản đã nhả không được lấn sang; {@code refundedAway}: đã có hoàn tiền
     * cho Business → thiếu tiền nghĩa là khoản này đã về Business.
     */
    private static void requireFunds(long paid, long reserved, long owedOthers, long amount, boolean refundedAway) {
        if (reserved + owedOthers + amount <= paid) {
            return;
        }
        if (refundedAway) {
            throw new InvalidPaymentStateException(REFUNDED_TO_BUSINESS);
        }
        if (owedOthers > 0 && reserved + amount <= paid) {
            throw new InvalidPaymentStateException("Số tiền còn lại đang giữ để trả các KOC khác — không đủ trả khoản này");
        }
        requireFunds(paid, reserved, amount);
    }

    private static void requireFunds(long paid, long reserved, long amount) {
        if (reserved + amount > paid) {
            throw new InvalidPaymentStateException(paid == 0
                    ? "Chiến dịch chưa được thanh toán — thanh toán chiến dịch trước khi trả KOC"
                    : "Số tiền đã thanh toán cho chiến dịch không đủ để trả KOC này");
        }
    }

    /** Nhiệm vụ sẵn sàng và KOC thực nhận đạt mức chi tối thiểu; ngược lại không có khoản chi. */
    private void requirePayable(CampaignInfo campaign, List<TaskInfo> tasks, long amount) {
        String reason = Optional.ofNullable(taskReason(campaign, tasks, amount))
                .orElse(belowMinimum(netAmount(amount)));
        if (reason != null) {
            throw new InvalidPaymentStateException(reason);
        }
    }

    /** KOC thực nhận (sau phí) dưới mức chi tối thiểu của PayOS / cấu hình; null khi đủ. */
    private String belowMinimum(long net) {
        return net >= minPayoutAmount ? null
                : "KOC thực nhận " + net + "đ, dưới mức chi tối thiểu " + minPayoutAmount + "đ — không có khoản chi";
    }

    /** Chiến dịch đã kết thúc / huỷ quá {@code unclaimedAfter}; không biết lúc kết thúc thì coi như chưa quá hạn. */
    private boolean unclaimedExpired(CampaignInfo campaign) {
        return ended(campaign) && campaign.endedAt() != null
                && !clock.instant().isBefore(campaign.endedAt().plus(unclaimedAfter));
    }

    /** Giá cố định, chưa task nào có tỷ lệ (tạo trước khi bắt buộc tỷ lệ). */
    private static boolean legacyFixed(List<TaskInfo> tasks) {
        return tasks.stream().allMatch(t -> t.weightPercent() == null);
    }

    /**
     * Lời mời được xét chi trả: ACCEPTED; hoặc campaign đã huỷ và lời mời bị huỷ theo (campaign-service chuyển
     * ACCEPTED → CANCELLED khi huỷ) mà đã có workspace — vẫn trả phần task DONE. Lời mời huỷ chưa có workspace
     * (chưa từng nhận) thì bỏ qua.
     */
    private static boolean settled(CampaignInfo campaign, InvitationInfo inv) {
        if ("ACCEPTED".equalsIgnoreCase(inv.status())) {
            return true;
        }
        return "CANCELLED".equalsIgnoreCase(campaign.status()) && "CANCELLED".equalsIgnoreCase(inv.status())
                && inv.workspaceId() != null;
    }

    private static boolean cancelled(CampaignInfo campaign) {
        return "CANCELLED".equalsIgnoreCase(campaign.status());
    }

    private static boolean ended(CampaignInfo campaign) {
        return "COMPLETED".equalsIgnoreCase(campaign.status()) || "CANCELLED".equalsIgnoreCase(campaign.status());
    }

    /** Lý do chưa chi được vì nhiệm vụ (hoàn thành / tỷ lệ / điểm); null khi nhiệm vụ đã sẵn sàng để chi. */
    private String taskReason(CampaignInfo campaign, List<TaskInfo> tasks, long amount) {
        if (tasks.isEmpty()) {
            return "KOC chưa có nhiệm vụ nào";
        }
        long done = tasks.stream().filter(TaskInfo::done).count();
        if (campaign.taskWeighted()) {
            // Cần xong hết, trừ khi chiến dịch đã kết thúc / huỷ: khi đó task chưa xong (vd. OVERDUE) tính 0%.
            if (done < tasks.size() && !ended(campaign)) {
                return "KOC chưa hoàn thành hết nhiệm vụ (" + done + "/" + tasks.size() + ")";
            }
            String unrated = unratedReason(campaign, tasks);
            if (unrated != null) {
                return unrated;
            }
            // Huỷ / dừng giữa chừng: không đòi tổng 100% — task không DONE tính 0%.
            String weights = cancelled(campaign) ? null : weightReason(tasks);
            if (weights != null) {
                return weights;
            }
            if (amount > 0) {
                return null;
            }
            return tasks.stream().anyMatch(t -> t.done() && t.kpi())
                    ? "Điểm / % KPI đạt của các nhiệm vụ đều bằng 0 — không có khoản chi"
                    : "Điểm các nhiệm vụ đều bằng 0 — không có khoản chi";
        }
        // Giá cố định: xong hết, hoặc chiến dịch đã kết thúc (task chưa xong tính 0%).
        if (done < tasks.size() && !ended(campaign)) {
            return "KOC chưa hoàn thành hết nhiệm vụ (" + done + "/" + tasks.size() + ")";
        }
        if (!legacyFixed(tasks) && !cancelled(campaign)) {
            String weights = weightReason(tasks);
            if (weights != null) {
                return weights;
            }
        }
        if (amount <= 0) {
            return legacyFixed(tasks)
                    ? "KOC chưa hoàn thành hết nhiệm vụ (" + done + "/" + tasks.size() + ") — không có khoản chi"
                    : "KOC không hoàn thành nhiệm vụ nào — không có khoản chi";
        }
        return null;
    }

    /** Task DONE chưa chấm điểm / chưa có % KPI (chờ số liệu đăng + 7 ngày hoặc Business chỉnh tay); null khi đủ. */
    private String unratedReason(CampaignInfo campaign, List<TaskInfo> tasks) {
        long unscored = tasks.stream().filter(t -> !t.kpi() && unrated(t)).count();
        // Hết thời gian chờ số đo: chốt điểm tự gán 0% cho task KPI DONE chưa có số đo (campaign-service) → tính 0%,
        // không chặn trước khi chốt; payKoc kiểm lại trên bản đã chốt.
        long noKpi = kpiSettled(campaign) ? 0 : tasks.stream().filter(t -> t.kpi() && unrated(t)).count();
        if (unscored == 0 && noKpi == 0) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        if (unscored > 0) {
            parts.add(unscored + " nhiệm vụ chưa chấm điểm");
        }
        if (noKpi > 0) {
            parts.add(noKpi + " nhiệm vụ chưa có % KPI đạt (" + kpiWait(campaign) + ")");
        }
        return "Còn " + String.join(", ", parts);
    }

    /**
     * Chiến dịch đã kết thúc và hết thời gian chờ số đo KPI → task KPI DONE chưa có % tính 0%. Huỷ: tính 0% ngay (workspace
     * huỷ không nhận số đo nữa). COMPLETED: khi đã qua {@code endedAt + kpiSettleGrace}; không biết endedAt → chưa qua.
     */
    private boolean kpiSettled(CampaignInfo campaign) {
        if ("CANCELLED".equalsIgnoreCase(campaign.status())) {
            return true;
        }
        return ended(campaign) && campaign.endedAt() != null
                && !clock.instant().isBefore(campaign.endedAt().plus(kpiSettleGrace));
    }

    private String kpiWait(CampaignInfo campaign) {
        if (!ended(campaign)) {
            return "chờ số liệu đăng + 7 ngày hoặc chỉnh tay";
        }
        return campaign.endedAt() == null ? "chờ số đo KPI — chưa rõ lúc chiến dịch kết thúc"
                : "chờ số đo KPI tới " + VN_TIME.format(campaign.endedAt().plus(kpiSettleGrace));
    }

    /**
     * Tổng tỷ lệ sai mà sửa tỷ lệ còn có thể đổi số tiền: có task DONE được tính (giá cố định) hoặc task DONE chưa chấm /
     * có hệ số > 0 (theo tỷ lệ). Task không xong / điểm 0 thì tỷ lệ nào cũng 0đ → không giữ.
     */
    private static boolean weightsPending(CampaignInfo campaign, List<TaskInfo> tasks) {
        if (tasks.isEmpty() || weightReason(tasks) == null) {
            return false;
        }
        if (!campaign.taskWeighted()) {
            return !legacyFixed(tasks) && tasks.stream().anyMatch(TaskInfo::done);
        }
        return tasks.stream().anyMatch(t -> t.done() && (unrated(t) || factor(t).signum() > 0));
    }

    /** Mọi task có tỷ lệ và tổng đúng 100%; null khi đủ. */
    private static String weightReason(List<TaskInfo> tasks) {
        BigDecimal total = tasks.stream().map(TaskInfo::weightPercent).filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (tasks.stream().anyMatch(t -> t.weightPercent() == null) || total.compareTo(BigDecimal.valueOf(100)) != 0) {
            return "Tổng tỷ lệ các nhiệm vụ phải đúng 100% (hiện tại " + total.stripTrailingZeros().toPlainString()
                    + "%)";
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

    /**
     * Lệnh chi gần nhất của từng phần, theo lời mời: sourceId = invitationId (phần 1) hoặc invitationId:n (phần n).
     * allBySource trả mới nhất trước → giữ bản đầu tiên, nhưng ưu tiên lệnh chi còn giữ tiền.
     */
    private Map<String, Map<Integer, Payout>> latestPayoutSlots(List<String> sourceIds) {
        Map<String, Map<Integer, Payout>> latest = new LinkedHashMap<>();
        for (Payout p : payouts.allBySource(PAYOUT_SOURCE, sourceIds)) {
            String sid = p.getSourceId();
            int colon = sid == null ? -1 : sid.indexOf(':');
            String base = colon < 0 ? sid : sid.substring(0, colon);
            int slot;
            try {
                slot = colon < 0 ? 1 : Integer.parseInt(sid.substring(colon + 1));
            } catch (NumberFormatException e) {
                continue;
            }
            if (base == null || slot < 1) {
                continue;
            }
            Map<Integer, Payout> slots = latest.computeIfAbsent(base, k -> new TreeMap<>());
            Payout cur = slots.get(slot);
            if (cur == null || (RELEASED.contains(cur.getStatus()) && !RELEASED.contains(p.getStatus()))) {
                slots.put(slot, p);
            }
        }
        return latest;
    }

    /** Phần đang giữ tiền phải đúng số của phần cùng thứ tự trong kế hoạch chia (và không nằm ngoài kế hoạch). */
    private static void requirePlanMatches(Map<Integer, Payout> slots, List<Part> plan) {
        Map<Integer, Part> bySlot = new HashMap<>();
        plan.forEach(pt -> bySlot.put(pt.slot(), pt));
        for (Map.Entry<Integer, Payout> e : slots.entrySet()) {
            Payout p = e.getValue();
            Part pt = bySlot.get(e.getKey());
            if (holds(p) && (pt == null || pt.net() != p.getAmount() || pt.fee() != p.getPlatformFee())) {
                throw new InvalidPaymentStateException("Số tiền của KOC đã đổi so với các phần đã chi — không chi thêm"
                        + " được, liên hệ quản trị");
            }
        }
    }

    /** Lệnh chi còn giữ tiền (đã chi / đang chuyển). */
    private static boolean holds(Payout p) {
        return p != null && !RELEASED.contains(p.getStatus());
    }

    /**
     * Lệnh chi tiêu biểu của dòng KOC: còn phần phải chi → phần lỗi đầu tiên (null nếu chưa chi lần nào); ngược lại
     * phần đang chuyển, rồi phần đã chi.
     */
    private static Payout representative(Map<Integer, Payout> slots, long due) {
        if (due > 0) {
            return slots.values().stream().filter(p -> RELEASED.contains(p.getStatus())).findFirst().orElse(null);
        }
        return slots.values().stream().filter(p -> holds(p) && p.getStatus() != PayoutStatus.SUCCEEDED).findFirst()
                .or(() -> slots.values().stream().filter(CampaignSettlementService::holds).findFirst())
                .orElse(slots.values().stream().findFirst().orElse(null));
    }

    private static long paidAmount(List<Payment> invoices) {
        return invoices.stream().filter(p -> p.getStatus() == PaymentStatus.PAID).mapToLong(Payment::getAmount).sum();
    }

    /**
     * Đã nạp đủ (vd. hoá đơn cũ về trễ) mà còn link đang mở → huỷ link để Business không trả thêm lần nữa. Huỷ lỗi (PayOS
     * / link vừa được trả) thì bỏ qua: tiền nạp thừa vẫn hoàn khi quyết toán.
     */
    private void cancelStaleInvoice(List<Payment> invoices, String reason, Actor actor) {
        Payment open = openInvoice(invoices);
        if (open == null) {
            return;
        }
        try {
            payments.cancel(open.getId(), reason, actor);
        } catch (InvalidPaymentStateException | PayosException e) {
            // Không chặn thông báo "đã đủ" — link có thể vừa được trả / vừa hết hạn / PayOS lỗi tạm thời.
            LOG.log(System.Logger.Level.WARNING, "Không huỷ được link nạp tiền còn mở {0}: {1}", open.getId(),
                    e.getClass().getSimpleName());
        }
    }

    private Payment openInvoice(List<Payment> invoices) {
        Instant now = clock.instant();
        return invoices.stream()
                .filter(p -> p.getStatus() == PaymentStatus.PENDING && p.getCheckoutUrl() != null)
                .filter(p -> p.getExpiredAt() == null || p.getExpiredAt().isAfter(now))
                .findFirst().orElse(null);
    }

    @SuppressWarnings("java:S107")
    private String blockReason(String noPayoutReason, long amount, boolean hasAccount, boolean unclaimedExpired,
                               Map<Integer, Payout> slots, long paid, long available) {
        // amount = phần còn phải chi; 0 mà đã có phần giữ tiền → mọi phần đã chi / đang chuyển.
        if (amount <= 0 && slots.values().stream().anyMatch(CampaignSettlementService::holds)) {
            return slots.values().stream().allMatch(p -> p.getStatus() == PayoutStatus.SUCCEEDED)
                    ? "Đã thanh toán" : "Đang chuyển tiền";
        }
        if (noPayoutReason != null) {
            return noPayoutReason;
        }
        if (!hasAccount) {
            return unclaimedExpired
                    ? "KOC chưa khai báo tài khoản nhận tiền — đã quá " + humanize(unclaimedAfter)
                            + " sau khi chiến dịch kết thúc, khoản này không còn được giữ cho KOC"
                    : "KOC chưa khai báo tài khoản nhận tiền";
        }
        if (paid == 0) {
            return "Chiến dịch chưa được thanh toán";
        }
        if (amount > available) {
            return "Số tiền đã thanh toán cho chiến dịch không đủ";
        }
        return null;
    }

    private static String humanize(Duration d) {
        if (d.toDays() >= 1 && d.toHours() % 24 == 0) {
            return d.toDays() + " ngày";
        }
        return d.toHours() >= 1 ? d.toHours() + " giờ" : d.toMinutes() + " phút";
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

    /** PayOS: tối đa 25 ký tự không dấu. */
    private static String refundDescription(CampaignInfo campaign) {
        String code = Optional.ofNullable(campaign.code()).orElse("")
                .replaceAll("[^A-Za-z0-9]", "").toUpperCase();
        if (code.isEmpty()) {
            code = campaign.id().toString().replace("-", "").substring(0, 8).toUpperCase();
        }
        String text = "KOCSYNC HOAN " + code;
        return text.length() > 25 ? text.substring(0, 25) : text;
    }

    /** PayOS: tối đa 25 ký tự không dấu; phần n ≥ 2 thêm " Pn". */
    private static String payoutDescription(UUID invitationId, int slot) {
        String text = "KOCSYNC " + invitationId.toString().replace("-", "").substring(0, 12).toUpperCase();
        return slot <= 1 ? text : text + " P" + slot;
    }
}
