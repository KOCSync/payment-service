package com.influencer.payment.core.application.port.out;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Đọc campaign-service bằng JWT của chính business đang gọi (campaign-service tự kiểm quyền chủ campaign).
 * Lỗi 4xx (không có quyền / không tồn tại) → OperationNotPermittedException; lỗi mạng / 5xx →
 * UpstreamUnavailableException.
 */
public interface CampaignGatewayPort {

    /** paymentModel của campaign khi trả theo tỷ lệ task. */
    String TASK_WEIGHTED = "TASK_WEIGHTED";

    CampaignInfo campaign(UUID campaignId, String bearerToken);

    List<InvitationInfo> invitations(UUID campaignId, String bearerToken);

    /** Các task trong workspace của một KOC. */
    List<TaskInfo> tasks(UUID workspaceId, String bearerToken);

    /**
     * Chốt điểm workspace (mô hình task_weighted): sau đó Business không sửa tỷ lệ / điểm task được nữa.
     * campaign-service tự kiểm lại đủ điều kiện; chạy lại không lỗi. Chưa đủ điều kiện →
     * InvalidPaymentStateException.
     */
    void finalizeScores(UUID workspaceId, String bearerToken);

    /**
     * @param budget       làm tròn xuống đồng; null nếu campaign chưa nhập ngân sách
     * @param paymentModel FIXED / TASK_WEIGHTED (null nếu chưa chọn)
     */
    record CampaignInfo(UUID id, UUID businessId, String code, String name, String status, Long budget,
                        String paymentModel) {

        public boolean taskWeighted() {
            return TASK_WEIGHTED.equalsIgnoreCase(paymentModel);
        }
    }

    record InvitationInfo(UUID id, UUID kocId, String status, long offeredFee, UUID workspaceId) {
    }

    /**
     * @param status        chữ thường hoặc hoa, vd DONE / done
     * @param weightPercent tỷ lệ % thù lao của task (null với campaign giá cố định)
     * @param score         điểm 0–10 Business chấm (null = chưa chấm)
     */
    record TaskInfo(String status, BigDecimal weightPercent, Integer score) {

        public boolean done() {
            return "DONE".equalsIgnoreCase(status);
        }
    }
}
