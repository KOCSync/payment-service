package com.influencer.payment.core.domain.exception;

public class InvalidSignatureException extends DomainException {
    public InvalidSignatureException(String message) {
        super(message);
    }

    public InvalidSignatureException(String message, Throwable cause) {
        super(message, cause);
    }
}
