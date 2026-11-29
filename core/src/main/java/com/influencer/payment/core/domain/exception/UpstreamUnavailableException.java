package com.influencer.payment.core.domain.exception;

/** Service khác (campaign / koc) không trả lời được — thử lại sau. */
public class UpstreamUnavailableException extends DomainException {

    public UpstreamUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
