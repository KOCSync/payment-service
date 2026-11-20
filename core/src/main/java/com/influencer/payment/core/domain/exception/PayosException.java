package com.influencer.payment.core.domain.exception;

public class PayosException extends DomainException {
    public PayosException(String message) {
        super(message);
    }

    public PayosException(String message, Throwable cause) {
        super(message, cause);
    }
}
