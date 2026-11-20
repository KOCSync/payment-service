package com.influencer.payment.core.application.port.out;

import com.influencer.payment.core.domain.model.PaymentTransaction;

import java.util.List;
import java.util.UUID;

/** Nhật ký giao dịch append-only (bảng payment_transactions). */
public interface PaymentTransactionLogPort {

    void append(PaymentTransaction transaction);

    List<PaymentTransaction> findByPaymentId(UUID paymentId);
}
