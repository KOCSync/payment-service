package com.influencer.payment.core.application.port.out;

import java.util.List;
import java.util.UUID;

/**
 * Đọc campaign-service bằng JWT của chính business đang gọi (campaign-service tự kiểm quyền chủ campaign).
 * Lỗi 4xx (không có quyền / không tồn tại) → OperationNotPermittedException; lỗi mạng / 5xx →
 * UpstreamUnavailableException.
 */
public interface CampaignGatewayPort {

    CampaignInfo campaign(UUID campaignId, String bearerToken);

    List<InvitationInfo> invitations(UUID campaignId, String bearerToken);

    /** Trạng thái các task trong workspace (chữ thường hoặc hoa, vd DONE / done). */
    List<String> taskStatuses(UUID workspaceId, String bearerToken);

    /** budget làm tròn xuống đồng; null nếu campaign chưa nhập ngân sách. */
    record CampaignInfo(UUID id, UUID businessId, String code, String name, String status, Long budget) {
    }

    record InvitationInfo(UUID id, UUID kocId, String status, long offeredFee, UUID workspaceId) {
    }
}
