package com.influencer.payment.core.domain.exception;

public class OperationNotPermittedException extends DomainException {
    public OperationNotPermittedException(String message) {
        super(message);
    }

    public OperationNotPermittedException(String message, Throwable cause) {
        super(message, cause);
    }
}
