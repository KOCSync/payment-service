package com.influencer.payment.config;

import com.influencer.payment.core.application.port.out.PaymentRepositoryPort;
import com.influencer.payment.core.application.port.out.PaymentTransactionLogPort;
import com.influencer.payment.core.application.port.out.PayosGatewayPort;
import com.influencer.payment.core.application.port.out.TransactionRunner;
import com.influencer.payment.core.application.service.PaymentService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;

/** Wiring application layer — service trong core không phụ thuộc Spring nên khai bean ở đây. */
@Configuration
public class UseCaseConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /**
     * orderCode PayOS = epochMillis * 1000 + 3 chữ số ngẫu nhiên (≈ 1,8e15, dưới giới hạn
     * 9007199254740991 của PayOS tới khoảng năm 2255). Service vẫn kiểm tra trùng trước khi dùng.
     */
    @Bean
    PaymentService paymentService(PaymentRepositoryPort repository,
                                  PaymentTransactionLogPort transactionLog,
                                  PayosGatewayPort gateway,
                                  TransactionRunner transactionRunner,
                                  Clock clock,
                                  @Value("${app.payment.return-url}") String returnUrl,
                                  @Value("${app.payment.cancel-url}") String cancelUrl,
                                  @Value("${app.payment.link-ttl}") Duration linkTtl) {
        SecureRandom random = new SecureRandom();
        return new PaymentService(repository, transactionLog, gateway, transactionRunner, clock,
                () -> clock.millis() * 1000 + random.nextInt(1000), returnUrl, cancelUrl, linkTtl);
    }
}
