package com.influencer.payment.infra.client;

import com.influencer.payment.core.application.port.out.CampaignGatewayPort;
import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;
import com.influencer.payment.core.domain.exception.OperationNotPermittedException;
import com.influencer.payment.core.domain.exception.UpstreamUnavailableException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** campaign-service — chuyển tiếp JWT của business; campaign-service tự kiểm chủ campaign / workspace. */
@Component
public class CampaignGatewayAdapter implements CampaignGatewayPort {

    private final RestClient client;

    public CampaignGatewayAdapter(@Value("${app.campaign.base-url}") String baseUrl) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2)).build());
        factory.setReadTimeout(Duration.ofSeconds(5));
        client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    @Override
    public CampaignInfo campaign(UUID campaignId, String bearerToken) {
        CampaignBody body = call(() -> client.get().uri("/api/v1/campaigns/{id}", campaignId)
                .headers(h -> h.setBearerAuth(bearerToken)).retrieve().body(CampaignBody.class));
        if (body == null || !campaignId.equals(body.id())) {
            throw new UpstreamUnavailableException("campaign-service trả dữ liệu không hợp lệ", null);
        }
        Long budget = body.budget() == null ? null : body.budget().longValue();
        return new CampaignInfo(body.id(), body.businessId(), body.code(), body.name(), body.status(), budget,
                body.paymentModel(), endedAt(body));
    }

    @Override
    public List<InvitationInfo> invitations(UUID campaignId, String bearerToken) {
        List<InvitationBody> body = call(() -> client.get().uri("/api/v1/campaigns/{id}/invitations", campaignId)
                .headers(h -> h.setBearerAuth(bearerToken)).retrieve()
                .body(new ParameterizedTypeReference<List<InvitationBody>>() { }));
        return body == null ? List.of() : body.stream().filter(Objects::nonNull)
                .filter(i -> campaignId.equals(i.campaignId()))
                .map(i -> new InvitationInfo(i.id(), i.kocId(), i.status(), i.offeredFee(), i.workspaceId()))
                .toList();
    }

    @Override
    public List<TaskInfo> tasks(UUID workspaceId, String bearerToken) {
        List<TaskBody> body = call(() -> client.get().uri("/api/v1/workspaces/{id}/tasks", workspaceId)
                .headers(h -> h.setBearerAuth(bearerToken)).retrieve()
                .body(new ParameterizedTypeReference<List<TaskBody>>() { }));
        return body == null ? List.of() : body.stream().filter(Objects::nonNull)
                .map(t -> new TaskInfo(t.status() == null ? "" : t.status(), t.weightPercent(), t.score(),
                        t.achievedPercent(), t.kpiTargetViews() != null || t.kpiTargetLikes() != null))
                .toList();
    }

    @Override
    public void finalizeScores(UUID workspaceId, String bearerToken) {
        try {
            client.post().uri("/api/v1/workspaces/{id}/scores/finalize", workspaceId)
                    .headers(h -> h.setBearerAuth(bearerToken)).retrieve().toBodilessEntity();
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 422) {
                // Điểm / tỷ lệ vừa bị đổi giữa lúc kiểm và lúc chốt.
                throw new InvalidPaymentStateException("Chưa chốt được điểm nhiệm vụ của KOC — tải lại và kiểm tra");
            }
            throw translate(ex);
        } catch (RestClientException ex) {
            throw translate(ex);
        }
    }

    private static <T> T call(Supplier<T> request) {
        try {
            return request.get();
        } catch (RestClientException ex) {
            throw translate(ex);
        }
    }

    private static RuntimeException translate(RestClientException ex) {
        if (ex instanceof RestClientResponseException response && response.getStatusCode().is4xxClientError()
                && response.getStatusCode().value() != 429) {
            return new OperationNotPermittedException("Không có quyền truy cập chiến dịch");
        }
        return new UpstreamUnavailableException("campaign-service tạm thời không phản hồi", ex);
    }

    /**
     * campaign-service chưa có cột thời điểm kết thúc riêng: dùng {@code audit.updatedAt} khi campaign đã
     * COMPLETED / CANCELLED — domain campaign-service không cho sửa campaign sau khi kết thúc (mọi thao tác đòi
     * DRAFT / ACTIVE), nên lần cập nhật cuối chính là lúc kết thúc / huỷ.
     */
    private static Instant endedAt(CampaignBody body) {
        boolean ended = "COMPLETED".equalsIgnoreCase(body.status()) || "CANCELLED".equalsIgnoreCase(body.status());
        if (!ended || body.audit() == null || body.audit().updatedAt() == null) {
            return null;
        }
        try {
            return Instant.parse(body.audit().updatedAt());
        } catch (java.time.format.DateTimeParseException e) {
            return null; // không đọc được → coi như không biết lúc kết thúc (giữ tiền cho KOC)
        }
    }

    private record CampaignBody(UUID id, String code, UUID businessId, String name, String status, BigDecimal budget,
                                String paymentModel, AuditBody audit) {
    }

    /** Đọc dạng chuỗi ISO-8601: RestClient ở đây không đăng ký module java.time của Jackson. */
    private record AuditBody(String updatedAt) {
    }

    private record InvitationBody(UUID id, UUID campaignId, UUID kocId, String status, long offeredFee,
                                  UUID workspaceId) {
    }

    private record TaskBody(UUID id, String status, BigDecimal weightPercent, Integer score, Long kpiTargetViews,
                            Long kpiTargetLikes, BigDecimal achievedPercent) {
    }
}
