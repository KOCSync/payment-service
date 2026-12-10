package com.influencer.payment.config;

import com.influencer.payment.config.ViewCompensationConfig.PolicyProperties;
import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ViewCompensationConfigTest {
    @Test
    void completePolicyStillRequiresApproval() {
        var policy = new PolicyProperties("test", false, 5, BigDecimal.TEN, new BigDecimal("150"),
                BigDecimal.ZERO, Duration.ofDays(30), 10, Duration.ofDays(2), Duration.ofHours(2));
        assertThatThrownBy(policy::approvedPolicy).isInstanceOf(InvalidPaymentStateException.class)
                .hasMessageContaining("No approved");
    }

    @Test
    void approvalCannotEnableIncompletePolicy() {
        var policy = new PolicyProperties("test", true, 5, null, null, null, null, 0, null, null);
        assertThatThrownBy(policy::approvedPolicy).isInstanceOf(InvalidPaymentStateException.class)
                .hasMessageContaining("incomplete");
    }
}
