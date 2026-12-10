package com.influencer.payment.config;

import com.influencer.payment.core.application.port.out.TransactionRunner;
import com.influencer.payment.core.application.port.out.ViewCompensationLedger;
import com.influencer.payment.core.application.service.ViewCompensationService;
import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;
import com.influencer.payment.core.domain.model.ViewCompensation.Policy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "app.view-compensation", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(ViewCompensationConfig.PolicyProperties.class)
public class ViewCompensationConfig {
    @Bean
    ViewCompensationService viewCompensationService(ViewCompensationLedger ledger, TransactionRunner transactions,
                                                    Clock clock, PolicyProperties properties) {
        return new ViewCompensationService(ledger, transactions, properties::approvedPolicy, clock);
    }

    @ConfigurationProperties("app.view-compensation.policy")
    public record PolicyProperties(String version, boolean approved, int minSamples, BigDecimal floorPercent,
                                   BigDecimal ceilingPercent, BigDecimal feePercent, Duration historyWindow,
                                   int maxPosts, Duration cutoffAge, Duration snapshotTolerance) {
        Policy approvedPolicy() {
            if (!approved) {
                throw new InvalidPaymentStateException("No approved view compensation policy is configured");
            }
            try {
                return new Policy(version, minSamples, floorPercent, ceilingPercent, feePercent,
                        historyWindow, maxPosts, cutoffAge, snapshotTolerance);
            } catch (IllegalArgumentException e) {
                throw new InvalidPaymentStateException("Approved view compensation policy is incomplete or invalid", e);
            }
        }
    }
}
