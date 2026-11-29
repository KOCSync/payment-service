package com.influencer.payment.infra.client;

import com.influencer.payment.core.application.port.out.CampaignGatewayPort;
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
        return new CampaignInfo(body.id(), body.businessId(), body.code(), body.name(), body.status(), budget);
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
    public List<String> taskStatuses(UUID workspaceId, String bearerToken) {
        List<TaskBody> body = call(() -> client.get().uri("/api/v1/workspaces/{id}/tasks", workspaceId)
                .headers(h -> h.setBearerAuth(bearerToken)).retrieve()
                .body(new ParameterizedTypeReference<List<TaskBody>>() { }));
        return body == null ? List.of() : body.stream().filter(Objects::nonNull)
                .map(t -> t.status() == null ? "" : t.status()).toList();
    }

    private static <T> T call(Supplier<T> request) {
        try {
            return request.get();
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().is4xxClientError() && ex.getStatusCode().value() != 429) {
                throw new OperationNotPermittedException("Không có quyền truy cập chiến dịch");
            }
            throw new UpstreamUnavailableException("campaign-service tạm thời không phản hồi", ex);
        } catch (RestClientException ex) {
            throw new UpstreamUnavailableException("campaign-service tạm thời không phản hồi", ex);
        }
    }

    private record CampaignBody(UUID id, String code, UUID businessId, String name, String status, BigDecimal budget) {
    }

    private record InvitationBody(UUID id, UUID campaignId, UUID kocId, String status, long offeredFee,
                                  UUID workspaceId) {
    }

    private record TaskBody(UUID id, String status) {
    }
}
