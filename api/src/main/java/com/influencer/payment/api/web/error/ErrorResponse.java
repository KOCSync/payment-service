package com.influencer.payment.api.web.error;

import java.time.LocalDateTime;
import java.util.Map;

/** Body lỗi thống nhất: {timestamp, code, status, error, message[, errors]}. */
public record ErrorResponse(
        LocalDateTime timestamp,
        String code,
        int status,
        String error,
        String message,
        Map<String, String> errors) {

    public static ErrorResponse of(ErrorCode errorCode, String message, Map<String, String> errors) {
        return new ErrorResponse(LocalDateTime.now(), errorCode.getCode(), errorCode.getStatus().value(),
                errorCode.getError(), message, errors);
    }
}
