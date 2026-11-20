package com.influencer.payment.config;

import com.influencer.payment.core.application.port.in.PayoutUseCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * PayOS không có webhook cho lệnh chi → hỏi định kỳ: PENDING (chưa chắc PayOS nhận) và PROCESSING.
 * Chạy 1 replica (dev). Tắt bằng PAYOUT_RECONCILE_ENABLED=false.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "app.payout.reconcile-enabled", havingValue = "true", matchIfMissing = true)
public class PayoutReconcileScheduler {

    private static final Logger log = LoggerFactory.getLogger(PayoutReconcileScheduler.class);

    private final PayoutUseCase payouts;

    public PayoutReconcileScheduler(PayoutUseCase payouts) {
        this.payouts = payouts;
    }

    @Scheduled(fixedDelayString = "${app.payout.reconcile-interval}", initialDelayString = "PT1M")
    public void reconcile() {
        try {
            int n = payouts.reconcileDue();
            if (n > 0) {
                log.info("Đối soát {} lệnh chi PayOS", n);
            }
        } catch (RuntimeException e) {
            log.warn("Đối soát lệnh chi lỗi: {}", e.getMessage());
        }
    }
}
