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

    @Bean
    com.influencer.payment.core.application.service.CampaignSettlementService campaignSettlementService(
            com.influencer.payment.core.application.port.out.CampaignGatewayPort campaigns,
            com.influencer.payment.core.application.port.out.KocPayoutAccountPort accounts,
            com.influencer.payment.core.application.port.out.BusinessPayoutAccountRepositoryPort businessAccounts,
            PaymentRepositoryPort paymentRepository,
            PaymentService paymentService,
            com.influencer.payment.core.application.service.PayoutService payoutService,
            Clock clock,
            @Value("${app.campaign-invoice.return-url}") String returnUrlTemplate,
            @Value("${app.payout.min-amount}") long minPayoutAmount,
            @Value("${app.payout.max-amount}") long maxPayoutAmount,
            @Value("${app.campaign-settlement.unclaimed-after}") Duration unclaimedAfter,
            @Value("${app.campaign-settlement.kpi-settle-grace}") Duration kpiSettleGrace) {
        return new com.influencer.payment.core.application.service.CampaignSettlementService(campaigns, accounts,
                businessAccounts, paymentRepository, paymentService, payoutService, clock, returnUrlTemplate,
                minPayoutAmount, maxPayoutAmount, unclaimedAfter, kpiSettleGrace);
    }

    @Bean
    com.influencer.payment.core.application.service.BusinessPayoutAccountService businessPayoutAccountService(
            com.influencer.payment.core.application.port.out.BusinessPayoutAccountRepositoryPort repository,
            Clock clock) {
        return new com.influencer.payment.core.application.service.BusinessPayoutAccountService(repository, clock);
    }

    @Bean
    @SuppressWarnings("java:S107")
    com.influencer.payment.core.application.service.PayoutService payoutService(
            com.influencer.payment.core.application.port.out.PayoutRepositoryPort repository,
            com.influencer.payment.core.application.port.out.PayoutEventLogPort events,
            com.influencer.payment.core.application.port.out.PayosPayoutGatewayPort gateway,
            TransactionRunner transactionRunner, Clock clock,
            @Value("${app.payout.min-amount}") long minAmount,
            @Value("${app.payout.max-amount}") long maxAmount,
            @Value("${app.payout.max-submit-attempts}") int maxAttempts,
            @Value("${app.payout.retry-after}") Duration retryAfter,
            @Value("${app.payout.sync-every}") Duration syncEvery,
            @Value("${app.payout.reconcile-batch}") int batch) {
        if (minAmount < 1000 || maxAmount < minAmount) {
            throw new IllegalStateException("PAYOUT_MIN_AMOUNT >= 1000 và PAYOUT_MAX_AMOUNT >= PAYOUT_MIN_AMOUNT");
        }
        return new com.influencer.payment.core.application.service.PayoutService(repository, events, gateway,
                transactionRunner, clock, minAmount, maxAmount, maxAttempts, retryAfter, syncEvery, batch);
    }
}
