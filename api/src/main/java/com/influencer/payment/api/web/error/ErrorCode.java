package com.influencer.payment.api.web.error;

import org.springframework.http.HttpStatus;

/** Mã lỗi HTTP của payment-service. */
public enum ErrorCode {

    AUTH_001("AUTH_001", HttpStatus.FORBIDDEN, "Forbidden"),
    PAY_001("PAY_001", HttpStatus.NOT_FOUND, "Not Found"),
    PAY_002("PAY_002", HttpStatus.CONFLICT, "Conflict"),
    PAY_003("PAY_003", HttpStatus.BAD_GATEWAY, "Bad Gateway"),
    PAY_004("PAY_004", HttpStatus.BAD_REQUEST, "Bad Request"),
    /** Chưa cấu hình kênh chi PayOS. */
    PAY_005("PAY_005", HttpStatus.SERVICE_UNAVAILABLE, "Service Unavailable"),
    NOT_FOUND("NOT_FOUND", HttpStatus.NOT_FOUND, "Not Found"),
    REQ_001("REQ_001", HttpStatus.BAD_REQUEST, "Bad Request"),
    REQ_002("REQ_002", HttpStatus.BAD_REQUEST, "Bad Request"),
    REQ_003("REQ_003", HttpStatus.BAD_REQUEST, "Bad Request"),
    /** Sai HTTP method cho endpoint. */
    REQ_004("REQ_004", HttpStatus.METHOD_NOT_ALLOWED, "Method Not Allowed"),
    /** Content-Type không hỗ trợ (vd. text/plain cho endpoint JSON). */
    REQ_005("REQ_005", HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported Media Type"),
    SYS_001("SYS_001", HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error");

    private final String code;
    private final HttpStatus status;
    private final String error;

    ErrorCode(String code, HttpStatus status, String error) {
        this.code = code;
        this.status = status;
        this.error = error;
    }

    public String getCode() {
        return code;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getError() {
        return error;
    }
}
