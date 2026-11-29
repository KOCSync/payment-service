package com.influencer.payment.infra.client;

import com.influencer.payment.core.application.port.out.KocPayoutAccountPort;
import com.influencer.payment.core.domain.exception.UpstreamUnavailableException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/** koc-service API nội bộ (X-Internal-Secret = KOC_INTERNAL_SECRET). 404 = KOC chưa khai tài khoản. */
@Component
public class KocPayoutAccountAdapter implements KocPayoutAccountPort {

    private final RestClient client;
    private final String secret;

    public KocPayoutAccountAdapter(@Value("${app.koc.base-url}") String baseUrl,
                                   @Value("${app.koc.internal-secret:}") String secret) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2)).build());
        factory.setReadTimeout(Duration.ofSeconds(3));
        client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
        this.secret = secret;
    }

    @Override
    public Optional<PayoutAccount> find(UUID kocId) {
        if (secret == null || secret.isBlank()) {
            throw new UpstreamUnavailableException("Chưa cấu hình KOC_INTERNAL_SECRET cho payment-service", null);
        }
        try {
            Body body = client.get().uri("/api/v1/internal/koc-profiles/{id}/payout-account", kocId)
                    .header("X-Internal-Secret", secret).retrieve().body(Body.class);
            if (body == null || body.bankBin() == null || body.accountNumber() == null) {
                return Optional.empty();
            }
            return Optional.of(new PayoutAccount(body.bankBin(), body.accountNumber(), body.accountHolderName()));
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw new UpstreamUnavailableException("koc-service tạm thời không phản hồi", ex);
        } catch (RestClientException ex) {
            throw new UpstreamUnavailableException("koc-service tạm thời không phản hồi", ex);
        }
    }

    private record Body(String bankBin, String accountNumber, String accountHolderName) {
    }
}
