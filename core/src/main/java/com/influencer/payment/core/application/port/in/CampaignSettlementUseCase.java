package com.influencer.payment.core.application.port.in;

import com.influencer.payment.core.domain.model.Payment;
import com.influencer.payment.core.domain.model.Payout;

import java.util.List;
import java.util.UUID;

/**
 * Business trả tiền một campaign (invoice PayOS vào tài khoản chung của platform), rồi chi cho từng KOC khi KOC đó
 * xong hết task của mình trong campaign: đủ thù lao trên lời mời (giá cố định), hoặc theo tỷ lệ % và điểm từng task.
 * {@code bearerToken} là JWT của business, chuyển tiếp sang campaign-service để kiểm quyền.
 */
public interface CampaignSettlementUseCase {

    /** referenceType của payment invoice — POST /payments chung không được dùng loại này. */
    String INVOICE_REFERENCE = "CAMPAIGN_INVOICE";
    /** sourceType của lệnh chi cho KOC; sourceId = invitationId (mỗi lời mời chi một lần). */
    String PAYOUT_SOURCE = "CAMPAIGN_INVITATION";
    /**
     * sourceType của lệnh hoàn tiền dư cho doanh nghiệp; sourceId = campaignId (phần 1) hoặc campaignId:n (phần n) —
     * mỗi lệnh ≤ PAYOUT_MAX_AMOUNT.
     */
    String REFUND_SOURCE = "CAMPAIGN_REFUND";
    /** Phí nền tảng (%) giữ lại trên mỗi khoản chi cho KOC; kinh phí chiến dịch vẫn trừ đủ khoản gốc. */
    int PLATFORM_FEE_PERCENT = 10;

    Summary summary(UUID campaignId, Actor actor, String bearerToken);

    /**
     * Tạo (hoặc dùng lại link còn hạn) invoice cho phần ngân sách chưa trả. Chiến dịch đã huỷ: chỉ đúng phần còn thiếu
     * để trả KOC theo nhiệm vụ đã hoàn thành ({@link Summary#topUpAmount()}).
     */
    Payment createInvoice(UUID campaignId, Actor actor, String bearerToken);

    /**
     * Chi cho KOC phần còn phải chi. KOC thực nhận vượt {@code PAYOUT_MAX_AMOUNT} → chia {@code ceil(net / max)} lệnh
     * đều nhau (như hoàn tiền); phần nào thất bại / bị trả lại thì lần sau chỉ chi lại đúng phần đó. Trả về các lệnh
     * vừa tạo.
     */
    List<Payout> payKoc(UUID campaignId, UUID invitationId, Actor actor, String bearerToken);

    /**
     * Chiến dịch đã kết thúc / huỷ: chuyển phần tiền đã nạp còn dư (sau mọi khoản chi KOC, tính cả phí) về tài khoản
     * nhận hoàn tiền của doanh nghiệp. Mỗi lệnh chi tối đa {@code PAYOUT_MAX_AMOUNT} → chia đều thành
     * {@code ceil(dư / max)} lệnh (sourceId = campaignId, campaignId:2, ...). Phần nào thất bại / bị trả lại thì bấm lại
     * chỉ hoàn phần còn thiếu. Trả về các lệnh vừa tạo.
     */
    List<Payout> refund(UUID campaignId, Actor actor, String bearerToken);

    /**
     * @param paidAmount     tổng các invoice đã PAID
     * @param reservedAmount    tiền đã trừ khỏi số đã nạp: lệnh chi KOC chưa thất bại / huỷ (gồm cả phí) + hoàn tiền
     * @param paidOutAmount     KOC đã thực nhận (lệnh chi thành công, sau phí)
     * @param platformFeeAmount phí nền tảng của các lệnh chi KOC chưa thất bại / huỷ
     * @param openInvoice       invoice PENDING còn hạn, null nếu không có
     * @param refund            lệnh hoàn tiền tiêu biểu: phần đang chuyển nếu có, ngược lại phần mới nhất (null nếu chưa có)
     * @param refundableAmount  số còn dư có thể hoàn cho doanh nghiệp lúc này
     * @param refundBlockReason null khi bấm hoàn tiền được
     * @param refunds           mọi lệnh hoàn tiền (mọi phần, mọi lần thử), mới nhất trước
     * @param refundedAmount    tổng đã hoàn thành công
     * @param refundingAmount   tổng đang hoàn (PENDING / PROCESSING)
     * @param topUpAmount       chiến dịch huỷ mà số đã nạp thiếu để trả KOC phần nhiệm vụ đã hoàn thành: số Business
     *                          phải nạp thêm (0 khi đủ)
     * @param kocDueAmount      tổng phải trả KOC (trừ vào kinh phí, gồm phí): lệnh chi KOC đã chi + đang chi + phần còn
     *                          nợ KOC đủ điều kiện — mẫu số "đã thanh toán" khi chiến dịch đã dừng / huỷ
     */
    @SuppressWarnings("java:S107")
    record Summary(UUID campaignId, Long budget, long paidAmount, long reservedAmount, long paidOutAmount,
                   long platformFeeAmount, int platformFeePercent, Payment openInvoice, List<KocLine> kocs,
                   Payout refund, long refundableAmount, boolean hasRefundAccount, String refundBlockReason,
                   List<Payout> refunds, long refundedAmount, long refundingAmount, long topUpAmount,
                   long kocDueAmount) {

        public Summary(UUID campaignId, Long budget, long paidAmount, long reservedAmount, long paidOutAmount,
                       long platformFeeAmount, int platformFeePercent, Payment openInvoice, List<KocLine> kocs,
                       Payout refund, long refundableAmount, boolean hasRefundAccount, String refundBlockReason) {
            this(campaignId, budget, paidAmount, reservedAmount, paidOutAmount, platformFeeAmount, platformFeePercent,
                    openInvoice, kocs, refund, refundableAmount, hasRefundAccount, refundBlockReason,
                    refund == null ? List.of() : List.of(refund), 0, 0, 0, 0);
        }
    }

    /**
     * @param amount      số trừ vào kinh phí: = offeredFee (giá cố định) hoặc offeredFee × Σ(% × điểm / 10) (theo task)
     * @param platformFee phí nền tảng giữ lại = amount − netAmount
     * @param netAmount   KOC thực nhận = amount × (100 − PLATFORM_FEE_PERCENT)%, làm tròn xuống đồng
     * @param blockReason null khi bấm thanh toán được
     * @param payout      lệnh chi gần nhất của lời mời (null nếu chưa có)
     * @param noPayout    nhiệm vụ đã chốt xong nhưng KOC thực nhận bằng 0 / dưới mức chi tối thiểu → không có khoản
     *                    chi (khác "chưa chi được"); không tính là còn nợ KOC
     * @param payouts     lệnh chi gần nhất của từng phần (net KOC vượt {@code PAYOUT_MAX_AMOUNT} → chia nhiều phần đều
     *                    nhau, sourceId = invitationId, invitationId:2, ...), theo thứ tự phần
     * @param dueAmount   phần còn phải chi (trừ vào kinh phí, gồm phí): cả khoản khi chưa chi, hoặc đúng các phần
     *                    thất bại / bị trả lại / chưa tạo; 0 khi mọi phần đã chi hoặc đang chuyển
     * @param released    đã quá hạn giữ tiền cho KOC (chưa khai tài khoản / chi bị trả lại quá {@code unclaimedAfter},
     *                    hoặc khai tài khoản muộn sau khi Business đã hoàn): không còn tính là nợ KOC. Vẫn
     *                    {@code payable} khi Business chưa hoàn phần này (không lấn sang phần nợ KOC khác); hết tiền
     *                    thì {@code blockReason} nói rõ
     */
    record KocLine(UUID invitationId, UUID kocId, long offeredFee, long amount, long platformFee, long netAmount,
                   int taskTotal, int taskDone, boolean hasPayoutAccount, Payout payout, boolean payable,
                   String blockReason, boolean noPayout, List<Payout> payouts, long dueAmount, boolean released) {

        public KocLine(UUID invitationId, UUID kocId, long offeredFee, long amount, long platformFee, long netAmount,
                       int taskTotal, int taskDone, boolean hasPayoutAccount, Payout payout, boolean payable,
                       String blockReason, boolean noPayout) {
            this(invitationId, kocId, offeredFee, amount, platformFee, netAmount, taskTotal, taskDone,
                    hasPayoutAccount, payout, payable, blockReason, noPayout, payout == null ? List.of() : List.of(payout),
                    payout == null ? amount : 0, false);
        }

        public KocLine(UUID invitationId, UUID kocId, long offeredFee, long amount, long platformFee, long netAmount,
                       int taskTotal, int taskDone, boolean hasPayoutAccount, Payout payout, boolean payable,
                       String blockReason) {
            this(invitationId, kocId, offeredFee, amount, platformFee, netAmount, taskTotal, taskDone,
                    hasPayoutAccount, payout, payable, blockReason, false);
        }
    }
}
