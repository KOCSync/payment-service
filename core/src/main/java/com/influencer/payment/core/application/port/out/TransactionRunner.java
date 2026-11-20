package com.influencer.payment.core.application.port.out;

import java.util.function.Supplier;

/** Ranh giới transaction DB — core không phụ thuộc Spring, infra cài bằng TransactionTemplate. */
public interface TransactionRunner {

    <T> T inTransaction(Supplier<T> work);
}
