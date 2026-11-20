package com.influencer.payment.core.application.port.out;

import com.influencer.payment.core.domain.model.Payment;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentRepositoryPort {

    Payment save(Payment payment);

    Optional<Payment> findById(UUID id);

    /** Khoá dòng (SELECT ... FOR UPDATE) — gọi trong {@link TransactionRunner}. */
    Optional<Payment> findByIdForUpdate(UUID id);

    /** Khoá dòng theo orderCode — webhook PayOS gửi lặp / song song không xử lý 2 lần. */
    Optional<Payment> findByOrderCodeForUpdate(long orderCode);

    boolean existsByOrderCode(long orderCode);

    List<Payment> findByPayer(UUID payerUserId, int limit);
}
