package com.influencer.payment.api.web.error;

import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;
import com.influencer.payment.core.domain.exception.InvalidSignatureException;
import com.influencer.payment.core.domain.exception.OperationNotPermittedException;
import com.influencer.payment.core.domain.exception.PaymentNotFoundException;
import com.influencer.payment.core.domain.exception.PayosException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private static final Map<Class<?>, ErrorCode> CODE_BY_EXCEPTION = new LinkedHashMap<>();

    static {
        CODE_BY_EXCEPTION.put(PaymentNotFoundException.class, ErrorCode.PAY_001);
        CODE_BY_EXCEPTION.put(com.influencer.payment.core.domain.exception.PayoutNotFoundException.class, ErrorCode.PAY_001);
        CODE_BY_EXCEPTION.put(com.influencer.payment.core.domain.exception.PayoutNotConfiguredException.class, ErrorCode.PAY_005);
        CODE_BY_EXCEPTION.put(InvalidPaymentStateException.class, ErrorCode.PAY_002);
        CODE_BY_EXCEPTION.put(com.influencer.payment.core.domain.exception.UpstreamUnavailableException.class,
                ErrorCode.PAY_005);
        CODE_BY_EXCEPTION.put(PayosException.class, ErrorCode.PAY_003);
        CODE_BY_EXCEPTION.put(InvalidSignatureException.class, ErrorCode.PAY_004);
        CODE_BY_EXCEPTION.put(OperationNotPermittedException.class, ErrorCode.AUTH_001);
        CODE_BY_EXCEPTION.put(IllegalArgumentException.class, ErrorCode.REQ_003);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, String> errors = new LinkedHashMap<>();
        for (FieldError fieldError : ex.getBindingResult().getFieldErrors()) {
            errors.putIfAbsent(fieldError.getField(), fieldError.getDefaultMessage());
        }
        return build(ErrorCode.REQ_001, "Validation failed", errors);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class,
            MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ErrorResponse> handleMalformed(Exception ex, HttpServletRequest request) {
        return build(ErrorCode.REQ_002, "Malformed request: " + request.getRequestURI(), null);
    }

    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    public ResponseEntity<ErrorResponse> handleStatus(org.springframework.web.server.ResponseStatusException ex) {
        return build(ErrorCode.NOT_FOUND, "Not found", null);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ErrorResponse> handleAccessDenied(AccessDeniedException ex) {
        return build(ErrorCode.AUTH_001, "Access Denied", null);
    }

    @ExceptionHandler(Throwable.class)
    public ResponseEntity<ErrorResponse> handleAny(Throwable ex, HttpServletRequest request) {
        ErrorCode errorCode = CODE_BY_EXCEPTION.entrySet().stream()
                .filter(entry -> entry.getKey().isAssignableFrom(ex.getClass()))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
        if (errorCode != null) {
            return build(errorCode, ex.getMessage(), null);
        }
        log.error("Unhandled exception on {} {}", request.getMethod(), request.getRequestURI(), ex);
        return build(ErrorCode.SYS_001, "Internal server error", null);
    }

    private ResponseEntity<ErrorResponse> build(ErrorCode errorCode, String message, Map<String, String> errors) {
        return ResponseEntity.status(errorCode.getStatus()).body(ErrorResponse.of(errorCode, message, errors));
    }
}
