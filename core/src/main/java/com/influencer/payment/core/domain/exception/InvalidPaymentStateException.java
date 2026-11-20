package com.influencer.payment.core.domain.exception;

public class InvalidPaymentStateException extends DomainException {
    public InvalidPaymentStateException(String message) {
        super(message);
    }

    public InvalidPaymentStateException(String message, Throwable cause) {
        super(message, cause);
    }
}
